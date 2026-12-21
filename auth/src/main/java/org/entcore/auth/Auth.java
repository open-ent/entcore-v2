/* Copyright © "Open Digital Education", 2014
 *
 * This program is published by "Open Digital Education".
 * You must indicate the name of the software and the company in any production /contribution
 * using the software and indicate on the home page of the software industry in question,
 * "powered by Open Digital Education" with a reference to the website: https://opendigitaleducation.com/.
 *
 * This program is free software, licensed under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, version 3 of the License.
 *
 * You can redistribute this application and/or modify it since you respect the terms of the GNU Affero General Public License.
 * If you modify the source code and then use this modified source code in your creation, you must make available the source code of your modifications.
 *
 * You should have received a copy of the GNU Affero General Public License along with the software.
 * If not, please see : <http://www.gnu.org/licenses/>. Full compliance requires reading the terms of this license and following its directives.

 *
 */

package org.entcore.auth;

import fr.wseduc.cron.CronTrigger;
import fr.wseduc.webutils.collections.SharedDataHelper;
import fr.wseduc.webutils.security.JWT;
import io.vertx.core.*;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.shareddata.AsyncMap;
import jp.eisbahn.oauth2.server.data.DataHandler;

import org.apache.commons.lang3.tuple.Pair;
import org.entcore.auth.controllers.*;
import org.entcore.auth.controllers.AuthController.AuthEvent;
import org.entcore.auth.oauth.EmailFallback;
import org.entcore.auth.oauth.HttpServerRequestAdapter;
import org.entcore.auth.oauth.OAuthDataHandler;
import org.entcore.auth.oauth.OAuthDataHandlerFactory;
import org.entcore.auth.security.AuthResourcesProvider;
import org.entcore.auth.security.CustomTokenHelper;
import org.entcore.auth.security.SamlHelper;
import org.entcore.auth.security.SamlValidator;
import org.entcore.auth.security.DeviceChallengeStore;
import org.entcore.auth.services.DeviceCredentialService;
import org.entcore.auth.services.DeviceService;
import org.entcore.auth.services.MfaService;
import org.entcore.auth.services.NewDeviceNotifier;
import org.entcore.auth.services.OpenIdConnectService;
import org.entcore.auth.security.PasswordPolicy;
import org.entcore.auth.services.SafeRedirectionService;
import org.entcore.auth.services.impl.*;
import org.entcore.auth.users.AuthRepositoryEvents;
import org.entcore.auth.users.DefaultUserAuthAccount;
import org.entcore.auth.users.NewDeviceWarningTask;
import org.entcore.auth.users.UserAuthAccount;
import org.entcore.common.datavalidation.utils.UserValidationFactory;
import org.entcore.common.email.EmailFactory;
import org.entcore.common.events.EventStore;
import org.entcore.common.events.EventStoreFactory;
import org.entcore.common.http.BaseServer;
import org.entcore.common.neo4j.Neo;
import org.entcore.common.notification.TimelineHelper;
import org.entcore.common.sms.SmsSenderFactory;

import java.security.InvalidKeyException;
import java.text.ParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static fr.wseduc.webutils.Utils.getOrElse;
import static fr.wseduc.webutils.Utils.isNotEmpty;

public class Auth extends BaseServer {

	@Override
	public void start(final Promise<Void> startPromise) throws Exception {
		final Promise<Void> promise = Promise.promise();
		super.start(promise);
		promise.future()
				.compose(init -> SharedDataHelper.getInstance().<String, Object>getLocalMulti(
						"server", "signKey", "smsProvider", "node", "emailValidationConfig", "skins", "event-store"))
				.compose(authMap -> SharedDataHelper.getInstance().<String, Object>getLocalAsyncMap("server")
						.map(asyncServerMap -> Pair.of(authMap, asyncServerMap)))
				.compose(configPair -> initAuth(configPair.getLeft(), configPair.getRight()))
				.onComplete(startPromise);
	}

	public Future<Void> initAuth(final Map<String, Object> authMap, final AsyncMap<String, Object> asyncAuthMap) {
		final EventBus eb = getEventBus(vertx);
		setDefaultResourceFilter(new AuthResourcesProvider(new Neo(vertx, eb, null)));
		final String JWT_PERIOD_CRON = "jwt-bearer-authorization-periodic";
		final String JWT_PERIOD = "jwt-bearer-authorization";

		final EventStore eventStore = EventStoreFactory.getFactory().getEventStore(Auth.class.getSimpleName());
		final UserAuthAccount userAuthAccount = new DefaultUserAuthAccount(vertx, config, eventStore, authMap);
		SafeRedirectionService.getInstance().init(vertx, config.getJsonObject("safeRedirect", new JsonObject()),
				(JsonObject) authMap.get("skins"));
		// Règle de robustesse des mots de passe, résolue par thème (1er / 2nd degré). Initialisée
		// ici, avant le service de comptes qui s'en sert pour les mots de passe provisoires.
		PasswordPolicy.init(config, (JsonObject) authMap.get("skins"));

		SmsSenderFactory.getInstance().init(vertx, config);
		UserValidationFactory.getFactory().setEventStore(eventStore, AuthEvent.SMS.name());
		final MfaService mfaService;
		try {
			mfaService = new DefaultMfaService(vertx, config, authMap).setEventStore(eventStore);
		} catch (InvalidKeyException e) {
			return Future.failedFuture(e);
		}

		final JsonObject oic = config.getJsonObject("openid-connect");
		final OpenIdConnectService openIdConnectService = (oic != null)
				? new DefaultOpendIdConnectService(oic.getString("iss"), vertx, oic.getString("keys"))
				: null;
		final boolean checkFederatedLogin = config.getBoolean("check-federated-login", false);
		final OAuthDataHandlerFactory oauthDataFactory = new OAuthDataHandlerFactory(
				openIdConnectService, checkFederatedLogin, config.getInteger("maxRetry", 5), config.getLong("banDelay", 900000L),
				config.getString("password-event-min-date"), config.getInteger("password-event-sync-default-value", 0),
				config.getJsonArray("oauth2-pw-client-enable-saml2"), eventStore,
				config.getBoolean("otp-disabled", false), config.getInteger("oauth2-token-expiration-time-seconds", 3600));

		final TimelineHelper timelineHelper = new TimelineHelper(vertx, eb, config);
		// Mémoire des appareils du compte : sert à la page « Appareils » du profil, aux
		// appareils de confiance, et à l'alerte de connexion depuis un appareil inconnu.
		final DeviceService deviceService = new MongoDbDeviceService();
		final NewDeviceNotifier newDeviceNotifier = new NewDeviceNotifier(deviceService, timelineHelper, config);
		// Clés d'appareil : magasin distinct de la mémoire des passages ci-dessus, qui est
		// écrite à chaque connexion. Une clé d'authentification ne s'écrit qu'à l'enrôlement
		// et à la révocation.
		final DeviceCredentialService deviceCredentialService = new MongoDbDeviceCredentialService();
		final DeviceChallengeStore deviceChallengeStore = new DeviceChallengeStore();

		AuthController authController = new AuthController(authMap);
		authController.setEventStore(eventStore);
		// Réglage facultatif : { "<client OAuth>": "<domaine>" } ; voir EmailFallback.
		authController.setEmailFallback(new EmailFallback(config.getJsonObject("oauth2-email-fallback")));
		authController.setUserAuthAccount(userAuthAccount);
		authController.setOauthDataFactory(oauthDataFactory);
		authController.setCheckFederatedLogin(checkFederatedLogin);
		authController.setMfaService(mfaService);
		authController.setNotification(timelineHelper);
		authController.setDeviceService(deviceService);
		authController.setNewDeviceNotifier(newDeviceNotifier);
		authController.setDeviceCredentialService(deviceCredentialService);
		addController(authController);

		// Clés d'appareil : enrôlement, liste et révocation. Permet d'authentifier le téléphone
		// d'une personne sans détenir son numéro, par une signature que seul le coffre matériel
		// de cet appareil peut produire.
		final DeviceAuthController deviceAuthController = new DeviceAuthController();
		deviceAuthController.setCredentialService(deviceCredentialService);
		deviceAuthController.setTicketService(new MongoDbDeviceTicketService());
		deviceAuthController.setApprovalService(new MongoDbDeviceApprovalService());
		// Facultatif : null si aucune configuration de notification n'est présente, auquel cas
		// l'approbation passe par le code affiché sur l'écran de connexion.
		deviceAuthController.setApprovalPusher(FcmDeviceApprovalPusher.create(vertx, config));

		// Filet contre les clés devenues inutilisables sans que personne ne l'ait signalé
		// (biométrie modifiée, téléphone perdu) : laissées actives, elles comptent comme second
		// facteur et enferment le compte dehors. Par défaut chaque nuit ; `device-keys-purge-cron`
		// et `device-keys-idle-days` permettent de régler ou de désactiver.
		final String deviceKeysCron = config.getString("device-keys-purge-cron", "0 30 3 * * ?");
		if (deviceKeysCron != null && !deviceKeysCron.trim().isEmpty()) {
			try {
				new CronTrigger(vertx, deviceKeysCron).schedule(new DormantDeviceKeysTask(
						deviceCredentialService, config.getLong("device-keys-idle-days")));
			} catch (ParseException e) {
				return Future.failedFuture(e);
			}
		}
		deviceAuthController.setChallengeStore(deviceChallengeStore);
		deviceAuthController.setNewDeviceNotifier(newDeviceNotifier);
		deviceAuthController.setEventStore(eventStore);
		addController(deviceAuthController);

		// Mode assistance : ouverture, fermeture et état d'une session d'assistance.
		final ImpersonationController impersonationController = new ImpersonationController();
		impersonationController.setEventStore(eventStore);
		impersonationController.setImpersonationService(new DefaultImpersonationService());
		addController(impersonationController);

		// Démonstration : entrée par le lien personnel reçu après une demande de découverte.
		final DemoAccessController demoAccessController = new DemoAccessController();
		demoAccessController.setEventStore(eventStore);
		addController(demoAccessController);

		final ConfigurationController configurationController = new ConfigurationController();
		configurationController.setConfigurationService(new DefaultConfigurationService());
		addController(configurationController);
		final JwtVerifier jwtVerifier;
		if (getOrElse(config.getBoolean(JWT_PERIOD), true)) {
			jwtVerifier = new JwtVerifier(vertx);
			oauthDataFactory.setJwtVerifier(jwtVerifier);
		} else {
			jwtVerifier = null;
		}

		final String customTokenEncryptKey = config.getString("custom-token-encrypt-key", UUID.randomUUID().toString());
		final String signKey = (String) authMap.get("signKey");

		CustomTokenHelper.setEncryptKey(customTokenEncryptKey);
		CustomTokenHelper.setSignKey(signKey);

		final String samlMetadataFolder = config.getString("saml-metadata-folder");
		if (samlMetadataFolder != null && !samlMetadataFolder.trim().isEmpty()) {
			vertx.fileSystem().readDir(samlMetadataFolder, new Handler<AsyncResult<List<String>>>() {
				@Override
				public void handle(AsyncResult<List<String>> event) {
					if (event.succeeded() && event.result().size() > 0) {
						try {
							log.info("Loading SAML metadata from folder : " + samlMetadataFolder +
									" (" + event.result().size() + " file(s) found)");
							final SamlHelper samlHelper = new SamlHelper(vertx,
									new DefaultServiceProviderFactory(config.getJsonObject("saml-services-providers")),
									signKey
							);
							oauthDataFactory.setSamlHelper(samlHelper);

							SamlController samlController = new SamlController((JsonObject) authMap.get("skins"));
							JsonObject conf = config;

							vertx.deployVerticle(SamlValidator.class,
									new DeploymentOptions().setConfig(conf).setWorker(true));
							samlController.setEventStore(eventStore);
							samlController.setUserAuthAccount(userAuthAccount);
							samlController.setNewDeviceNotifier(newDeviceNotifier);
							samlController.setSamlHelper(samlHelper);
							samlController.setSignKey(signKey);
							samlController.setSamlWayfParams(config.getJsonObject("saml-wayf"));
							samlController.setIgnoreCallBackPattern(config.getString("ignoreCallBackPattern"));
							addController(samlController);
							if (asyncAuthMap != null) {
								String loginUri = config.getString("loginUri");
								String callbackParam = config.getString("callbackParam");
								if (loginUri != null && !loginUri.trim().isEmpty()) {
									asyncAuthMap.putIfAbsent("loginUri", loginUri)
										.onFailure(ex -> log.error("Error when put loginUri", ex));
								}
								if (callbackParam != null && !callbackParam.trim().isEmpty()) {
									asyncAuthMap.putIfAbsent("callbackParam", callbackParam)
										.onFailure(ex -> log.error("Error when put callbackParam", ex));
								}
								final JsonObject authLocations = config.getJsonObject("authLocations");
								if (authLocations != null && authLocations.size() > 0) {
									asyncAuthMap.putIfAbsent("authLocations", authLocations.encode())
										.onFailure(ex -> log.error("Error when put authLocations", ex));
								}
							}
						} catch (Exception e) {
							log.error("Saml loading error.", e);
						}
					} else if (event.failed()) {
						log.error("Unable to read saml-metadata-folder : " + samlMetadataFolder +
								". SamlController will not be loaded.", event.cause());
					} else {
						log.warn("saml-metadata-folder : " + samlMetadataFolder +
								" is empty. SamlController will not be loaded.");
					}
				}
			});
		}
		final JsonObject openidFederate = config.getJsonObject("openid-federate");
		final JsonObject openidConnect = config.getJsonObject("openid-connect");
		final OpenIdConnectController openIdConnectController;
		if (openidFederate != null || openidConnect != null) {
			openIdConnectController = new OpenIdConnectController();
			openIdConnectController.setNewDeviceNotifier(newDeviceNotifier);
			addController(openIdConnectController);
		} else {
			openIdConnectController = null;
		}
		if (openidConnect != null) {
			final String certsPath = openidConnect.getString("certs");
			if (isNotEmpty(certsPath)) {
				JWT.listCertificates(vertx, certsPath, new Handler<JsonObject>() {
					@Override
					public void handle(JsonObject certs) {
						openIdConnectController.setCertificates(certs);
						openIdConnectController.setJwksFormat(JWT.generateJwks(certs));
					}
				});
			}
		}
		if (openidFederate != null) {
			openIdConnectController.setEventStore(eventStore);
			openIdConnectController.setUserAuthAccount(userAuthAccount);
			openIdConnectController.setSignKey(signKey);
			openIdConnectController.setOpenIdConnectServiceProviderFactory(
					new DefaultOpenIdServiceProviderFactory(vertx, openidFederate.getJsonObject("domains")));
			openIdConnectController.setSubMapping(openidFederate.getBoolean("authorizeSubMapping", false));
			openIdConnectController.setActivationThemes(config.getJsonObject("activation-themes", new JsonObject()));

			final JsonArray authorizedHostsLogin = openidFederate.getJsonArray("authorizedHostsLogin");
			if (authorizedHostsLogin != null && authorizedHostsLogin.size() > 0) {
				authController.setAuthorizedHostsLogin(authorizedHostsLogin);
			}
		}

		final JsonObject NDWConf = config.getJsonObject("new-device-warning");
		NewDeviceWarningTask NDWTask = null;
		if(NDWConf != null) {
			String cron = NDWConf.getString("cron");
			EmailFactory emailFactory = EmailFactory.getInstance();
			boolean warnADMC = NDWConf.getBoolean("warn-admc", false);
			boolean warnADML = NDWConf.getBoolean("warn-adml", false);
			boolean warnUsers = NDWConf.getBoolean("warn-users", false);
			int scoreThreshold = NDWConf.getInteger("score-threshold", 2).intValue();
			int batchLimit = NDWConf.getInteger("batch-limit", 4000).intValue();
			String processInterval = NDWConf.getString("process-interval");
			NDWTask = new NewDeviceWarningTask(vertx, config, emailFactory.getSender(), config.getString("email"),
					warnADMC, warnADML, warnUsers, scoreThreshold, batchLimit, processInterval,
					(String) authMap.get("event-store"));
			// Add controller to trigger the task via API
			addController(new TaskController(NDWTask));
			// Schedule the task from cron expression
			if (cron != null && !cron.trim().isEmpty()) {
				try {
					new CronTrigger(vertx, cron).schedule(NDWTask);
				} catch (ParseException e) {
					return Future.failedFuture(e);
				}
			}
		}

		addController(new TestController(NDWTask));

		CanopeCasClient canopeController = new CanopeCasClient(authController);
		addController(canopeController);

		setRepositoryEvents(new AuthRepositoryEvents(NDWTask));

		addController(new RedirectController());

		// Zones géographiques autorisées pour se connecter + carte des IP de connexion
		addController(new GeoAccessController());
		addController(new IpBanController());
		org.entcore.auth.services.BehaviorEventsPublisher.start(vertx, config);

		if (config.containsKey("carbonio-base-url")
				&& config.containsKey("carbonio-redirect-url")
				&& config.containsKey("carbonio-domain-key")) {
			addController(new CarbonioPreauthController());
		}

		if (jwtVerifier != null) {
			DataHandler data = oauthDataFactory.create(new HttpServerRequestAdapter(null));
			((OAuthDataHandler) data).getClientsByGrantType(vertx, jwtVerifier);
			vertx.setPeriodic((config.containsKey(JWT_PERIOD_CRON)
					&& (config.getLong(JWT_PERIOD_CRON) != null)) ? config.getLong(JWT_PERIOD_CRON) : 60000,
					new Handler<Long>() {
				@Override
				public void handle(Long event) {
					((OAuthDataHandler) data).getClientsByGrantType(vertx, jwtVerifier);
				}
			});
		}
		return Future.succeededFuture();
	}

}
