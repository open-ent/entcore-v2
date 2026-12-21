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

package org.entcore.auth.controllers;

import org.entcore.common.http.filter.Trace;

import fr.wseduc.bus.BusAddress;
import fr.wseduc.rs.*;
import fr.wseduc.security.ActionType;
import fr.wseduc.security.SecuredAction;
import fr.wseduc.webutils.Either;
import fr.wseduc.webutils.I18n;
import fr.wseduc.webutils.Utils;
import fr.wseduc.webutils.http.BaseController;
import fr.wseduc.webutils.http.Renders;
import fr.wseduc.webutils.http.response.DefaultResponseHandler;
import fr.wseduc.webutils.logging.Tracer;
import fr.wseduc.webutils.logging.TracerFactory;
import fr.wseduc.webutils.request.CookieHelper;
import fr.wseduc.webutils.request.RequestUtils;
import fr.wseduc.webutils.security.SecureHttpServerRequest;
import io.vertx.core.CompositeFuture;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.eventbus.Message;
import io.vertx.core.http.*;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jp.eisbahn.oauth2.server.async.Handler;
import jp.eisbahn.oauth2.server.data.DataHandler;
import jp.eisbahn.oauth2.server.data.DataHandlerFactory;
import jp.eisbahn.oauth2.server.endpoint.ProtectedResource;
import jp.eisbahn.oauth2.server.endpoint.Token;
import jp.eisbahn.oauth2.server.endpoint.Token.Response;
import jp.eisbahn.oauth2.server.exceptions.OAuthError;
import jp.eisbahn.oauth2.server.exceptions.OAuthError.AccessDenied;
import jp.eisbahn.oauth2.server.exceptions.Try;
import jp.eisbahn.oauth2.server.fetcher.accesstoken.AccessTokenFetcherProvider;
import jp.eisbahn.oauth2.server.fetcher.accesstoken.impl.DefaultAccessTokenFetcherProvider;
import jp.eisbahn.oauth2.server.fetcher.clientcredential.ClientCredentialFetcher;
import jp.eisbahn.oauth2.server.fetcher.clientcredential.ClientCredentialFetcherImpl;
import jp.eisbahn.oauth2.server.granttype.GrantHandlerProvider;
import jp.eisbahn.oauth2.server.granttype.impl.DefaultGrantHandlerProvider;
import jp.eisbahn.oauth2.server.models.AuthInfo;
import jp.eisbahn.oauth2.server.models.ClientCredential;
import jp.eisbahn.oauth2.server.models.Request;
import jp.eisbahn.oauth2.server.models.UserData;
import org.entcore.auth.adapter.ResponseAdapterFactory;
import org.entcore.auth.adapter.UserInfoAdapter;
import org.entcore.auth.oauth.EmailFallback;
import org.entcore.auth.oauth.HttpServerRequestAdapter;
import org.entcore.auth.oauth.JsonRequestAdapter;
import org.entcore.auth.oauth.OAuthDataHandler;
import org.entcore.auth.pojo.SendPasswordDestination;
import org.entcore.auth.security.ClientDevice;
import org.entcore.auth.security.SessionCookies;
import org.entcore.auth.security.PasswordPolicy;
import org.entcore.auth.services.DeviceCredentialService;
import org.entcore.auth.services.DeviceService;
import org.entcore.auth.services.MfaService;
import org.entcore.auth.services.NewDeviceNotifier;
import org.entcore.auth.services.SafeRedirectionService;
import org.entcore.auth.services.impl.OpenIdSloServiceImpl;
import org.entcore.auth.users.UserAuthAccount;
import org.entcore.common.datavalidation.UserValidation;
import org.entcore.common.events.EventStore;
import org.entcore.common.events.impl.GenericEventStore;
import org.entcore.common.http.filter.*;
import org.entcore.common.impersonation.Impersonation;
import org.entcore.common.notification.TimelineHelper;
import org.entcore.common.neo4j.Neo4j;
import org.entcore.common.redis.Redis;
import org.entcore.common.redis.RedisClient;
import org.entcore.common.user.DefaultFunctions;
import org.entcore.common.user.UserInfos;
import org.entcore.common.user.UserUtils;
import org.entcore.common.utils.MapFactory;
import org.entcore.common.utils.Mfa;
import org.entcore.common.utils.StringUtils;
import org.entcore.common.validation.PhoneValidation;
import org.entcore.common.validation.StringValidation;
import org.vertx.java.core.http.RouteMatcher;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static fr.wseduc.webutils.Utils.*;
import static fr.wseduc.webutils.request.RequestUtils.getTokenHeader;
import static org.entcore.auth.oauth.OAuthAuthorizationResponse.*;
import static org.entcore.common.http.response.DefaultResponseHandler.defaultResponseHandler;

public class AuthController extends BaseController {

	private DataHandlerFactory oauthDataFactory;
	private Token token;
	private ProtectedResource protectedResource;
	private UserAuthAccount userAuthAccount;
	private static final Tracer trace = TracerFactory.getTracer("auth");
	private EventStore eventStore;
	private Map<Object, Object> invalidEmails;
	private JsonArray authorizedHostsLogin;
	private ClientCredentialFetcher clientCredentialFetcher;
	private long sessionsLimit;
	private HttpClient sessionLimitConfClient;
	private JsonArray ipAllowedByPassLimit;
	protected final SafeRedirectionService redirectionService = SafeRedirectionService.getInstance();
	private MfaService mfaSvc;
	private OpenIdSloServiceImpl sloServiceImpl;
	private Set<String> clientIdsAuthorized = new HashSet();
	// E-mail de substitution par client OAuth (Moodle…) pour les comptes sans e-mail ; sans effet par défaut.
	private EmailFallback emailFallback = EmailFallback.NONE;

	public enum AuthEvent {
		ACTIVATION, LOGIN, SMS,
		// Tentative de connexion refusée (mot de passe erroné, compte/profil bloqué, OTP expiré…) sur
		// un compte existant — alimente le journal « Tentatives de connexion » du dashboard
		// d'administration (dashboard/admin/audit), en complément du blocage temporaire "logban" côté
		// Redis (éphémère, cf. OAuthDataHandler#incrBanAuthentication) qui, lui, ne garde pas d'historique.
		LOGIN_FAILURE
	}
	public static final String CREATE_SESSION_ADRESS = "auth.createSession";

	private PasswordPolicy passwordPolicy;
	private String smsProvider;
	private boolean slo;
	private List<String> internalAddress;
	/** Secret partagé avec le dashboard pour fermer les sessions d'un compte (cf. dropSessionsInternal). */
	private String internalSessionSecret;
	private boolean checkFederatedLogin = false;
	private long jwtTtlSeconds;
	private TimelineHelper notification;
	private DeviceService deviceService;
	private NewDeviceNotifier newDeviceNotifier;
	private DeviceCredentialService deviceCredentialService;
	private RedisClient loginBanRedisClient;
	private int pwMaxRetry;
	private long pwBanDelay;
	private static final String LOGIN_BAN_KEY = "logban:";
	private static final String LOGIN_BAN_IP_KEY = "logbanip:";
	private final Map<String, Object> server;

	public AuthController(Map<String, Object> server) {
		this.server = server;
	}

	@Override
	public void init(Vertx vertx, JsonObject config, RouteMatcher rm,
			Map<String, fr.wseduc.webutils.security.SecuredAction> securedActions) {
		super.init(vertx, config, rm, securedActions);
		GrantHandlerProvider grantHandlerProvider = new DefaultGrantHandlerProvider();
		clientCredentialFetcher = new ClientCredentialFetcherImpl();
		token = new Token();
		token.setDataHandlerFactory(oauthDataFactory);
		token.setGrantHandlerProvider(grantHandlerProvider);
		token.setClientCredentialFetcher(clientCredentialFetcher);
		AccessTokenFetcherProvider accessTokenFetcherProvider = new DefaultAccessTokenFetcherProvider();
		protectedResource = new ProtectedResource();
		protectedResource.setDataHandlerFactory(oauthDataFactory);
		protectedResource.setAccessTokenFetcherProvider(accessTokenFetcherProvider);
		// La règle de robustesse dépend du thème servi (1er / 2nd degré) : elle est résolue à
		// chaque requête à partir de la table "skins", cf. PasswordPolicy. Normalement déjà
		// initialisée par le verticle Auth ; le repli couvre les tests qui montent le seul
		// contrôleur.
		if (PasswordPolicy.getInstance() == null) {
			PasswordPolicy.init(config, (JsonObject) (server != null ? server.get("skins") : null));
		}
		passwordPolicy = PasswordPolicy.getInstance();
		JsonArray authorizedSessions = getOrElse(config.getJsonArray("authorize-mobile-session"), new JsonArray());
		authorizedSessions.forEach(session -> clientIdsAuthorized.add((String) session));
		if (server != null && server.get("smsProvider") != null)
			smsProvider = (String) server.get("smsProvider");
		slo = config.getBoolean("slo", false);
		sessionsLimit = config.getLong("sessions-limit", 0L);
		log.info("Initial Session limit : " + sessionsLimit);
		jwtTtlSeconds = config.getLong("jwt-ttl-seconds", 600L);
		final JsonObject sessionLimitConfig = config.getJsonObject("session-limit-config");
		if (sessionLimitConfig != null && isNotEmpty(sessionLimitConfig.getString("uri")) && isNotEmpty(sessionLimitConfig.getString("platform"))) {
			// TODO replace http conf with pg referencial
			try {
				final URI sessionLimitConfigUri = new URI(sessionLimitConfig.getString("uri"));
				final String sessionLimitConfigHost = sessionLimitConfigUri.getHost();
				final HttpClientOptions sessionLimitOptions = new HttpClientOptions()
					.setDefaultHost(sessionLimitConfigUri.getHost())
					.setDefaultPort(sessionLimitConfigUri.getPort())
					.setSsl("https".equals(sessionLimitConfigUri.getScheme()))
					.setMaxPoolSize(sessionLimitConfig.getInteger("poolSize", 2))
					.setKeepAlive(false)
					.setConnectTimeout(sessionLimitConfig.getInteger("timeout", 10000));
				if ("https".equals(sessionLimitConfigUri.getScheme())) {
					sessionLimitOptions.setForceSni(true);
				}
				sessionLimitConfClient = vertx.createHttpClient(sessionLimitOptions);
				vertx.setPeriodic(sessionLimitConfig.getLong("delay-refresh-session-limit", 300000L), sessionLimitHandler -> {
					sessionLimitConfClient.request(HttpMethod.GET, "/session/limit")
					.map(req -> req.putHeader("Host", sessionLimitConfigHost))
					.flatMap(HttpClientRequest::send)
					.onSuccess(clientResp -> {
						if (clientResp.statusCode() == 200) {
							clientResp.bodyHandler(sessionLimitBuffer -> {
								final JsonObject sessionLimitConfJson = new JsonObject(sessionLimitBuffer.toString("UTF-8"));
								if (sessionLimitConfJson.getLong(sessionLimitConfig.getString("platform")) != null) {
									final Long sessionsLimitTmp = sessionLimitConfJson.getLong(sessionLimitConfig.getString("platform"));
									if (sessionsLimitTmp != null && ((long) sessionsLimitTmp) != sessionsLimit) {
										sessionsLimit = sessionsLimitTmp;
										log.info("Update Session limit : " + sessionsLimit);
									}
								}
							});
						}
					})
					.onFailure(th -> log.error("Cannot update session limit", th));
				});
			} catch (URISyntaxException e) {
				log.error("Bad session limit confi URI", e);
			}
		}
		ipAllowedByPassLimit = getOrElse(config.getJsonArray("ip-allowed-by-pass-limit"), new JsonArray());

		invalidEmails = MapFactory.getSyncClusterMap("invalidEmails", vertx);
		internalAddress = config.getJsonArray("internalAddress",
				new JsonArray().add("localhost").add("127.0.0.1")).getList();
		internalSessionSecret = config.getString("internalSessionSecret", "");
		if (!org.entcore.auth.security.InternalSecret.configured(internalSessionSecret)) {
			log.info("[auth] Fermeture interne des sessions inactive (internalSessionSecret absent ou trop court).");
		}
		sloServiceImpl = new OpenIdSloServiceImpl(vertx, oauthDataFactory);
		// Politique de blocage temporaire (mêmes clés que la fabrique OAuthDataHandler).
		pwMaxRetry = config.getInteger("maxRetry", 5);
		pwBanDelay = config.getLong("banDelay", 900000L);
		try {
			loginBanRedisClient = Redis.getClient();
		} catch (Exception e) {
			log.warn("Redis client unavailable, temporary login bans dashboard will be disabled", e);
			loginBanRedisClient = null;
		}
	}

	/**
	 * This method listens for
	 * messages on the"openid"
	 * address to
	 * process Single Log-Out (SLO) for OpenID Connect clients. It initializes a
	 * logout token and a list of client objects. For each message, it extracts the
	 * user ID, fetches authorizations for that user, and deletes associated tokens.
	 * It then constructs a client object for each authorization, ensuring
	 * uniqueness in the client list. For each unique client, it requests a logout
	 * token and, upon receiving it, triggers logout requests for each client. This
	 * process ensures the user is logged out from all registered clients.
	 **/
	@BusAddress("openid")
	public void sloOpenId(final Message<JsonObject> message) {
		if (message != null && message.body().getString("action").equals("oidc-slo")) {
			sloServiceImpl.sloOpenId(message);
		}
	}

	@Get("/oauth2/auth")
	public void authorize(final HttpServerRequest request) {
		final String responseType = request.params().get("response_type");
		final String clientId = request.params().get("client_id");
		final String redirectUri = request.params().get("redirect_uri");
		final String scope = request.params().get("scope");
		final String state = request.params().get("state");
		final String nonce = request.params().get("nonce");
		final String sessionId = CookieHelper.getInstance().getSigned("oneSessionId", request);
		// Une session d'assistance ne délivre pas d'identité au-dehors : sans ce garde-fou, un
		// administrateur en assistance obtiendrait un code OAuth2 au nom de l'usager et
		// rebondirait vers un service tiers (GAR, connecteurs) hors de tout contrôle. La route
		// n'est pas @SecuredAction : le filtre d'action commun ne la voit pas, le contrôle est
		// donc posé ici.
		if (Impersonation.denyIfImpersonated(request)) {
			return;
		}
		if ("code".equals(responseType) && clientId != null && !clientId.trim().isEmpty()) {
			if (isNotEmpty(scope)) {
				log.info(getIp(request) + " - Initialisation de connexion OAuth2 - Client " + clientId + " - Service " + redirectUri);

				final DataHandler data = oauthDataFactory.create(new HttpServerRequestAdapter(request));
				data.validateClientById(clientId, new Handler<Boolean>() {

					@Override
					public void handle(Boolean clientValid) {
						if (Boolean.TRUE.equals(clientValid)) {
							UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {

								@Override
								public void handle(UserInfos user) {
									if (user != null && user.getUserId() != null) {
										final JsonObject eventAttributes = GenericEventStore.generateEventAttributesFromRequest(request);
										((OAuthDataHandler) data).createOrUpdateAuthInfo(clientId, user.getUserId(),
												scope, redirectUri, nonce, sessionId, eventAttributes, new Handler<AuthInfo>() {

													@Override
													public void handle(AuthInfo auth) {
														if (auth != null) {
															code(request, redirectUri, auth.getCode(), state, nonce);
														} else {
															serverError(request, redirectUri, state);
														}
													}
												});
									} else {
										redirectToLogin(request, responseType, clientId, redirectUri, scope, state, nonce);
										//viewLogin(request, null, request.uri());
									}
								}
							});
						} else {
							unauthorizedClient(request, redirectUri, state);
						}
					}
				});
			} else {
				invalidScope(request, redirectUri, state);
			}
		} else {
			invalidRequest(request, redirectUri, state);
		}
	}

	private void redirectToLogin(HttpServerRequest request, String responseType, String clientId, String redirectUri, String scope, String state, String nonce) {
		String path = "/auth/oauth2/auth?state=%s&scope=%s&response_type=%s&redirect_uri=%s&client_id=%s";
		if (!StringUtils.isEmpty(nonce)) path += "&nonce=%s";

		String location = "";
		try {
			final String responseTypeEnc = URLEncoder.encode(responseType, StandardCharsets.UTF_8.toString());
			final String clientIdEnc = URLEncoder.encode(clientId, StandardCharsets.UTF_8.toString());
			final String redirectUriEnc = URLEncoder.encode(redirectUri, StandardCharsets.UTF_8.toString());
			final String scopeEnc = URLEncoder.encode(scope, StandardCharsets.UTF_8.toString());
			final String stateEnc = URLEncoder.encode(state, StandardCharsets.UTF_8.toString());
			final String pathFormated;
			if (!StringUtils.isEmpty(nonce)) {
				final String nonceEnc = URLEncoder.encode(nonce, StandardCharsets.UTF_8.toString());
				pathFormated = String.format(path, stateEnc, scopeEnc, responseTypeEnc, redirectUriEnc, clientIdEnc, nonceEnc);
			} else {
				pathFormated = String.format(path, stateEnc, scopeEnc, responseTypeEnc, redirectUriEnc, clientIdEnc);
			}
			final String callback = URLEncoder.encode(pathFormated, StandardCharsets.UTF_8.toString());
			final String cookieCallback = getScheme(request) + "://" + getHost(request) + pathFormated;
			if (config.containsKey("oauthLoginUri")) {
				final String authLocation;
				final String host = Renders.getHost(request);
				if (config.getValue("oauthLoginUri") instanceof String) authLocation = config.getString("oauthLoginUri");
				else authLocation = config.getJsonObject("oauthLoginUri", new JsonObject()).getString(host);
				location = extractLocation(authLocation, request, callback, cookieCallback);
				location = String.format("%s?callback=%s", location, URLEncoder.encode(cookieCallback, StandardCharsets.UTF_8.toString()));
			} else if (config.containsKey("authLocations")) {
				final String host = Renders.getHost(request);
				final String authLocation = config.getJsonObject("authLocations", new JsonObject()).getJsonObject(host, new JsonObject()).getString("loginUri");
				location = extractLocation(authLocation, request, callback, cookieCallback);
			} else if (config.containsKey("loginUri")) {
				final String authLocation = config.getString("loginUri");
				location = extractLocation(authLocation, request, callback, cookieCallback);
			}

			if (location == null || location.isEmpty()) {
				location = String.format("%s?callback=%s", AbstractFederateController.LOGIN_PAGE, callback);
			}
		} catch (UnsupportedEncodingException e) {
			log.error("Encoding exception in redirectToLogin method", e);
		}

		if (location.startsWith("http")) {
			redirect(request, location, "");
		} else {
			redirect(request, location);
		}
	}

	/**
	 * Extract location and set cookie for external login page.
	 * @param authLocation authLocation
	 * @return location
	 */
	private String extractLocation(final String authLocation, HttpServerRequest request, String callback, String cookieCallback) {
		String location = null;
		if (authLocation != null && !AbstractFederateController.LOGIN_PAGE.equals(authLocation)) {
			if (AbstractFederateController.WAYF_PAGE.equals(authLocation)) {
				location = String.format("%s?callback=%s", AbstractFederateController.WAYF_PAGE, callback);
			} else {
				//external login page
				location = authLocation;
			}
			CookieHelper.getInstance().setSigned("callback", cookieCallback, 600, request);
		}
		return location;
	}

	/** 
	 * Endpoint to convert a valid OAuth2 token in another platform-recognized token representing a user session.
	 * @param request Set to "QueryParam" to produce a JWT reusable in HTTP query params.
	 * @return JSON {"token_type":"QueryParam", "access_token":stringified token, "expires_in":number of seconds}
	 */
	@Get("/oauth2/token")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void createTokenFromOAuth2(final HttpServerRequest request) {
		final String tokenType = request.params().get("type");
		if( !(request instanceof SecureHttpServerRequest) || StringUtils.isEmpty(tokenType) ) {
			badRequest(request);
			return;
		}
		final String oauth2 = AppOAuthResourceProvider.getTokenId((SecureHttpServerRequest) request).orElse(null);
		if( oauth2==null ){
			badRequest(request);
			return;
		}
		/* Do not check if oauth token is valid for the current user, just create a new token derived from it. */
		if( "queryparam".equalsIgnoreCase(tokenType) ) {
			// Create a token to use in HTTP query params => a JWT with a short validity period.
			final Request req = new HttpServerRequestAdapter(request);
			final DataHandler data = oauthDataFactory.create(req);
			data.getAccessToken(oauth2, access -> {
				if (access == null || access.getAuthId() == null) {
					unauthorized(request);
					return;
				}
				data.getAuthInfoById(access.getAuthId(), authInfo -> {
					if(authInfo==null) {
						unauthorized(request);
						return;
					}
					renderJson(request, createQueryParamToken(request, authInfo.getUserId(), authInfo.getClientId(), jwtTtlSeconds));
				});
			});
		} else {
			badRequest(request);
		}
	}

	private JsonObject createQueryParamToken(final HttpServerRequest request, String userId, String clientId, final long ttlInSeconds) {
		final JsonObject result = new JsonObject()
			.put("token_type", "QueryParam");
		try {
			return result
				.put("access_token", UserUtils.createJWTForQueryParam(vertx, userId, clientId, ttlInSeconds, request, (String) server.get("signKey")))
				.put("expires_in", ttlInSeconds);
		} catch(Exception e) {
			return result.put("expires_in", 0).putNull( "access_token" );
		}
	}

	@Post("/oauth2/token")
	public void token(final HttpServerRequest request) {
		request.setExpectMultipart(true);
		request.endHandler(new io.vertx.core.Handler<Void>() {

			@Override
			public void handle(Void v) {
				final Request req = new HttpServerRequestAdapter(request);
				token.handleRequest(req, new Handler<Response>() {

					@Override
					public void handle(Response response) {
						if (sessionsLimit > 0L && !ipAllowedByPassLimit.contains(getIp(request))) {
							UserUtils.getSessionsNumber(eb, ar -> {
								if (ar.succeeded()) {
									if (ar.result() > sessionsLimit) {
										renderJson(request, new JsonObject().put("error","quota_overflow"), 509);
									} else {
										this.oauthTokenHandle(response);
									}
								} else {
									renderJson(request, new JsonObject().put("error","quota_overflow"), 509);
								}
							});
						} else {
							this.oauthTokenHandle(response);
						}
					}

					private void oauthTokenHandle(Response response) {
						final String grantType = req.getParameter("grant_type");
						final UserData userData = response.getUserData();
						final String clientId = req.getParameter("client_id");
						if (response.getCode() == 200 && ("password".equals(grantType) ||
								"refresh_token".equals(grantType) ||
								"saml2".equals(grantType) ||
								"custom_token".equals(grantType))) {
							final ClientCredential clientCredential = clientCredentialFetcher.fetch(req);
							final Promise<String> futureUserId = Promise.promise();
							if ("password".equals(grantType)) {
								final String login = req.getParameter("username");
								trace.info(getIp(request) + " - Connexion de l'utilisateur " + login + " - Referer " + request.headers().get("Referer"));
								futureUserId.complete(userData.getId());
								eventStore.createAndStoreEvent(AuthEvent.LOGIN.name(), login, clientCredential.getClientId(), request);
								userAuthAccount.storeDomainByLogin(login, getHost(request), getScheme(request), new io.vertx.core.Handler<Boolean>() {
									@Override
									public void handle(Boolean event) {
										if (Boolean.FALSE.equals(event)) {
											log.error("[OAUTH] Error while storing last known domain for user " + login);
										}
									}
								});
							} else if ("refresh_token".equals(grantType)) {
								final DataHandler data = oauthDataFactory.create(req);
								data.getAuthInfoByRefreshToken(req.getParameter("refresh_token"), authInfo -> {
									if (authInfo == null) {
										futureUserId.fail("auth.info.not.found");
									} else {
										final String id = authInfo.getUserId();
										trace.info(getIp(request) + " - Reconnexion de l'utilisateur " + id + " - Referer " + request.headers().get("Referer"));
										futureUserId.complete(id);
										storeLoginEventAndDomain(request, clientCredential, id);
									}
								});
							} else if ("saml2".equals(grantType) || "custom_token".equals(grantType)) {
								if(userData != null) {
									trace.info(getIp(request) + " - Connexion de l'utilisateur fédéré " + userData.getLogin() + " - Referer " + request.headers().get("Referer"));
								}
								storeLoginEventAndDomain(request, clientCredential, userData.getId());
								futureUserId.complete(userData.getId());
								if (isNotEmpty(userData.getActivationCode())) {
									activateUser(userData.getActivationCode(), userData.getLogin(),
											userData.getEmail(), userData.getMobile(), userData.getSource(), request);
								}
							}
							if (clientIdsAuthorized.contains(clientId)) {
								futureUserId.future().onSuccess(userId -> {
									createSessionForMobile(userId, response, request);
									trace.info(String.format(
											"%s - Session mobile crée pour l'utilisateur %s - ClientID %s - Referer %s",
											getIp(request), req.getParameter("username"), clientId,
											request.headers().get("Referer")));
								}).onFailure(th -> {
									log.warn("Could not create a session for the user", th);
									renderJson(request, new JsonObject(response.getBody()), response.getCode());
								});
							} else {
								renderJson(request, new JsonObject(response.getBody()), response.getCode());
							}

						} else {
							if (response.getCode() != 200) {
								String errorString = new JsonObject(response.getBody()).getString("error_description");
								if (OAuthDataHandler.AUTH_ERROR_AUTHENTICATION_FAILED.equals(errorString)) {
									trace.info(String.format(
											"%s - Erreur de connexion ( %s ) pour l'utilisateur %s - Referer %s",
											getIp(request), OAuthDataHandler.AUTH_ERROR_AUTHENTICATION_FAILED,
											req.getParameter("username"), request.headers().get("Referer")));
								} else if (OAuthDataHandler.AUTH_ERROR_BLOCKED_USER.equals(errorString)) {
									trace.info(String.format(
											"%s - Erreur de connexion ( %s ) pour l'utilisateur %s - Referer %s",
											getIp(request), OAuthDataHandler.AUTH_ERROR_BLOCKED_USER,
											req.getParameter("username"), request.headers().get("Referer")));
								} else if ("auth.error.ban".equals(errorString)) {
									trace.info(String.format(
											"%s - Erreur de connexion ( %s ) pour l'utilisateur %s - Referer %s",
											getIp(request), "auth.error.ban", req.getParameter("username"),
											request.headers().get("Referer")));
								} else if (OAuthDataHandler.AUTH_ERROR_BLOCKED_PROFILETYPE.equals(errorString)) {
									trace.info(String.format(
											"%s - Erreur de connexion ( %s ) pour l'utilisateur %s - Referer %s",
											getIp(request), OAuthDataHandler.AUTH_ERROR_BLOCKED_PROFILETYPE,
											req.getParameter("username"), request.headers().get("Referer")));
								} else {
									trace.info(String.format(
											"%s - Erreur de connexion pour l'utilisateur - Referer %s",
											getIp(request), request.headers().get("Referer")));
								}
							} else {
								//create login event for AuthorizationCode, ClientCredentials, etc.
								eventStore.createAndStoreEventByUserId(AuthEvent.LOGIN.name(), userData.getId(), clientId, request);
							}

							renderJson(request, new JsonObject(response.getBody()), response.getCode());
						}
					}

					private void storeLoginEventAndDomain(final HttpServerRequest request, final ClientCredential clientCredential,
							String id) {
						eventStore.createAndStoreEventByUserId(AuthEvent.LOGIN.name(), id, clientCredential.getClientId(), request);
						userAuthAccount.storeDomain(id, getHost(request), getScheme(request), new io.vertx.core.Handler<Boolean>() {
							@Override
							public void handle(Boolean event) {
								if (Boolean.FALSE.equals(event)) {
									log.error("[OAUTH] Error while storing last known domain for user " + id);
								}
							}
						});
					}


					private void activateUser(final String activationCode, final String login, String email, String mobile, String source,
							final HttpServerRequest request) {
						final String theme = config.getJsonObject("activation-themes", new JsonObject())
								.getJsonObject(Renders.getHost(request), new JsonObject()).getString(source);
						userAuthAccount.activateAccountWithRevalidateTerms(login, activationCode, UUID.randomUUID().toString(),
								email, mobile, theme, request, activated -> {
								if (activated.isRight() && activated.right().getValue() != null) {
									trace.info(getIp(request) + " - Activation fédérée mobile du compte utilisateur " + login + " - Referer " + request.headers().get("Referer"));
									eventStore.createAndStoreEvent(AuthController.AuthEvent.ACTIVATION.name(), login, request);
								} else {
									trace.info(getIp(request) + " - Echec de l'activation fédérée mobile : compte utilisateur " + login + " introuvable ou déjà activé" + " - Referer " + request.headers().get("Referer"));
								}
						});
					}

				});
			}
		});
	}

	@Post("/oauth2/token-as-cookie")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	@ApiDoc("Gives back a cookie to the user corresponding to its jwtToken")
	public void tokenAsCookie(final HttpServerRequest request) {
		UserUtils.getAuthenticatedUserInfos(eb, request).onSuccess(user -> {
			final Optional<String> jwtToken = getTokenHeader(request);
			if(jwtToken.isPresent()) {
				final String oneSessionId = UUID.randomUUID().toString();
				UserUtils.createSessionWithId(eb, user.getUserId(), oneSessionId, false)
				.onSuccess(e -> {
					log.debug("[AuthController@tokenAsCookie] Session created for user");
					final long timeout = config.getLong("cookie_timeout", Long.MIN_VALUE);
					CookieHelper.getInstance().setSigned("oneSessionId", oneSessionId, timeout, request);
					CookieHelper.set("authenticated", "true", timeout, request);
					Renders.render(request, new JsonObject().put("succces", true));
				})
				.onFailure(th -> {
					log.warn("[AuthController@tokenAsCookie] Error while creating session", th);
					Renders.renderError(request);
				});
			} else {
				log.warn("[AuthController@tokenAsCookie] Called without a jwt token");
				Renders.badRequest(request);
			}
		});
	}

	private void loginResult(final HttpServerRequest request, String error, String callBack) {
		final JsonObject context = new JsonObject();
		if (callBack != null && !callBack.trim().isEmpty()) {
			try {
				context.put("callBack", URLEncoder.encode(callBack, "UTF-8"));
			} catch (UnsupportedEncodingException e) {
				log.error(e.getMessage(), e);
			}
		}
		if (error != null && !error.trim().isEmpty()) {
			context.put("error", new JsonObject().put("message",
					I18n.getInstance().translate(error, getHost(request), I18n.acceptLanguage(request))));
		}
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				context.put("notLoggedIn", user == null);
				renderView(request, context, "login.html", null);
			}
		});
	}

	@Get("/context")
	public void context(final HttpServerRequest request) {
		final JsonObject context = new JsonObject();
		context.put("callBack", config.getJsonObject("authenticationServer").getString("loginCallback"));
		context.put("cgu", config.getBoolean("cgu", true));
		context.put("passwordRegex", passwordPolicy.regexFor(request));
		context.put("mandatory", config.getJsonObject("mandatory", new JsonObject()));
		// Lien « Créer un compte » de la page de connexion : seulement si une inscription est proposée.
		final String registerUrl = config.getString("register-url", "");
		if (!registerUrl.isEmpty()) context.put("registerUrl", registerUrl);
		// Version de la plateforme, au pied de la page de connexion.
		final JsonObject platform = org.entcore.auth.utils.PlatformVersion.get(config.getString("platform-name", "Open ENT"));
		if (platform != null) context.put("platform", platform);
		// Human-readable password format :
		final I18n i18n = I18n.getInstance();
		final JsonObject pwdResetFormatByLang = new JsonObject();
		final JsonObject pwdActivationFormatByLang = new JsonObject();
		i18n.getLanguages(Renders.getHost(request))
		.stream()
		.map(String.class::cast)
		.forEach( (String lang) -> {
			if( lang != null ) {
				try {
					pwdResetFormatByLang.put(lang, i18n.translate("password.rules.reset", Renders.getHost(request), lang));
				} catch (Exception e) {
					pwdResetFormatByLang.put(lang, "");
					log.error(String.format("error when translating password.rules.reset in %s : ", lang), e);
				}

				try {
					pwdActivationFormatByLang.put(lang, i18n.translate("password.rules.activation", Renders.getHost(request), lang));
				} catch (Exception e) {
					pwdActivationFormatByLang.put(lang, "");
					log.error(String.format("error when translating password.rules.activation in %s : ", lang), e);
				}
			}
		});
		context.put("passwordRegexI18n", pwdResetFormatByLang);
		context.put("passwordRegexI18nActivation", pwdActivationFormatByLang);

		// Facteurs ouverts sur la plateforme, pour les écrans qui proposent un choix.
		// ⚠ Cette liste double celle de DefaultMfaService.configuredTypes() : ajouter un
		// facteur à l'une sans l'autre le rend actif côté serveur mais invisible à l'écran.
		final JsonArray mfaConfig = new JsonArray();
		if( Mfa.withSms() ) mfaConfig.add(Mfa.TYPE_SMS);
		if( Mfa.withEmail() ) mfaConfig.add(Mfa.TYPE_EMAIL);
		if( Mfa.withTotp() ) mfaConfig.add(Mfa.TYPE_TOTP);
		if( Mfa.withDevice() ) mfaConfig.add(Mfa.TYPE_DEVICE);
		context.put("mfaConfig", mfaConfig);

		renderJson(request, context);
	}

	@Get("/user/requirements")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void userRequirements(final HttpServerRequest request) {
		UserUtils.getSession(eb, request, session -> {
			final JsonObject requirements = new JsonObject();
			if( session != null ) {
				UserValidation.getMandatoryUserValidation(eb, session, true)
				.onSuccess( validations -> {
					if( validations != null ) {
						requirements.mergeIn(validations);
					}
					final UserInfos userInfos = UserUtils.sessionToUserInfos(session);
					if( userInfos!=null && (userInfos.isADML() || userInfos.isADMC()) ) {
						requirements.put("mfaProtectedUrls", Mfa.getMfaProtectedUrls());
					}
				})
				.onComplete( ar -> {
					if( ar.failed() ) {
						notFound(request);
					} else {
						renderJson(request, requirements);
					}
				});
			} else {
				notFound(request, "user.not.found");
			}
		});
	}

	@Get("/admin-welcome-message")
	public void adminWelcomeMessage(final HttpServerRequest request) {
		renderView(request);
	}

	private void viewLogin(final HttpServerRequest request, String error, String callBack) {
		final JsonObject context = new JsonObject();
		if (callBack != null && !callBack.trim().isEmpty()) {
			try {
				context.put("callBack", URLEncoder.encode(callBack, "UTF-8"));
			} catch (UnsupportedEncodingException e) {
				log.error(e.getMessage(), e);
			}
		}
		if (error != null && !error.trim().isEmpty()) {
			context.put("error", new JsonObject().put("message",
					I18n.getInstance().translate(error, getHost(request), I18n.acceptLanguage(request))));
		}
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				context.put("notLoggedIn", user == null);
				renderView(request, context, "login.html", null);
			}
		});
	}

	@Get("/login")
	public void login(final HttpServerRequest request) {
		final String userAgent = request.getHeader("User-Agent");
		if (userAgent != null && userAgent.startsWith("X-APP=mobile")) {
			final JsonObject params = new JsonObject();
			params.put("type", "ENT");
			params.put("token", "");
			renderView(request, params, "mobile-message.html", null);
			return;
		}
		final String host = getHost(request);
		if (authorizedHostsLogin != null && isNotEmpty(host) && !authorizedHostsLogin.contains(host)) {
			redirectionService.redirect(request, pathPrefix + "/openid/login");
		} else {
			UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
				@Override
				public void handle(UserInfos user) {
					if (user == null || !config.getBoolean("auto-redirect", true)) {
						if (sessionsLimit > 0L && !ipAllowedByPassLimit.contains(getIp(request))) {
							UserUtils.getSessionsNumber(eb, ar -> {
								if (ar.succeeded()) {
									if (ar.result() > sessionsLimit) {
										renderView(request, new JsonObject(), "tooload.html", null);
									} else {
										viewLogin(request, null, "");
									}
								} else {
									renderView(request, new JsonObject(), "tooload.html", null);
								}
							});
						} else {
							viewLogin(request, null, "");
						}
					} else {
						String callBack = request.params().get("callBack");
						if (isEmpty(callBack)) {
							callBack = getScheme(request) + "://" + host;
						}
						redirectionService.redirect(request, callBack, "");
					}
				}
			});
		}
	}

	@Post("/login")
	public void loginSubmit(final HttpServerRequest request) {
		request.setExpectMultipart(true);
		request.endHandler(new io.vertx.core.Handler<Void>() {
			@Override
			public void handle(Void v) {
				String c = request.formAttributes().get("callBack");
				final StringBuilder callBackBuilder = new StringBuilder();
				if (c != null && !c.trim().isEmpty()) {
					try {
						if (request.formAttributes().get("details") != null && !request.formAttributes().get("details").isEmpty()) {
							c += "#" + request.formAttributes().get("details");
						}
						callBackBuilder.append(URLDecoder.decode(c, "UTF-8"));
					} catch (UnsupportedEncodingException ex) {
						log.error(ex.getMessage(), ex);
						callBackBuilder.append(config.getJsonObject("authenticationServer").getString("loginCallback"));
					}
				} else {
					checkAndAppendCookieCallback(callBackBuilder, request);
				}
				final String login = request.formAttributes().get("email");
				final String password = request.formAttributes().get("password");
				final String callBack = callBackBuilder.toString();
				logInWithPasswordThenRedirect(login, password, request, callBack)
				.onFailure(e -> {
					// try activation code
					logInWithActivationCode(login, password)
					.onSuccess(infos -> handleMatchActivationCode(login, password, infos, request))
					// try reset code
					.recover(throwable -> logInWithResetCode(login, password)
						.onSuccess(infos -> handleMatchResetCode(login, password, request))
					)
					.onFailure(throwable -> {
						final OAuthError oauthError = OAuthError.class.isInstance(e)
						? OAuthError.class.cast(e)
						: null;
						final String description = oauthError!=null ? oauthError.getDescription() : e.getMessage();
						final String message = (oauthError!=null && !StringUtils.isEmpty(description) && oauthError.getCode() == 401)
						? getIp(request) + " - Erreur de connexion (" +  description + ") pour l'utilisateur "
							+ login + " - Referer " + request.headers().get("Referer")
						: getIp(request) + " - Erreur de connexion pour l'utilisateur "
							+ login + " - Referer " + request.headers().get("Referer");

						trace.info(message);
						loginResult(request, description, callBack);
					});
				});
			}
		});
	}

	/**
	 * This method occurs when there is no "callBack" param in request {@link io.vertx.core.MultiMap}
	 * We check if we have a "callback" in a getSignedCookie {@link CookieHelper} to assign to our callBack {@link StringBuilder}
	 *
	 * @param callBack  String builder containing callback for redirect option... {@link StringBuilder}
	 * @param request 	Request where we attempt to fetch our "callback" {@link CookieHelper} {@link HttpServerRequest}
	 */
	private void checkAndAppendCookieCallback(StringBuilder callBack, HttpServerRequest request) {
		final String callbackCookie = CookieHelper.getInstance().getSigned("callback", request);
		if (isNotEmpty(callbackCookie)) {
			CookieHelper.getInstance().setSigned("callback", "", 0, request);
			callBack.append(callbackCookie);
			return;
		}
		callBack.append(config.getJsonObject("authenticationServer").getString("loginCallback"));
	}

	/**
	 * Try to log a user in, checking his password.
	 * On success, the `request` will be responded with an HTTP 302 Redirect Location:`callBack`
	 * @param login the user to log in
	 * @param password to be checked
	 * @param request to respond to
	 * @param callBack where to redirect on success
	 * @return a future, useful for composing/recovering.
	 */
	private Future<String> logInWithPasswordThenRedirect(
		final String login, final String password, final HttpServerRequest request, final String callBack
		) {
		Promise<String> promise = Promise.promise();
		DataHandler data = oauthDataFactory.create(new HttpServerRequestAdapter(request));
		data.getUserId(login, password, tryUserId -> {
			String userId;
			try {
				userId = tryUserId.get();
				if (!StringUtils.isEmpty(userId)) {
					// Log the user in and redirect him as needed
					handleGetUserId(login, userId, request, callBack);
					promise.complete(userId);
				} else {
					throw new AccessDenied(OAuthDataHandler.AUTH_ERROR_AUTHENTICATION_FAILED);
				}
			} catch (AccessDenied e) {
				promise.fail(e);
			}
		});
		return promise.future();
	}

	/**
	 * Try to log a user in, checking his activation code.
	 * @param login the user to log in. Can be a user alias.
	 * @param activationCode to be checked
	 * @return a future of user's details : login, displayName, email, mobile.
	 */
	private Future<JsonObject> logInWithActivationCode(final String login, final String activationCode) {
		Promise<JsonObject> promise = Promise.promise();
		// try activation with login
		userAuthAccount.matchActivationCode(login, activationCode, event1 -> {
			if( event1.isRight() ) {
				promise.complete(event1.right().getValue());
			} else {
				// try activation with loginAlias
				userAuthAccount.matchActivationCodeByLoginAlias(login, activationCode, event2 -> {
					if( event2.isRight() ) {
						promise.complete(event2.right().getValue());
					} else {
						promise.fail(event2.left().getValue());
					}
				});
			}
		});
		return promise.future();
	}

	/**
	 * Try to log a user in, checking his reset code.
	 * @param login the user to log in. Can be a user alias.
	 * @param resetCode to be checked
	 * @return a future of user's details : login, displayName, email, mobile.
	 */
	private Future<JsonObject> logInWithResetCode(final String login, final String resetCode) {
		Promise<JsonObject> promise = Promise.promise();
		// try reset with login
		userAuthAccount.matchResetCode(login, resetCode, event1 -> {
			if( event1.isRight() ) {
				promise.complete(event1.right().getValue());
			} else {
				// try reset with loginAlias
				userAuthAccount.matchResetCodeByLoginAlias(login, resetCode, event2 -> {
					if( event2.isRight() ) {
						promise.complete(event2.right().getValue());
					} else {
						promise.fail(event2.left().getValue());
					}
				});
			}
		});
		return promise.future();
	}
	
	private void handleGetUserId(String login, String userId, HttpServerRequest request, String callback) {
		trace.info(getIp(request) + " - Connexion de l'utilisateur " + login + " - Referer " + request.headers().get("Referer"));
		userAuthAccount.storeDomain(userId, Renders.getHost(request), Renders.getScheme(request),
				new io.vertx.core.Handler<Boolean>() {
					public void handle(Boolean ok) {
						if (!ok) {
							trace.error("[Auth](loginSubmit) Error while storing last known domain for user " + userId);
						}
					}
				});
		eventStore.createAndStoreEvent(AuthEvent.LOGIN.name(), login, request);
		createSession(userId, request, callback);
	}

	private void handleMatchActivationCode(String login, String password, final JsonObject infos, HttpServerRequest request) {
		trace.info(getIp(request) + " - Code d'activation entré pour l'utilisateur " + login + " - Referer " + request.headers().get("Referer"));
		final JsonObject json = new JsonObject();
		json.put("activationCode", password);
		json.put("login", login);
		if (config.getBoolean("cgu", true)) {
			json.put("cgu", true);
		}
		json.put("displayName", StringUtils.trimToBlank(infos.getString("displayName")));
		json.put("email", StringUtils.trimToBlank(infos.getString("email")));
		json.put("phone", StringUtils.trimToBlank(infos.getString("mobile")));
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				json.put("notLoggedIn", user == null);
				renderView(request, json, "activation.html", null);
			}
		});
	}

	private void handleMatchResetCode(String login, String password, HttpServerRequest request) {
		redirectionService.redirect(request, "/auth/reset/" + password + "?login=" + login);
	}

	/**
	 * Creates a session for requests that seem to be coming from the mobile app (i.e. OAuth2 authorization).
	 * The created request will have the access token as a  session id #WB-1578.
	 * @param userId User id of the logged user
	 * @param response OAuth uthentication response
	 * @param request User's authentication request
	 */
	private void createSessionForMobile(final String userId, final Response response, final HttpServerRequest request) {
		final String token = (String) Json.decodeValue(response.getBody(), Map.class).get("access_token");
		final JsonObject mobileInfos = ClientDevice.infosWithoutCookie(request);
		org.entcore.auth.security.IpBanSuspension.pageFor(userId, mobileInfos.getString("ip"), null).onComplete(suspended -> {
			if (suspended.succeeded() && suspended.result() != null) {
				// Le jeton émis reste inutilisable : toute session qu'il ouvrirait est refusée.
				renderJson(request, new JsonObject().put("error", "access_suspended")
						.put("error_description", suspended.result()), 403);
				return;
			}
			openMobileSession(userId, response, request, token);
		});
	}

	private void openMobileSession(final String userId, final Response response, final HttpServerRequest request, final String token) {
		// L'application mobile s'authentifie par jeton et ne conserve pas nos cookies :
		// on enregistre l'IP et le client, sans identifiant d'appareil persistant.
		UserUtils.createSessionWithId(eb, userId, token, "true".equals(request.formAttributes().get("secureLocation")),
				ClientDevice.infosWithoutCookie(request))
		.onComplete(asyncResult -> {
			renderJson(request, new JsonObject(response.getBody()), response.getCode());
		});
	}

	private void createSession(String userId, final HttpServerRequest request, final String callBack) {
		final JsonObject clientInfos = ClientDevice.infos(request);
		// Adresse bannie : page d'accès suspendu (motif, recours) plutôt qu'un échec trompeur.
		org.entcore.auth.security.IpBanSuspension.pageFor(userId, clientInfos.getString("ip"),
				request.formAttributes().get("email")).onComplete(suspended -> {
			if (suspended.succeeded() && suspended.result() != null) {
				request.response().setStatusCode(302).putHeader("Location", suspended.result()).end();
				return;
			}
			openSession(userId, request, callBack, clientInfos);
		});
	}

	private void openSession(String userId, final HttpServerRequest request, final String callBack, final JsonObject clientInfos) {
		UserUtils.createSession(eb, userId, "true".equals(request.formAttributes().get("secureLocation")), clientInfos,
				sessionId -> {
					if (sessionId != null && !sessionId.trim().isEmpty()) {
						if (newDeviceNotifier != null) {
							newDeviceNotifier.onSessionCreated(userId, request, clientInfos);
						}
						boolean rememberMe = "true".equals(request.formAttributes().get("rememberMe"));
						SessionCookies.open(request, sessionId, rememberMe, config);
						redirectionService.redirect(request,
								callBack.matches("https?://[0-9a-zA-Z\\.\\-_]+/auth/login/?(\\?.*)?")
										? callBack.replaceFirst("/auth/login", "")
										: callBack,
								"");
					} else {
						loginResult(request, "auth.error.authenticationFailed", callBack);
					}
				});
	}

	@Get("/logout")
	public void logout(final HttpServerRequest request) {
		// En assistance, se déconnecter reviendrait à fermer la session de l'usager en laissant
		// l'administrateur avec une session mise de côté qu'il ne pourrait plus reprendre : on
		// l'envoie à la sortie prévue, qui lui rend la sienne.
		if (Impersonation.isImpersonationSessionId(
				CookieHelper.getInstance().getSigned("oneSessionId", request))) {
			redirectionService.redirect(request, "/auth/impersonate/stop", "");
			return;
		}
		final String c = request.params().get("callback");
		if (slo) {
			UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
				@Override
				public void handle(UserInfos event) {
					if (event != null && Boolean.TRUE.equals(event.getFederated())
							&& !request.params().contains("SAMLRequest")) {
						if (config.getJsonObject("openid-federate", new JsonObject()).getJsonObject("domains",
								new JsonObject()).containsKey(getHost(request))) {
							redirectionService.redirect(request, "/auth/openid/slo?callback=" + c);
						} else {
							redirectionService.redirect(request, "/auth/saml/slo?callback=" + c);
						}
					} else {
						String c1 = c;
						if (c1 != null && c1.endsWith("service=")) { // OMT hack
							try {
								c1 += URLEncoder.encode(getScheme(request) + "://" + getHost(request), "UTF-8");
							} catch (UnsupportedEncodingException e) {
								log.error(e.getMessage(), e);
							}
						}
						logoutCallback(request, c1, config, eb);
					}
				}
			});
		} else {
			logoutCallback(request, c, config, eb);
		}
	}

	public static void logoutCallback(final HttpServerRequest request, String c, JsonObject config, EventBus eb) {
		final SafeRedirectionService redirectionService = SafeRedirectionService.getInstance();
		final String sessionId = CookieHelper.getInstance().getSigned("oneSessionId", request);
		final StringBuilder callback = new StringBuilder();
		if (c != null && !c.trim().isEmpty()) {
			if (c.contains("_current-domain_")) {
				c = c.replaceAll("_current\\-domain_", request.headers().get("Host"));
			}
			try {
				callback.append(URLDecoder.decode(c, "UTF-8"));
			} catch (UnsupportedEncodingException e) {
				log.error(e.getMessage(), e);
				callback.append(config.getJsonObject("authenticationServer").getString("logoutCallback", "/"));
			}
		} else {
			callback.append(config.getJsonObject("authenticationServer").getString("logoutCallback", "/"));
		}

		if (sessionId != null && !sessionId.trim().isEmpty()) {
			UserUtils.deleteSession(eb, sessionId, new io.vertx.core.Handler<Boolean>() {

				@Override
				public void handle(Boolean deleted) {
					if (Boolean.TRUE.equals(deleted)) {
						CookieHelper.set("oneSessionId", "", 0l, request);
						CookieHelper.set("authenticated", "", 0l, request);
					}
					redirectionService.redirect(request, callback.toString(), "");
				}
			});
		} else {
			redirectionService.redirect(request, callback.toString(), "");
		}
	}

	@Get("/oauth2/userinfo")
	@SecuredAction(value = "auth.user.info", type = ActionType.AUTHENTICATED)
	public void userInfo(final HttpServerRequest request) {
		UserUtils.getSession(eb, request, new io.vertx.core.Handler<JsonObject>() {

			@Override
			public void handle(JsonObject infos) {
				if (infos != null) {
					JsonObject info;
					UserInfoAdapter adapter = ResponseAdapterFactory.getUserInfoAdapter(request);
					if (request instanceof SecureHttpServerRequest) {
						SecureHttpServerRequest sr = (SecureHttpServerRequest) request;
						String clientId = sr.getAttribute("client_id");
						info = emailFallback.apply(adapter.getInfo(infos, clientId), clientId);
						if (isNotEmpty(clientId)) {
							createStatsEvent(infos, clientId, request);
						}
					} else {
						info = adapter.getInfo(infos, null);
					}
					renderJson(request, info);
				} else {
					unauthorized(request);
				}
			}
		});
	}

	@Post("/oauth2/userinfo")
	@SecuredAction(value = "auth.user.info", type = ActionType.AUTHENTICATED)
	public void userInfoPost(final HttpServerRequest request)
	{
		this.userInfo(request);
	}

	private void createStatsEvent(JsonObject infos, String clientId, HttpServerRequest request) {
		JsonObject custom = new JsonObject().put("override-module", clientId)
				.put("connector-type", "OAuth2");
		UserInfos user = new UserInfos();
		user.setUserId(infos.getString("userId"));
		final JsonArray structures = infos.getJsonArray("structures");
		if (structures != null) {
			user.setStructures(structures.getList());
		}
		user.setType(infos.getString("type"));

		final String oauth2 = AppOAuthResourceProvider.getTokenId((SecureHttpServerRequest) request).orElse(null);
		if (oauth2 != null) {
			final Request req = new HttpServerRequestAdapter(request);
			final DataHandler data = oauthDataFactory.create(req);
			data.getAccessToken(oauth2, access -> {
				if (access != null && access.getAuthId() != null) {
					data.getAuthInfoById(access.getAuthId(), authInfo -> {
						if (authInfo != null) {
							final JsonObject eventAttributes = new JsonObject();
							eventAttributes.put("ua", authInfo.getUserAgent());
							eventAttributes.put("deviceName", authInfo.getDeviceName());
							eventAttributes.put("deviceType", authInfo.getDeviceType());
							eventAttributes.put("osName", authInfo.getOsName());
							eventAttributes.put("osVersion", authInfo.getOsVersion());
							eventStore.createConnectorEvent(user, custom, eventAttributes);
						} else {
							eventStore.createConnectorEvent(user, custom, new JsonObject());
						}
					});
				} else {
					eventStore.createConnectorEvent(user, custom, new JsonObject());
				}
			});
		} else {
			eventStore.createConnectorEvent(user, custom, new JsonObject());
		}
	}

	/**
	 * Ferme toutes les sessions d'un compte, jetons OAuth (mobile) compris, à la demande d'un service
	 * de la plateforme qui agit sans session : le dashboard, quand un parent retire son accord.
	 * N'écrit rien sur le compte. Authentifiée par le seul secret partagé, la route est joignable
	 * depuis Internet : sans secret configuré, elle répond 404 comme si elle n'existait pas.
	 */
	@Delete("/internal/sessions/user/:userId")
	public void dropSessionsInternal(final HttpServerRequest request) {
		if (!org.entcore.auth.security.InternalSecret.configured(internalSessionSecret)) {
			notFound(request);
			return;
		}
		if (!org.entcore.auth.security.InternalSecret.matches(request.headers().get("X-Internal-Secret"), internalSessionSecret)) {
			trace.info(getIp(request) + " - Fermeture interne des sessions refusée : secret invalide");
			unauthorized(request);
			return;
		}
		final String userId = request.params().get("userId");
		if (userId == null || !userId.matches("[A-Za-z0-9-]{1,64}")) {
			badRequest(request);
			return;
		}
		UserUtils.deletePermanentSession(eb, userId, null, null, permanent ->
			UserUtils.deleteCacheSession(eb, userId, null, cached -> {
				// Le module session répond en erreur quand le compte n'a aucune session en mémoire :
				// seul l'effacement des sessions persistantes et des jetons OAuth fait foi.
				final boolean ok = Boolean.TRUE.equals(permanent);
				trace.info(getIp(request) + " - Fermeture interne des sessions de " + userId
						+ (ok ? "" : " : ÉCHEC") + " ("
						+ (cached != null ? cached.size() + " en mémoire" : "aucune en mémoire") + ")");
				if (ok) {
					request.response().setStatusCode(204).end();
				} else {
					renderError(request);
				}
			}));
	}

	@Get("/internal/userinfo")
	@SecuredAction(value = "auth.user.info", type = ActionType.AUTHENTICATED)
	public void internalUserInfo(final HttpServerRequest request) {
		if (!(request instanceof SecureHttpServerRequest) || !internalAddress.contains(org.entcore.common.http.ClientIp.of(request))) {
			forbidden(request);
			return;
		}
		UserUtils.getSession(eb, ((SecureHttpServerRequest) request),
				new io.vertx.core.Handler<JsonObject>() {

					@Override
					public void handle(JsonObject infos) {
						if (infos != null) {
							JsonObject info;
							UserInfoAdapter adapter = ResponseAdapterFactory.getUserInfoAdapter(request);
							SecureHttpServerRequest sr = (SecureHttpServerRequest) request;
							String clientId = sr.getAttribute("client_id");
							info = emailFallback.apply(adapter.getInfo(infos, clientId), clientId);
							renderJson(request, info);
						} else {
							unauthorized(request);
						}
					}
				});
	}

	@BusAddress("wse.oauth")
	public void oauthResourceServer(final Message<JsonObject> message) {
		if (message.body() == null) {
			message.reply(new JsonObject());
			return;
		}
		validToken(message);
	}

	@BusAddress("auth.store.lock.event")
	public void storeLockEvent(final Message<JsonObject> message) {
		if (message.body() != null) {
			userAuthAccount.storeLockEvent(message.body().getJsonArray("ids"), message.body().getBoolean("block"));
		}
		message.reply(new JsonObject());
	}

	public void loginUser(String userId, String login, HttpServerRequest requestToAnswer, String callback)
	{
		this.handleGetUserId(login, userId, requestToAnswer, callback);
	}

	private void validToken(final Message<JsonObject> message) {
		protectedResource.handleRequest(new JsonRequestAdapter(message.body()),
				new jp.eisbahn.oauth2.server.async.Handler<Try<OAuthError, ProtectedResource.Response>>() {

					@Override
					public void handle(Try<OAuthError, ProtectedResource.Response> resp) {
						ProtectedResource.Response response;
						try {
							response = resp.get();
							JsonObject r = new JsonObject().put("status", "ok").put("client_id", response.getClientId())
									.put("remote_user", response.getRemoteUser()).put("scope", response.getScope());
							message.reply(r);
						} catch (OAuthError e) {
							message.reply(new JsonObject().put("error", e.getType()));
						}
					}
				});
	}

	@Get("/activation")
	public void activeAccount(final HttpServerRequest request) {
		final JsonObject json = new JsonObject();
		if (request.params().contains("activationCode")) {
			json.put("activationCode", request.params().get("activationCode"));
		}
		if (request.params().contains("login")) {
			json.put("login", request.params().get("login"));
		}
		if (config.getBoolean("cgu", true)) {
			json.put("cgu", true);
		}
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				json.put("notLoggedIn", user == null);
				renderView(request, json);
			}
		});
	}

	@Post("/activation/match")
	public void activeAccountMatch(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, data -> {
			if (data == null) {
				badRequest(request);
				return;
			}
			final String login = data.getString("login");
			final String password = data.getString("password");
			// try activation with login or loginAlias
			logInWithActivationCode(login, password)
			.onComplete(ar -> {
				renderJson(request, new JsonObject().put("match", ar.succeeded()));
			});
		});
	}

	/**
	 * API endpoint to verify that a reset code matches with a login or an alias login
	 * @param request the request with the reset code (password) and the login (or alias login)
	 */
	@Post("/reset/match")
	public void resetPasswordMatch(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, data -> {
			if (data == null) {
				badRequest(request);
				log.warn("Request body with password and login is expected");
				return;
			}
			final String login = data.getString("login");
			final String password = data.getString("password");
			logInWithResetCode(login, password)
			.onComplete(ar -> {
				renderJson(request, new JsonObject().put("match", ar.succeeded()));
			});
		});
	}

	@Post("/activation")
	public void activeAccountSubmit(final HttpServerRequest request) {
		activeAccountSubmit(request, true);
	}

	@Post("/activation/no-login")
	public void activeAccountSubmitNoLogin(final HttpServerRequest request) {
		activeAccountSubmit(request, false);
	}

	private void activeAccountSubmit(final HttpServerRequest request, final boolean autoLogin) {
		request.setExpectMultipart(true);
		request.endHandler(new io.vertx.core.Handler<Void>() {

			@Override
			public void handle(Void v) {
				final String login = request.formAttributes().get("login");
				final String activationCode = request.formAttributes().get("activationCode");
				final String email = request.formAttributes().get("mail");
				final String phone = request.formAttributes().get("phone");
				final String theme = request.formAttributes().get("theme");
				String password = request.formAttributes().get("password");
				String confirmPassword = request.formAttributes().get("confirmPassword");
				if (config.getBoolean("cgu", true) && !"true".equals(request.formAttributes().get("acceptCGU"))) {
					trace.info(getIp(request) + " - Invalid cgu " + login + " - Referer " + request.headers().get("Referer"));
					JsonObject error = new JsonObject().put("error", new JsonObject().put("message", "invalid.cgu"))
							.put("cgu", true);
					if (activationCode != null) {
						error.put("activationCode", activationCode);
					}
					if (login != null) {
						error.put("login", login);
					}
					renderJson(request, error);
				} else {
					// Validate fields and collect all errors
					List<String> validationErrors = new ArrayList<>();
					String normalizedPhone = phone;
					
					// Validate login
					if (StringUtils.isEmpty(login)) {
						validationErrors.add("auth.activation.error.login.missing");
					}

					// Validate activation code
					if (StringUtils.isEmpty(activationCode)) {
						validationErrors.add("auth.activation.error.code.missing");
					}

					// Password validations
					if (StringUtils.isEmpty(password)) {
						validationErrors.add("auth.activation.error.password.missing");
					} else {
						if (!password.equals(confirmPassword)) {
							validationErrors.add("auth.activation.error.password.mismatch");
						}
						if (!passwordPolicy.patternFor(request).matcher(password).matches()) {
							validationErrors.add("auth.activation.error.password.format");
						}
					}

					// Email validations
					if (config.getJsonObject("mandatory", new JsonObject()).getBoolean("mail", false)
							&& StringUtils.isEmpty(email)) {
						validationErrors.add("auth.activation.error.email.mandatory");
					} else if (!StringUtils.isEmpty(email)) {
						if (!StringValidation.isEmail(email)) {
							validationErrors.add("auth.activation.error.email.format");
						} else if (invalidEmails.containsKey(email)) {
							validationErrors.add("auth.activation.error.email.blocked");
						}
					}

					// Phone validations
					if (config.getJsonObject("mandatory", new JsonObject()).getBoolean("phone", false)
							&& StringUtils.isEmpty(phone)) {
						validationErrors.add("auth.activation.error.phone.mandatory");
					} else if (!StringUtils.isEmpty(phone)) {
						String region = PhoneValidation.extractRegion(phone);
						PhoneValidation.PhoneValidationResult phoneValidation = PhoneValidation.validateMobileNumber(phone, region);
						if (!phoneValidation.isValid()) {
							validationErrors.add(phoneValidation.getErrorCode());
						} else {
							// Use normalized E.164 format
							normalizedPhone = phoneValidation.getNormalizedNumber();
						}
					}

					if (!validationErrors.isEmpty()) {
						trace.info(getIp(request) + " - Echec de l'activation du compte utilisateur " + login + " - Referer " + request.headers().get("Referer"));
						// Translate and concatenate all error messages
						String combinedMessage = validationErrors.stream()
							.map(errorKey -> I18n.getInstance().translate(errorKey, getHost(request), I18n.acceptLanguage(request)))
							.collect(Collectors.joining("<br />"));
						JsonObject error = new JsonObject().put("error",
								new JsonObject().put("message", combinedMessage));
						if (activationCode != null) {
							error.put("activationCode", activationCode);
						}
						if (login != null) {
							error.put("login", login);
						}
						if (config.getBoolean("cgu", true)) {
							error.put("cgu", true);
						}
						renderJson(request, error);
					} else {
						final String phoneToStore = normalizedPhone;
						userAuthAccount.activateAccount(login, activationCode, password, email, phoneToStore, theme, request,
							new io.vertx.core.Handler<Either<String, String>>() {

								@Override
								public void handle(Either<String, String> activated) {
									if (activated.isRight() && activated.right().getValue() != null) {
										handleActivation(login, request, activated, autoLogin);
									} else {
										// if failed because duplicated user
										if (activated.isLeft()
												&& "activation.error.duplicated".equals(activated.left().getValue())) {
											trace.info(getIp(request) + " - Echec de l'activation : utilisateur " + login + " en doublon" + " - Referer " + request.headers().get("Referer"));
											JsonObject error = new JsonObject().put("error",
													new JsonObject().put("message",
															I18n.getInstance().translate(activated.left().getValue(),
																	getHost(request), I18n.acceptLanguage(request))));
											error.put("activationCode", activationCode);
											renderJson(request, error);
										} else {
											// else try activation with loginAlias
											userAuthAccount.activateAccountByLoginAlias(login, activationCode, password,
													email, phoneToStore, theme, request,
													new io.vertx.core.Handler<Either<String, String>>() {
														@Override
														public void handle(Either<String, String> activated) {
															if (activated.isRight()
																	&& activated.right().getValue() != null) {
																handleActivation(login, request, activated, autoLogin);
															} else {
																trace.info(getIp(request) + " - Echec de l'activation : compte utilisateur "
																		+ login + " introuvable ou déjà activé" + " - Referer " + request.headers().get("Referer"));
																JsonObject error = new JsonObject().put("error",
																		new JsonObject().put("message",
																				I18n.getInstance().translate(
																						activated.left().getValue(),
																						getHost(request),
																						I18n.acceptLanguage(request))));
																error.put("activationCode", activationCode);
																renderJson(request, error);
															}
														}
													});
										}
									}
								}
							});
					}
				}
			}
		});
	}

	private void handleActivation(String login, HttpServerRequest request, Either<String, String> activated,
								  boolean autoLogin) {
		final String userId = activated.right().getValue();
		trace.info(getIp(request) + " - Activation du compte utilisateur " + login + " - Referer " + request.headers().get("Referer"));
		eventStore.createAndStoreEvent(AuthEvent.ACTIVATION.name(), login, request);
		if (config.getBoolean("activationAutoLogin", false) && autoLogin) {
			trace.info(getIp(request) + " - Connexion de l'utilisateur " + login + " - Referer " + request.headers().get("Referer"));
			userAuthAccount.storeDomain(userId, Renders.getHost(request), Renders.getScheme(request),
					new io.vertx.core.Handler<Boolean>() {
						public void handle(Boolean ok) {
							if (!ok) {
								trace.error(
										"[Auth](loginSubmit) Error while storing last known domain for user " + userId);
							}
						}
					});
			eventStore.createAndStoreEvent(AuthEvent.LOGIN.name(), login, request);
			createSession(userId, request, getScheme(request) + "://" + getHost(request));
		} else {
			redirectionService.redirect(request, "/auth/login");
		}
	}

	@Get("/forgot")
	public void forgotPassword(final HttpServerRequest request) {
		final JsonObject context = new JsonObject();
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				context.put("notLoggedIn", user == null);
				renderView(request, context);
			}
		});
	}

	@Get("/upgrade")
	public void upgrade(final HttpServerRequest request) {
		final JsonObject context = new JsonObject();
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				context.put("notLoggedIn", user == null);
				renderView(request, context);
			}
		});
	}

	/**
	 * Send a mail or a sms to reset forgot id
	 * @param request the request with the mail
	 * @response 200 if the reset code has been sent or even if the mail does not exist to avoid telling if the mail exists in database or not
	 * @response 400 if the mail is empty or if the service is invalid
	 */
	@Post("/forgot-id")
	public void forgetId(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, new io.vertx.core.Handler<JsonObject>() {
			public void handle(JsonObject data) {
				final String mail = data.getString("mail");
				final String service = data.getString("service");
				final String firstName = data.getString("firstName");
				final String structure = data.getString("structureId");
				if (mail == null || mail.trim().isEmpty()) {
					badRequest(request);
					return;
				}
				userAuthAccount.findByMailAndFirstNameAndStructure(mail, firstName, structure,
						new io.vertx.core.Handler<Either<String, JsonArray>>() {
							@Override
							public void handle(Either<String, JsonArray> event) {
								// No user with that email, or more than one found.
								if (event.isLeft()) {
									renderJson(request, new JsonObject());
									return;
								}
								JsonArray results = event.right().getValue();
								if (results.size() == 0) {
									// Return status 200 to avoid telling if email exists in database or not
									renderJson(request, new JsonObject());
									return;
								}
								JsonArray structures = new JsonArray();
								if (results.size() > 1) {
									for (Object ob : results) {
										JsonObject j = (JsonObject) ob;
										j.remove("login");
										j.remove("mobile");
										if (!structures.toString().contains(j.getString("structureId")))
											structures.add(j);
									}
									if (firstName != null && structures.size() == 1)
										renderJson(request, new JsonObject());
									else
										renderJson(request, new JsonObject().put("structures", structures));
									return;
								}

								JsonObject match = results.getJsonObject(0);

								if(match.getString("activationCode") != null)
								{
									renderJson(request, new JsonObject());
									return;
								}

								final String loginAlias = match.getString("loginAlias");
								final String id = isNotEmpty(loginAlias) ? loginAlias : match.getString("login", "");
								final String mobile = match.getString("mobile", "");

								// Force mail
								if ("mail".equals(service)) {
									userAuthAccount.sendForgottenIdMail(request, id, mail,
											new io.vertx.core.Handler<Either<String, JsonObject>>() {
												public void handle(Either<String, JsonObject> event) {
													if (event.isLeft()) {
														renderJson(request, new JsonObject());
														return;
													}
													if (smsProvider != null && !smsProvider.isEmpty()) {
														final String obfuscatedMobile = fr.wseduc.webutils.StringValidation
																.obfuscateMobile(mobile);
														renderJson(request,
																new JsonObject().put("mobile", obfuscatedMobile));
													} else {
														renderJson(request, new JsonObject());
													}
												}
											});
								} else if ("mobile".equals(service) && !mobile.isEmpty() && smsProvider != null
										&& !smsProvider.isEmpty()) {
									eventStore.createAndStoreEvent(AuthEvent.SMS.name(), id, request);
									userAuthAccount.sendForgottenIdSms(request, id, mobile,
											DefaultResponseHandler.defaultResponseHandler(request));
								} else {
									badRequest(request);
								}
							}
						});
			}
		});
	}

	/**
	 * API endpoint to verify if sms provider is configured
	 */
	@Get("/password-channels")
	public void getForgotPasswordService(final HttpServerRequest request) {
		renderJson(request, new JsonObject().put("mobile", smsProvider != null && !smsProvider.isEmpty()));
	}

	/**
	 * Send a mail or a sms with a reset code to the user
	 * @param request the request with the login and the service (mail or mobile)
	 * @response 200 if the reset code has been sent or even if the login does not exist to avoid telling if the login exists in database or not
	 * @response 400 if the login is empty or if the service is invalid
	 */
	@Post("/forgot-password")
	public void forgotPasswordSubmit(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, new io.vertx.core.Handler<JsonObject>() {
			public void handle(JsonObject data) {
				final String login = data.getString("login");
				final String service = data.getString("service");
				final String resetCode = StringValidation.generateRandomCode(8);
				if (login == null || login.trim().isEmpty() || service == null || service.trim().isEmpty()) {
					badRequest(request, "invalid.login");
					return;
				}

				userAuthAccount.findByLogin(login, resetCode, checkFederatedLogin,
						new io.vertx.core.Handler<Either<String, JsonObject>>() {
							public void handle(Either<String, JsonObject> result) {
								if (result.isLeft()) {
									renderJson(request, new JsonObject());
									return;
								}
								if (result.right().getValue().size() == 0) {
									renderJson(request, new JsonObject());
									return;
								}
								if(result.right().getValue().getString("activationCode") != null)
								{
									renderJson(request, new JsonObject());
									return;
								}

								final String mail = result.right().getValue().getString("email", "");
								final String mobile = result.right().getValue().getString("mobile", "");
								final String displayName = result.right().getValue().getString("displayName", "");

								if ("mail".equals(service)) {
									userAuthAccount.sendResetPasswordMail(request, mail, resetCode, displayName, login,
											DefaultResponseHandler.defaultResponseHandler(request));
								} else if ("mobile".equals(service) && smsProvider != null && !smsProvider.isEmpty()) {
									eventStore.createAndStoreEvent(AuthEvent.SMS.name(), login, request);
									userAuthAccount.sendResetPasswordSms(request, mobile, resetCode, displayName, login,
											DefaultResponseHandler.defaultResponseHandler(request));
								} else {
									badRequest(request, "invalid.service");
								}
							}
						});

			}
		});
	}

	/**
	 * Feature 1er degré : a (primary) student requests a new password from the login page.
	 * The student's teacher(s) are notified (timeline + email) and a pending request is recorded
	 * so the teacher can reset the password from the class settings.
	 * Public endpoint (no session). Gated by the "primary-assisted-password-reset" config flag.
	 * @response 200 always, even if the login is unknown / not a primary student, to avoid leaking account existence.
	 */
	@Post("/forgot/teacher-request")
	public void teacherForgotPasswordRequest(final HttpServerRequest request) {
		if (!config.getBoolean("primary-assisted-password-reset", false)) {
			renderJson(request, new JsonObject());
			return;
		}
		RequestUtils.bodyToJson(request, data -> {
			final String login = data.getString("login");
			if (login == null || login.trim().isEmpty() || login.contains(" ")) {
				badRequest(request, "invalid.login");
				return;
			}
			userAuthAccount.requestTeacherPasswordReset(login.trim(), result -> {
				// Always answer 200 generically (anti-enumeration). Only notify on the success branch.
				if (result.isRight() && result.right().getValue() != null
						&& result.right().getValue().size() > 0
						&& result.right().getValue().getString("studentId") != null) {
					notifyTeachersOfPasswordRequest(request, result.right().getValue());
				}
				renderJson(request, new JsonObject());
			});
		});
	}

	private void notifyTeachersOfPasswordRequest(final HttpServerRequest request, final JsonObject data) {
		// Debounce : do not re-notify if a request was already made within the configured window.
		final Long previousDate = data.getLong("previousDate");
		final long debounceMs = config.getLong("password-reset-request-debounce-ms", 3600000L);
		if (previousDate != null && (System.currentTimeMillis() - previousDate) < debounceMs) {
			return;
		}

		final String studentName = data.getString("studentName", "");
		final String studentId = data.getString("studentId");
		final JsonArray teachers = data.getJsonArray("teachers", new JsonArray());

		final List<String> teacherIds = new ArrayList<>();
		for (int i = 0; i < teachers.size(); i++) {
			final JsonObject teacher = teachers.getJsonObject(i);
			if (teacher == null) {
				continue;
			}
			final String teacherId = teacher.getString("id");
			if (teacherId != null && !teacherIds.contains(teacherId)) {
				teacherIds.add(teacherId);
			}
			final String teacherEmail = teacher.getString("email");
			if (teacherEmail != null && !teacherEmail.trim().isEmpty()) {
				userAuthAccount.sendPasswordResetRequestMail(request, teacherEmail, studentName,
						DefaultResponseHandler.defaultResponseHandler(request));
			}
		}

		if (notification != null && !teacherIds.isEmpty()) {
			final JsonObject params = new JsonObject()
					.put("studentName", studentName)
					.put("studentId", studentId)
					.put("disableMailNotification", true)
					.put("pushNotif", new JsonObject().put("title", "push.notif.password-reset-request")
							.put("body", studentName));
			notification.notifyTimeline(request, "password-reset-request.password-reset-request",
					null, teacherIds, studentId + System.currentTimeMillis(), params);
		}
	}

	/**
	 * Feature 1er degré : a teacher resets a student's password to a generated temporary value,
	 * displayed on screen (read to the child in person). Forces a password change at next login
	 * and clears any pending request flag.
	 * Secured like {@code sendResetPassword} : the caller must be a class teacher of the student
	 * identified by the {@code login} form attribute (see {@link org.entcore.auth.security.AuthResourcesProvider}).
	 * @response 200 {password, login, displayName} with the PLAINTEXT temporary password.
	 */
	@Post("/reset/student-temp-password")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@Trace(value = "RESET_STUDENT_PASSWORD", audit = true, body = false, retentionDays = 1825)
	public void resetStudentTempPassword(final HttpServerRequest request) {
		if (!config.getBoolean("primary-assisted-password-reset", false)) {
			notFound(request);
			return;
		}
		final String login = request.formAttributes().get("login");
		if (login == null || login.trim().isEmpty()) {
			badRequest(request, "login required");
			return;
		}
		final int length = config.getInteger("primary-temp-password-length", 6);
		userAuthAccount.resetPasswordToTempValue(login, length, request, either -> {
			if (either.isRight()) {
				renderJson(request, either.right().getValue());
			} else {
				renderError(request);
			}
		});
	}

	@Post("/sendResetPassword")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@Trace(value = "SEND_RESET_PASSWORD", audit = true, body = false, retentionDays = 1825)
	public void sendResetPassword(final HttpServerRequest request) {
		String login = request.formAttributes().get("login");
		String email = request.formAttributes().get("email");
		String mobile = request.formAttributes().get("mobile");
		SendPasswordDestination dest = null;

		if (login == null || login.trim().isEmpty()) {
			badRequest(request, "login required");
			return;
		}
		if (StringValidation.isEmail(email)) {
			dest = new SendPasswordDestination();
			dest.setType("email");
			dest.setValue(email);
		} else if (StringValidation.isPhone(mobile)) {
			dest = new SendPasswordDestination();
			dest.setType("mobile");
			dest.setValue(mobile);
		} else {
			badRequest(request, "valid email or valid mobile required");
			return;
		}

		userAuthAccount.sendResetCode(request, login, dest, checkFederatedLogin, new io.vertx.core.Handler<Boolean>() {
			@Override
			public void handle(Boolean sent) {
				if (Boolean.TRUE.equals(sent)) {
					renderJson(request, new JsonObject());
				} else {
					badRequest(request);
				}
			}
		});
	}

	@Post("/generatePasswordRenewalCode")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@Trace(value = "GENERATE_RENEWAL_CODE", audit = true, body = false, retentionDays = 1825)
	public void generatePasswordRenewalCode(final HttpServerRequest request) {
		String login = request.formAttributes().get("login");

		if (login == null || login.trim().isEmpty()) {
			badRequest(request, "login required");
			return;
		}

		userAuthAccount.generateResetCode(login, checkFederatedLogin, (Either<String, JsonObject> either) -> {
			if (either.isRight()) {
				renderJson(request, new JsonObject().put("renewalCode", either.right().getValue().getString("code")));
			} else if ("federated.user.reset.code.error".equals(either.left().getValue())) {
				conflict(request, either.left().getValue());
			} else {
				renderError(request);
			}
		});
	}

	@Post("/massGeneratePasswordRenewalCode")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	public void massGeneratePasswordRenewalCode(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, json -> {
			JsonArray userIds = json.getJsonArray("users");
			userAuthAccount.massGenerateResetCode(userIds, checkFederatedLogin, either -> {
				if (either.isRight()) {
					renderJson(request, either.right().getValue());
				} else {
					renderError(request);
				}
			});
		});
	}

	/**
	 * Un compte de démonstration verrouillé ne se bloque pas : le bloquer le rendrait
	 * inutilisable pour tous. Le déblocage, lui, reste toujours possible.
	 */
	private void unlessLockedAccount(final HttpServerRequest request, final JsonArray userIds, final boolean block,
			final Runnable action) {
		if (!block || userIds == null) {
			action.run();
			return;
		}
		userAuthAccount.anyCredentialsLocked(userIds, locked -> {
			if (Boolean.TRUE.equals(locked)) {
				badRequest(request, "user.account.locked");
			} else {
				action.run();
			}
		});
	}

	@Put("/block/:userId")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@Trace(value = "BLOCK_USER", audit = true, body = false, retentionDays = 1825)
	public void blockUser(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, new io.vertx.core.Handler<JsonObject>() {
			@Override
			public void handle(JsonObject json) {
				final String userId = request.params().get("userId");
				boolean block = json.getBoolean("block", true);
				unlessLockedAccount(request, new JsonArray().add(userId), block, () -> userAuthAccount.blockUser(userId, block, new io.vertx.core.Handler<Boolean>() {
					@Override
					public void handle(Boolean r) {
						if (Boolean.TRUE.equals(r)) {
							request.response().end();
							UserUtils.deletePermanentSession(eb, userId, null, null, new io.vertx.core.Handler<Boolean>() {
								@Override
								public void handle(Boolean event) {
									if (!event) {
										log.error("Error delete permanent session with userId : " + userId);
									}
								}
							});
							UserUtils.deleteCacheSession(eb, userId, null, new io.vertx.core.Handler<JsonArray>() {
								@Override
								public void handle(JsonArray event) {
									if (event == null) {
										log.error("Error delete cache session with userId : " + userId);
									}
								}
							});
						} else {
							badRequest(request);
						}
					}
				}));
			}
		});
	}

	/**
	 * Verrouille ou déverrouille les identifiants d'un compte (comptes de démonstration partagés).
	 * Corps : {@code {"lock": true|false}}. Réservé au super-administrateur.
	 */
	@Put("/lock-credentials/:userId")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@ResourceFilter(SuperAdminFilter.class)
	public void lockCredentials(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, json -> {
			final String userId = request.params().get("userId");
			final boolean lock = json.getBoolean("lock", true);
			userAuthAccount.lockCredentials(userId, lock, ok -> {
				if (Boolean.TRUE.equals(ok)) {
					trace.info(getIp(request) + " - Identifiants " + (lock ? "verrouillés" : "déverrouillés") + " pour l'utilisateur " + userId);
					renderJson(request, new JsonObject().put("lockedCredentials", lock));
				} else {
					notFound(request);
				}
			});
		});
	}

	@Put("/users/block")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@Trace(value = "BLOCK_USERS", audit = true, body = false, retentionDays = 1825)
	public void blockUsers(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, new io.vertx.core.Handler<JsonObject>() {
			@Override
			public void handle(JsonObject json) {
				JsonArray userIds = json.getJsonArray("users");
				boolean block = json.getBoolean("block", true);
				unlessLockedAccount(request, userIds, block, () -> userAuthAccount.blockUsers(userIds, block, new io.vertx.core.Handler<Boolean>() {
					@Override
					public void handle(Boolean r) {
						if (Boolean.TRUE.equals(r)) {
							request.response().end();
							for (int i = 0; i < userIds.size(); i++) {
								String userId = userIds.getString(i);
								UserUtils.deletePermanentSession(eb, userId, null, null, new io.vertx.core.Handler<Boolean>() {
									@Override
									public void handle(Boolean event) {
										if (!event) {
											log.error("Error delete permanent session with userId : " + userId);
										}
									}
								});
								UserUtils.deleteCacheSession(eb, userId, null, new io.vertx.core.Handler<JsonArray>() {
									@Override
									public void handle(JsonArray event) {
										if (event == null) {
											log.error("Error delete cache session with userId : " + userId);
										}
									}
								});
							}
						} else {
							badRequest(request);
						}
					}
				}));
			}
		});
	}

	/**
	 * Tableau de bord des blocages temporaires : liste les comptes verrouillés après
	 * trop de tentatives échouées (mécanisme « logban » stocké dans Redis avec TTL).
	 * Réservé au super administrateur : la liste couvre toute la plateforme, sans
	 * filtre par établissement.
	 */
	@Get("/admin/login-bans")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void listLoginBans(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, user -> {
			if (user == null || !user.isADMC()) {
				unauthorized(request);
				return;
			}
			final JsonObject policy = new JsonObject()
					.put("maxRetry", pwMaxRetry)
					.put("banDelayMs", pwBanDelay);
			if (loginBanRedisClient == null) {
				renderJson(request, new JsonObject()
						.put("policy", policy)
						.put("accounts", new JsonArray())
						.put("redisAvailable", false));
				return;
			}
			loginBanRedisClient.getClient().keys(LOGIN_BAN_KEY + "*").onComplete(keysAr -> {
				if (keysAr.failed()) {
					log.error("Error scanning login ban keys", keysAr.cause());
					renderError(request);
					return;
				}
				final List<String> logins = new ArrayList<>();
				final io.vertx.redis.client.Response keysResp = keysAr.result();
				if (keysResp != null) {
					for (io.vertx.redis.client.Response r : keysResp) {
						final String k = r != null ? r.toString() : null;
						if (k != null && k.startsWith(LOGIN_BAN_KEY)) {
							logins.add(k.substring(LOGIN_BAN_KEY.length()));
						}
					}
				}
				if (logins.isEmpty()) {
					renderJson(request, new JsonObject()
							.put("policy", policy)
							.put("accounts", new JsonArray())
							.put("redisAvailable", true));
					return;
				}
				buildLoginBanAccounts(logins, policy, request);
			});
		});
	}

	private void buildLoginBanAccounts(final List<String> logins, final JsonObject policy, final HttpServerRequest request) {
		final long now = System.currentTimeMillis();
		final List<Future> futures = new ArrayList<>();
		for (final String login : logins) {
			final Promise<JsonObject> p = Promise.promise();
			futures.add(p.future());
			final Future<io.vertx.redis.client.Response> tsF =
					loginBanRedisClient.getClient().lrange(LOGIN_BAN_KEY + login, "0", "-1");
			final Future<io.vertx.redis.client.Response> ipF =
					loginBanRedisClient.getClient().lrange(LOGIN_BAN_IP_KEY + login, "0", "-1");
			CompositeFuture.all(tsF, ipF).onComplete(ar -> {
				try {
					p.complete(toBanAccount(login, tsF.result(), ipF.result(), now));
				} catch (Exception e) {
					log.error("Error building ban account for " + login, e);
					p.complete(null);
				}
			});
		}
		CompositeFuture.all(futures).onComplete(allAr -> {
			if (allAr.failed()) {
				log.error("Error reading login ban lists", allAr.cause());
				renderError(request);
				return;
			}
			final JsonArray accounts = new JsonArray();
			final List<String> resolvedLogins = new ArrayList<>();
			for (int i = 0; i < futures.size(); i++) {
				final JsonObject acc = allAr.result().resultAt(i);
				if (acc != null) {
					accounts.add(acc);
					resolvedLogins.add(acc.getString("login"));
				}
			}
			enrichLoginBanWithNeo4j(accounts, resolvedLogins, policy, request);
		});
	}

	private JsonObject toBanAccount(final String login, final io.vertx.redis.client.Response tsResp,
			final io.vertx.redis.client.Response ipResp, final long now) {
		final List<Long> ts = new ArrayList<>();
		if (tsResp != null) {
			for (io.vertx.redis.client.Response r : tsResp) {
				if (r == null) continue;
				try {
					ts.add(Long.parseLong(r.toString().trim()));
				} catch (NumberFormatException ignored) {
				}
			}
		}
		if (ts.isEmpty()) {
			return null;
		}
		// La liste est ordonnée du plus récent au plus ancien (lpush).
		long first = ts.get(0), last = ts.get(0);
		for (final Long t : ts) {
			if (t < first) first = t;
			if (t > last) last = t;
		}
		final int attempts = ts.size();
		boolean banned = false;
		long unblockAt = 0L;
		if (attempts >= pwMaxRetry) {
			// même logique que getUserId : on regarde la (pwMaxRetry)-ième tentative la plus récente
			final long refTs = ts.get(pwMaxRetry - 1);
			unblockAt = refTs + pwBanDelay;
			banned = now < unblockAt;
		}
		final JsonArray ips = new JsonArray();
		String lastIp = null;
		if (ipResp != null) {
			for (io.vertx.redis.client.Response r : ipResp) {
				if (r == null) continue;
				final String v = r.toString();
				if (v == null) continue;
				final int sep = v.indexOf('|');
				final String ip = (sep >= 0 ? v.substring(sep + 1) : v).trim();
				if (ip.isEmpty()) continue;
				if (lastIp == null) lastIp = ip;
				if (!ips.contains(ip)) ips.add(ip);
			}
		}
		return new JsonObject()
				.put("login", login)
				.put("attempts", attempts)
				.put("firstAttempt", first)
				.put("lastAttempt", last)
				.put("banned", banned)
				.put("unblockAt", unblockAt)
				.put("remainingMs", banned ? Math.max(0L, unblockAt - now) : 0L)
				.put("banDurationMs", pwBanDelay)
				.put("ips", ips)
				.put("lastIp", lastIp);
	}

	private void enrichLoginBanWithNeo4j(final JsonArray accounts, final List<String> logins,
			final JsonObject policy, final HttpServerRequest request) {
		if (accounts.isEmpty()) {
			renderJson(request, new JsonObject()
					.put("policy", policy)
					.put("accounts", accounts)
					.put("redisAvailable", true));
			return;
		}
		final String query =
				"MATCH (u:User) WHERE u.login IN $logins " +
				"RETURN u.login as login, u.displayName as displayName, u.id as id, " +
				"head(u.profiles) as profile, coalesce(u.blocked, false) as blocked";
		final JsonObject params = new JsonObject().put("logins", new JsonArray(logins));
		Neo4j.getInstance().execute(query, params, (Message<JsonObject> res) -> {
			final Map<String, JsonObject> byLogin = new HashMap<>();
			if ("ok".equals(res.body().getString("status"))) {
				final JsonArray rows = res.body().getJsonArray("result", new JsonArray());
				for (int i = 0; i < rows.size(); i++) {
					final JsonObject row = rows.getJsonObject(i);
					if (row != null && row.getString("login") != null) {
						byLogin.put(row.getString("login"), row);
					}
				}
			}
			for (int i = 0; i < accounts.size(); i++) {
				final JsonObject acc = accounts.getJsonObject(i);
				final JsonObject u = byLogin.get(acc.getString("login"));
				if (u != null) {
					acc.put("exists", true)
							.put("displayName", u.getString("displayName"))
							.put("userId", u.getString("id"))
							.put("profile", u.getString("profile"))
							.put("blocked", u.getBoolean("blocked", false));
				} else {
					acc.put("exists", false);
				}
			}
			renderJson(request, new JsonObject()
					.put("policy", policy)
					.put("accounts", accounts)
					.put("redisAvailable", true));
		});
	}

	/**
	 * Lève un blocage temporaire en supprimant les compteurs Redis associés au login.
	 * Réservé au super administrateur, comme la liste.
	 */
	@Delete("/admin/login-bans/:login")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deleteLoginBan(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, user -> {
			if (user == null || !user.isADMC()) {
				unauthorized(request);
				return;
			}
			final String login = request.params().get("login");
			if (login == null || login.trim().isEmpty()) {
				badRequest(request);
				return;
			}
			if (loginBanRedisClient == null) {
				renderError(request);
				return;
			}
			final List<String> keys = new ArrayList<>();
			keys.add(LOGIN_BAN_KEY + login);
			keys.add(LOGIN_BAN_IP_KEY + login);
			loginBanRedisClient.getClient().del(keys).onComplete(ar -> {
				if (ar.succeeded()) {
					trace.info(getIp(request) + " - Déblocage manuel du login " + login + " par " + user.getUserId());
					renderJson(request, new JsonObject().put("status", "ok").put("login", login));
				} else {
					log.error("Error deleting login ban for " + login, ar.cause());
					renderError(request);
				}
			});
		});
	}

	/**
	 * Sessions actuellement ouvertes sur la plateforme (supervision, cf. dashboard /admin/audit).
	 * La source est la grille de sessions du module session, pas le journal d'audit : on voit donc
	 * qui est connecté maintenant, et non qui s'est connecté récemment.
	 * Un ADML ne voit que les sessions rattachées à son périmètre ; un super-admin voit tout.
	 */
	@Get("/admin/sessions")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void listSessions(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, user -> {
			if (user == null || (!user.isADMC() && !user.isADML())) {
				unauthorized(request);
				return;
			}
			UserUtils.listSessions(eb, ar -> {
				if (ar.failed()) {
					log.error("Error listing sessions", ar.cause());
					renderError(request);
					return;
				}
				final JsonObject body = ar.result();
				final Set<String> scope = adminLocalScope(user);
				final JsonArray sessions = new JsonArray();
				for (Object o : body.getJsonArray("sessions", new JsonArray())) {
					if (!(o instanceof JsonObject)) continue;
					final JsonObject session = (JsonObject) o;
					if (scope != null && !inScope(session, scope)) continue;
					sessions.add(session);
				}
				renderJson(request, new JsonObject()
						.put("sessions", sessions)
						.put("count", sessions.size())
						.put("scoped", scope != null)
						.put("sessionTimeout", body.getLong("sessionTimeout"))
						.put("inactivityEnabled", body.getBoolean("inactivityEnabled", false)));
			});
		});
	}

	/**
	 * Ferme une session ouverte (déconnexion forcée d'un appareil).
	 * Réservé aux administrateurs, dans la limite de leur périmètre.
	 */
	@Delete("/admin/sessions/:sessionId")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deleteSessionAsAdmin(final HttpServerRequest request) {
		final String sessionId = request.params().get("sessionId");
		if (StringUtils.isEmpty(sessionId)) {
			badRequest(request);
			return;
		}
		withSessionInScope(request, sessionId, (user, session) -> {
			UserUtils.deleteSessionPermanently(eb, sessionId, done -> {
				if (Boolean.TRUE.equals(done)) {
					trace.info(getIp(request) + " - Fermeture de la session " + sessionId
							+ " (utilisateur " + session.getString("userId") + ") par " + user.getUserId());
					renderJson(request, new JsonObject().put("status", "ok").put("sessionId", sessionId));
				} else {
					renderError(request);
				}
			});
		});
	}

	/**
	 * Ferme toutes les sessions d'un utilisateur (déconnexion de tous ses appareils).
	 * Réservé aux administrateurs, dans la limite de leur périmètre.
	 */
	@Delete("/admin/sessions/user/:userId")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deleteUserSessionsAsAdmin(final HttpServerRequest request) {
		final String userId = request.params().get("userId");
		if (StringUtils.isEmpty(userId)) {
			badRequest(request);
			return;
		}
		UserUtils.getUserInfos(eb, request, user -> {
			if (user == null || (!user.isADMC() && !user.isADML())) {
				unauthorized(request);
				return;
			}
			UserUtils.listSessions(eb, ar -> {
				if (ar.failed()) {
					log.error("Error listing sessions", ar.cause());
					renderError(request);
					return;
				}
				final Set<String> scope = adminLocalScope(user);
				boolean found = false;
				for (Object o : ar.result().getJsonArray("sessions", new JsonArray())) {
					if (!(o instanceof JsonObject)) continue;
					final JsonObject session = (JsonObject) o;
					if (!userId.equals(session.getString("userId"))) continue;
					if (scope != null && !inScope(session, scope)) continue;
					found = true;
					break;
				}
				if (!found) {
					// Aucune session visible dans le périmètre de l'administrateur : on ne
					// distingue pas « pas de session » de « hors périmètre », pour ne pas
					// transformer cette route en oracle sur les connexions des autres.
					notFound(request);
					return;
				}
				UserUtils.deleteSessionsByUserId(eb, userId, dropped -> {
					if (dropped.failed()) {
						log.error("Error dropping sessions of user " + userId, dropped.cause());
						renderError(request);
						return;
					}
					trace.info(getIp(request) + " - Fermeture de toutes les sessions de " + userId
							+ " par " + user.getUserId());
					renderJson(request, new JsonObject()
							.put("status", "ok")
							.put("userId", userId)
							.put("dropped", dropped.result()));
				});
			});
		});
	}

	/**
	 * Récupère la session {@code sessionId} et vérifie qu'elle est visible par l'administrateur
	 * appelant avant d'exécuter {@code action}. Répond 401/404 sinon.
	 */
	private void withSessionInScope(final HttpServerRequest request, final String sessionId,
			final java.util.function.BiConsumer<UserInfos, JsonObject> action) {
		UserUtils.getUserInfos(eb, request, user -> {
			if (user == null || (!user.isADMC() && !user.isADML())) {
				unauthorized(request);
				return;
			}
			UserUtils.listSessions(eb, ar -> {
				if (ar.failed()) {
					log.error("Error listing sessions", ar.cause());
					renderError(request);
					return;
				}
				final Set<String> scope = adminLocalScope(user);
				for (Object o : ar.result().getJsonArray("sessions", new JsonArray())) {
					if (!(o instanceof JsonObject)) continue;
					final JsonObject session = (JsonObject) o;
					if (!sessionId.equals(session.getString("sessionId"))) continue;
					if (scope != null && !inScope(session, scope)) {
						unauthorized(request);
						return;
					}
					action.accept(user, session);
					return;
				}
				notFound(request);
			});
		});
	}

	/**
	 * Périmètre d'un administrateur : {@code null} pour un super-admin (aucune restriction),
	 * sinon l'ensemble des établissements sur lesquels porte sa fonction ADMIN_LOCAL.
	 *
	 * <p>Publique et statique pour que les autres contrôleurs du module s'appuient sur cette
	 * règle plutôt que d'en écrire une seconde : un périmètre d'administration qui diverge
	 * entre deux routes finit par autoriser ce qu'il devait restreindre.</p>
	 */
	public static Set<String> adminLocalScope(final UserInfos user) {
		if (user.isADMC()) {
			return null;
		}
		final UserInfos.Function adminLocal = user.getFunctions() != null
				? user.getFunctions().get(DefaultFunctions.ADMIN_LOCAL) : null;
		final List<String> structures = adminLocal != null ? adminLocal.getScope() : null;
		return structures != null ? new HashSet<>(structures) : new HashSet<>();
	}

	private boolean inScope(final JsonObject session, final Set<String> scope) {
		final JsonArray structures = session.getJsonArray("structures");
		if (structures == null) {
			return false;
		}
		for (Object structureId : structures) {
			if (scope.contains(structureId)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Appareils actuellement connectés au compte de l'appelant (self-service, cf. dashboard
	 * /account/devices). Chaque entrée porte l'appareil ({@code ip}, {@code ua},
	 * {@code deviceId}), l'heure de connexion, la dernière activité, et deux marqueurs :
	 * {@code current} pour la session qui émet la requête, {@code trusted} pour un appareil
	 * que l'utilisateur a déclaré de confiance.
	 *
	 * <p>À la différence de {@code /auth/admin/sessions}, cette route ne liste que les sessions
	 * de l'appelant et n'exige aucun droit d'administration.</p>
	 */
	@Get("/sessions/mine")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void listMySessions(final HttpServerRequest request) {
		withCurrentSession(request, (userId, currentSessionId) -> {
			UserUtils.listSessionsByUserId(eb, userId, ar -> {
				if (ar.failed()) {
					log.error("Error listing sessions of user " + userId, ar.cause());
					renderError(request);
					return;
				}
				final JsonObject body = ar.result();
				final JsonArray sessions = body.getJsonArray("sessions", new JsonArray());
				CompositeFuture.all(devicesById(userId), deviceKeysByDeviceId(userId)).onSuccess(loaded -> {
					final JsonObject devices = loaded.resultAt(0);
					final JsonObject deviceKeys = loaded.resultAt(1);
					for (Object o : sessions) {
						if (!(o instanceof JsonObject)) continue;
						final JsonObject session = (JsonObject) o;
						session.put("current", currentSessionId != null
								&& currentSessionId.equals(session.getString("sessionId")));
						final JsonObject device = devices.getJsonObject(session.getString("deviceId", ""));
						session.put("trusted", device != null && Boolean.TRUE.equals(device.getBoolean("trusted")));
						if (device != null && device.getLong("firstSeen") != null) {
							session.put("deviceFirstSeen", device.getLong("firstSeen"));
						}
						// Clé enrôlée sur cet appareil : ce qu'il faut révoquer si on le perd.
						final JsonObject key = deviceKeys.getJsonObject(session.getString("deviceId", ""));
						session.put("hasDeviceKey", key != null);
						if (key != null) {
							session.put("deviceCredentialId", key.getString("credentialId"));
							session.put("deviceKeyAssurance", key.getString("assurance"));
						}
						// L'identité est déjà connue de l'appelant, c'est son propre compte :
						// ne pas la renvoyer évite d'exposer plus que nécessaire.
						session.remove("login");
						session.remove("displayName");
						session.remove("functions");
					}
					renderJson(request, new JsonObject()
							.put("sessions", sessions)
							.put("count", sessions.size())
							.put("sessionTimeout", body.getLong("sessionTimeout"))
							.put("inactivityEnabled", body.getBoolean("inactivityEnabled", false)));
				}).onFailure(e -> {
					log.error("Error loading devices of user " + userId, e);
					renderError(request);
				});
			});
		});
	}

	/**
	 * Ferme une session de l'appelant : déconnexion d'un appareil qu'il ne reconnaît pas.
	 * Répond 404 si la session n'existe pas ou n'est pas la sienne — sans distinguer les deux
	 * cas, pour ne pas faire de cette route un oracle sur les sessions des autres comptes.
	 *
	 * <p>Le segment {@code /session/} évite que {@code /sessions/mine/others} soit capté par
	 * cette route comme un identifiant de session.</p>
	 */
	@Delete("/sessions/mine/session/:sessionId")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deleteMySession(final HttpServerRequest request) {
		final String sessionId = request.params().get("sessionId");
		if (StringUtils.isEmpty(sessionId)) {
			badRequest(request);
			return;
		}
		withCurrentSession(request, (userId, currentSessionId) ->
			UserUtils.listSessionsByUserId(eb, userId, ar -> {
				if (ar.failed()) {
					log.error("Error listing sessions of user " + userId, ar.cause());
					renderError(request);
					return;
				}
				if (!ownsSession(ar.result(), sessionId)) {
					notFound(request);
					return;
				}
				UserUtils.deleteSessionPermanently(eb, sessionId, done -> {
					if (Boolean.TRUE.equals(done)) {
						trace.info(getIp(request) + " - Fermeture de la session " + sessionId
								+ " par son propriétaire " + userId);
						renderJson(request, new JsonObject().put("status", "ok").put("sessionId", sessionId));
					} else {
						renderError(request);
					}
				});
			}));
	}

	/**
	 * Ferme toutes les sessions de l'appelant sauf celle qui émet la requête : « me déconnecter
	 * partout ailleurs ». La session courante est préservée pour ne pas éjecter l'utilisateur
	 * de la page depuis laquelle il fait le ménage.
	 */
	@Delete("/sessions/mine/others")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deleteMyOtherSessions(final HttpServerRequest request) {
		withCurrentSession(request, (userId, currentSessionId) -> {
			if (StringUtils.isEmpty(currentSessionId)) {
				// Sans savoir laquelle est la session courante, « toutes sauf la mienne »
				// déconnecterait aussi l'appelant : mieux vaut refuser que surprendre.
				badRequest(request, "current.session.unknown");
				return;
			}
			UserUtils.listSessionsByUserId(eb, userId, ar -> {
				if (ar.failed()) {
					log.error("Error listing sessions of user " + userId, ar.cause());
					renderError(request);
					return;
				}
				final JsonArray dropped = new JsonArray();
				for (Object o : ar.result().getJsonArray("sessions", new JsonArray())) {
					if (!(o instanceof JsonObject)) continue;
					final String sessionId = ((JsonObject) o).getString("sessionId");
					if (StringUtils.isEmpty(sessionId) || sessionId.equals(currentSessionId)) {
						continue;
					}
					dropped.add(sessionId);
					UserUtils.deleteSessionPermanently(eb, sessionId, done -> {
						if (!Boolean.TRUE.equals(done)) {
							log.error("Error dropping session " + sessionId + " of user " + userId);
						}
					});
				}
				trace.info(getIp(request) + " - Fermeture de " + dropped.size()
						+ " session(s) par leur propriétaire " + userId);
				renderJson(request, new JsonObject()
						.put("status", "ok")
						.put("dropped", dropped));
			});
		});
	}

	/**
	 * Marque un appareil de l'appelant comme étant de confiance : il ne déclenchera plus
	 * d'alerte de connexion inhabituelle.
	 */
	@Post("/sessions/mine/device/:deviceId/trust")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void trustMyDevice(final HttpServerRequest request) {
		setDeviceTrust(request, true);
	}

	/** Retire la confiance accordée à un appareil. */
	@Delete("/sessions/mine/device/:deviceId/trust")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void untrustMyDevice(final HttpServerRequest request) {
		setDeviceTrust(request, false);
	}

	private void setDeviceTrust(final HttpServerRequest request, final boolean trusted) {
		final String deviceId = request.params().get("deviceId");
		if (StringUtils.isEmpty(deviceId)) {
			badRequest(request);
			return;
		}
		if (deviceService == null) {
			renderError(request);
			return;
		}
		withCurrentSession(request, (userId, currentSessionId) ->
			deviceService.setTrusted(userId, deviceId, trusted)
				.onSuccess(found -> {
					if (Boolean.TRUE.equals(found)) {
						renderJson(request, new JsonObject()
								.put("status", "ok")
								.put("deviceId", deviceId)
								.put("trusted", trusted));
					} else {
						notFound(request);
					}
				})
				.onFailure(e -> {
					log.error("Error updating trust of device " + deviceId, e);
					renderError(request);
				}));
	}

	/**
	 * Résout, pour une requête authentifiée, l'utilisateur et l'identifiant de sa session
	 * courante, puis exécute {@code action}. Répond 401 si la requête n'est pas rattachée à
	 * un utilisateur.
	 *
	 * <p>On lit la session plutôt que le seul cookie {@code oneSessionId} : le tableau de bord
	 * appelle l'ENT avec un jeton Bearer quand la plateforme est adossée à Keycloak, et aucun
	 * cookie ne circule alors — le marqueur « cet appareil » manquerait. L'identifiant de
	 * session courante peut malgré tout être absent (identification sans session nommée) :
	 * les appelants doivent le tolérer.</p>
	 */
	private void withCurrentSession(final HttpServerRequest request,
			final java.util.function.BiConsumer<String, String> action) {
		UserUtils.getSession(eb, request, session -> {
			final String userId = session != null ? session.getString("userId") : null;
			if (StringUtils.isEmpty(userId)) {
				unauthorized(request);
				return;
			}
			action.accept(userId,
					session.getJsonObject("sessionMetadata", new JsonObject()).getString("_id"));
		});
	}

	/**
	 * Appareils mémorisés de l'utilisateur, indexés par {@code deviceId}. Renvoie un objet vide
	 * plutôt qu'un échec si le service n'est pas configuré : la liste des sessions ouvertes
	 * reste utile même sans la notion d'appareil de confiance.
	 */
	private Future<JsonObject> devicesById(final String userId) {
		if (deviceService == null) {
			return Future.succeededFuture(new JsonObject());
		}
		return deviceService.devicesByIdFor(userId);
	}

	/**
	 * Appareils du compte portant une clé enrôlée, indexés par {@code deviceId}. Permet
	 * d'indiquer dans la liste des sessions lesquels peuvent prouver leur identité par leur
	 * coffre matériel, et donc lesquels il faut penser à révoquer en cas de perte.
	 *
	 * <p>Comme pour les appareils, l'absence du service ne doit pas priver l'utilisateur de la
	 * liste de ses sessions.</p>
	 */
	private Future<JsonObject> deviceKeysByDeviceId(final String userId) {
		if (deviceCredentialService == null) {
			return Future.succeededFuture(new JsonObject());
		}
		return deviceCredentialService.listActiveFor(userId).map(credentials -> {
			final JsonObject byDeviceId = new JsonObject();
			for (Object o : credentials) {
				if (!(o instanceof JsonObject)) continue;
				final JsonObject credential = (JsonObject) o;
				final String deviceId = credential.getString("deviceId");
				if (isNotEmpty(deviceId)) {
					byDeviceId.put(deviceId, new JsonObject()
							.put("credentialId", credential.getString("_id"))
							.put("assurance", credential.getString("assurance")));
				}
			}
			return byDeviceId;
		});
	}

	private boolean ownsSession(final JsonObject body, final String sessionId) {
		for (Object o : body.getJsonArray("sessions", new JsonArray())) {
			if (o instanceof JsonObject && sessionId.equals(((JsonObject) o).getString("sessionId"))) {
				return true;
			}
		}
		return false;
	}

	@Get("/reset/:resetCode")
	public void resetPassword(final HttpServerRequest request) {
		resetPasswordView(request, null);
	}

	private void resetPasswordView(final HttpServerRequest request, final JsonObject p) {
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				JsonObject params = p;
				if (params == null) {
					params = new JsonObject();
				}
				if (user != null && "password".equals(request.params().get("resetCode"))) {
					renderView(request, params.put("login", user.getLogin()).put("callback", "/userbook/mon-compte"),
							"changePassword.html", null);
				} else if (user != null && "forceChangePassword".equals(request.params().get("resetCode"))) {
					renderView(request, params.put("login", user.getLogin())
									.put("callback", getOrElse(request.params().get("callback"), "/")),
							"forceChangePassword.html", null);
				} else {
					renderView(request,
							params.put("notLoggedIn", user == null).put("login", request.params().get("login"))
									.put("resetCode", request.params().get("resetCode")),
							"reset.html", null);
				}
			}
		});
	}

	@Post("/changePassword")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void changePasswordSubmit(final HttpServerRequest request) {
		changePassword(request);
	}

	@Post("/reset")
	public void resetPasswordSubmit(final HttpServerRequest request) {
		changePassword(request);
	}

	private void changePassword(final HttpServerRequest request) {
		request.setExpectMultipart(true);
		request.endHandler(new io.vertx.core.Handler<Void>() {

			@Override
			public void handle(Void v) {
				final String login = request.formAttributes().get("login");
				final String resetCode = request.formAttributes().get("resetCode");
				final String oldPassword = request.formAttributes().get("oldPassword");
				final String password = request.formAttributes().get("password");
				String confirmPassword = request.formAttributes().get("confirmPassword");
				final String callback = Utils.getOrElse(request.formAttributes().get("callback"), "/auth/login", false);
				final String forceChange = Utils.getOrElse(request.formAttributes().get("forceChange"), "");
				if (login == null
						|| ((resetCode == null || resetCode.trim().isEmpty())
						&& (oldPassword == null || oldPassword.trim().isEmpty() || oldPassword.equals(password)))
						|| password == null || login.trim().isEmpty() || password.trim().isEmpty()
						|| !password.equals(confirmPassword)
						|| !passwordPolicy.patternFor(request).matcher(password).matches()) {
					trace.info(getIp(request) + " - Erreur lors de la réinitialisation " + "du mot de passe de l'utilisateur " + login + " - Referer " + request.headers().get("Referer"));
					JsonObject error = new JsonObject().put("error", new JsonObject().put("message", I18n.getInstance()
							.translate("auth.reset.invalid.argument", getHost(request), I18n.acceptLanguage(request))));
					if (resetCode != null) {
						error.put("resetCode", resetCode);
					}
					renderJson(request, error);
				} else {
					// Compte aux identifiants verrouillés : refus explicite, avant toute vérification.
					userAuthAccount.areCredentialsLocked(login, locked -> {
					if (locked) {
						trace.info(getIp(request) + " - Changement de mot de passe refusé, identifiants verrouillés pour l'utilisateur " + login);
						JsonObject error = new JsonObject().put("error", new JsonObject().put("message", I18n.getInstance()
								.translate("auth.credentials.locked", getHost(request), I18n.acceptLanguage(request))));
						if (resetCode != null) {
							error.put("resetCode", resetCode);
						}
						renderJson(request, error);
						return;
					}
					DataHandler data = oauthDataFactory.create(new HttpServerRequestAdapter(request));
					data.getUserId(login, oldPassword, new Handler<Try<AccessDenied, String>>() {

						@Override
						public void handle(Try<AccessDenied, String> tryUserId) {

							String userId = null;
							try {
								userId = tryUserId.get();
							} catch (AccessDenied e) {
								// Will be handled by resetCode check
							}

							// Keep current session and app token alive
							Optional<String> sessionId = UserUtils.getSessionId(request);
							Optional<String> appToken = AppOAuthResourceProvider.getTokenId(new SecureHttpServerRequest(request));

							final String sessionIdStr = sessionId.isPresent() ? sessionId.get() : null;
							final String appTokenStr = appToken.isPresent() ? appToken.get() : null;
							final io.vertx.core.Handler<String> resultHandler = new io.vertx.core.Handler<String>() {

								@Override
								public void handle(String resetedUserId) {
									if (resetedUserId != null) {
											trace.info(getIp(request) + " - Réinitialisation réussie du mot de passe de l'utilisateur " + login + " - Referer " + request.headers().get("Referer"));
										final boolean forcedChangePw = "force".equals(forceChange);
										UserUtils.deleteCacheSession(eb, resetedUserId,  forcedChangePw ? null : sessionIdStr, deleted -> {
											if (sessionIdStr == null || forcedChangePw) {
												CookieHelper.set("oneSessionId", "", 0l, request);
												CookieHelper.set("authenticated", "", 0l, request);
											}
											if (forcedChangePw) {
												redirectionService.redirect(request, config.getJsonObject("authenticationServer",
														new JsonObject()).getString("loginURL", "/auth/login"));
											} else {
												redirectionService.redirect(request, callback);
											}
										});
										UserUtils.deletePermanentSession(eb, resetedUserId, sessionIdStr, appTokenStr, null);
									} else {
											trace.info(getIp(request) + " - Erreur lors de la réinitialisation du mot de passe de l'utilisateur "+ login + " - Referer " + request.headers().get("Referer"));
										error(request, resetCode);
									}
								}
							};

							if (resetCode != null && !resetCode.trim().isEmpty()) {
								userAuthAccount.resetPassword(login, resetCode, password, request, resultHandler);
							} else if(userId != null && !userId.trim().isEmpty()) {
								userAuthAccount.changePassword(login, password, request, resultHandler);
							} else {
								error(request, null);
							}

						}
					});
					});
				}
			}

			private void error(final HttpServerRequest request, final String resetCode) {
				JsonObject error = new JsonObject().put("error", new JsonObject().put("message",
						I18n.getInstance().translate("reset.error", getHost(request), I18n.acceptLanguage(request))));
				if (resetCode != null) {
					error.put("resetCode", resetCode);
				}
				renderJson(request, error);
			}
		});

	}

	@Get("/cgu")
	public void cgu(final HttpServerRequest request) {
		final JsonObject context = new JsonObject();
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				context.put("notLoggedIn", user == null);
				renderView(request, context);
			}
		});
	}

	@Post("/cgu")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@ResourceFilter(SuperAdminFilter.class)
	public void needToValidateCgu(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, data -> {
			if (data == null) {
				badRequest(request);
				return;
			}
				final String userId = data.getString("userId");
				this.userAuthAccount.needToValidateCgu(userId, ok->{
					if(ok) {
						noContent(request);
					}else {
						badRequest(request,"cgu.accept.failed");
					}
				});
		});
	}

	@Put("/cgu/revalidate")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void revalidateCgu(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, user -> {
			if(user==null) {
				unauthorized(request,"cgu.accept.unauthorized");
			}else {
				String userId = user.getUserId();
				this.userAuthAccount.revalidateCgu(userId, ok->{
					if(ok) {
						noContent(request);	
					}else {
						badRequest(request,"cgu.accept.failed");
					}
				});
			}
		});
	}

	@Get("/user/mfa/code")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void getUserMfaCode(final HttpServerRequest request) {
		// Get current code status (outdated|pending|valid)
		// May send a new code by sms or email, depending on the conf.
		UserUtils.getSession(eb, request, session -> {
			if (session == null) {
				renderError(request, new JsonObject().put("error", "session.not.found"));
				return;
			}
			final UserInfos userInfos = UserUtils.sessionToUserInfos(session);
			if (userInfos == null) {
				unauthorized(request);
				return;
			}

			// ?channel=email : code de repli quand l'application d'authentification n'est pas à portée de main
			mfaSvc.startMfaWorkflow(request, session, userInfos, request.params().get("channel"))
			.onSuccess( mfaState -> {
				/*{
					"type": "sms | email",
					"waitInSeconds": "estimated number of seconds before code reaches the mobile phone or mailbox",
					"state"?: {
						"state": "outdated | pending | valid", 
						"tries": number of remaining retries before code becomes outdated,
						"ttl": number of seconds remaining before expiration of the code
					}
				}*/
				mfaState.remove("valid");
				final String mfaType = mfaState.containsKey("type")
					? (String) mfaState.remove("type")
					: (Mfa.withSms() ? Mfa.TYPE_SMS : Mfa.TYPE_EMAIL);
				renderJson(request, new JsonObject()
					.put("type", mfaType)
					// adresse e-mail ou numéro masqué, pour indiquer où le code a été envoyé
					.put("target", mfaState.remove("target"))
					.put("waitInSeconds", UserValidation.getDefaultWaitInSeconds())
					.put("state", mfaState)
				);
			})
			.onFailure( e -> {
				renderError( request, new JsonObject().put("error", e.getMessage()) );
			});
		});
	}

	@Post("/user/mfa/code")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void postUserMfaCode(final HttpServerRequest request) {
		UserUtils.getSession(eb, request, session -> {
			if (session == null) {
				renderError(request, new JsonObject().put("error", "session.not.found"));
				return;
			}
			final UserInfos userInfos = UserUtils.sessionToUserInfos(session);
			if (userInfos == null) {
				unauthorized(request);
				return;
			}

			// Try validating a MFA workflow with a code
			RequestUtils.bodyToJson(request, pathPrefix + "postUserMfaCode", payload -> {
				final String key = payload.getString("key");

				mfaSvc.tryCode(request, userInfos, key)
				.onSuccess( mfaState -> {
					/*{
						"state": "outdated | pending | valid", 
						"tries": number of remaining retries before code becomes outdated,
						"ttl": number of seconds remaining before expiration of the code
					}*/
					mfaState.remove("valid");
					renderJson(request, mfaState);
				})
				.onFailure( exception -> {
					renderError(request, new JsonObject().put("error", exception.getMessage()));
				});
			});
		});
	}

	/**
	 * Réglages du second facteur du compte connecté : modes proposés par la plateforme, mode choisi,
	 * application d'authentification enregistrée ou non.
	 */
	@Get("/user/mfa/settings")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void getUserMfaSettings(final HttpServerRequest request) {
		withMfaSession(request, false, (session, userInfos) ->
			mfaSvc.getSettings(userInfos)
				.onSuccess(settings -> renderJson(request, settings
					// Second facteur exigé dès la connexion, et déjà franchi ou non dans cette session :
					// le tableau de bord et l'application mobile s'en servent pour présenter la
					// vérification avant tout autre appel (sinon redirigé vers /auth/validate-mfa).
					.put("atLogin", mfaRequiredAtLogin(session))
					.put("verified", Boolean.TRUE.equals(UserValidation.getIsMFA(eb, session)))))
				.onFailure(e -> renderError(request, new JsonObject().put("error", e.getMessage()))));
	}

	/** Choix du mode de second facteur : body { "type": "email" | "sms" | "totp" }. */
	@Put("/user/mfa/settings")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void putUserMfaSettings(final HttpServerRequest request) {
		withMfaSession(request, true, (session, userInfos) ->
			RequestUtils.bodyToJson(request, payload ->
				mfaSvc.setPreferredType(userInfos, payload.getString("type"))
					.onSuccess(settings -> renderJson(request, settings))
					.onFailure(e -> badRequest(request, e.getMessage()))));
	}

	/**
	 * Démarre l'enregistrement d'une application d'authentification : body { "deviceName"?: "…" }.
	 * Renvoie le secret et l'URI otpauth à afficher en QR code ; si la session n'a pas franchi le
	 * second facteur, un code de preuve part aussi à l'adresse e-mail du compte (`proof: "email"`).
	 */
	@Post("/user/mfa/totp")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void postUserMfaTotp(final HttpServerRequest request) {
		withMfaSession(request, false, (session, userInfos) ->
			RequestUtils.bodyToJson(request, payload -> {
				final JsonObject mfaConfig = Mfa.Factory.getFactory().getConfig();
				final String issuer = (mfaConfig != null) ? mfaConfig.getString("totpIssuer", "Open ENT") : "Open ENT";
				mfaSvc.startTotpEnrollment(request, userInfos, issuer, payload.getString("deviceName"),
						Boolean.TRUE.equals(UserValidation.getIsMFA(eb, session)))
					.onSuccess(enrollment -> renderJson(request, enrollment))
					.onFailure(e -> badRequest(request, e.getMessage()));
			}));
	}

	/** Confirme l'application avec un premier code : body { "code": "123456", "emailCode"?: "654321" }. */
	@Post("/user/mfa/totp/confirm")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void confirmUserMfaTotp(final HttpServerRequest request) {
		withMfaSession(request, false, (session, userInfos) ->
			RequestUtils.bodyToJson(request, payload ->
				mfaSvc.confirmTotpEnrollment(request, userInfos, payload.getString("code"), payload.getString("emailCode"),
						Boolean.TRUE.equals(UserValidation.getIsMFA(eb, session)))
					.onSuccess(result -> renderJson(request, result))
					.onFailure(e -> badRequest(request, e.getMessage()))));
	}

	/** Retire l'application d'authentification enregistrée par la personne (pas une clé remise par l'administration). */
	@Delete("/user/mfa/totp")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deleteUserMfaTotp(final HttpServerRequest request) {
		withMfaSession(request, true, (session, userInfos) ->
			mfaSvc.removeTotp(userInfos)
				.onSuccess(settings -> renderJson(request, settings))
				.onFailure(e -> badRequest(request, e.getMessage())));
	}

	/**
	 * Même règle que {@code Mfa.isRequiredAtLogin} (edifice-entcore-libs) : indicateur `mfaAtLogin`
	 * calculé à la création de la session, et au moins un moyen de recevoir ou de produire un code.
	 * Recalculée ici pour ne pas dépendre d'une version des bibliothèques qui la porte.
	 */
	private static boolean mfaRequiredAtLogin(final JsonObject session) {
		if (session == null || !Boolean.TRUE.equals(session.getBoolean("mfaAtLogin"))) {
			return false;
		}
		final boolean hasTotp = Boolean.TRUE.equals(session.getBoolean("hasTotp"));
		final boolean hasDevice = Boolean.TRUE.equals(session.getBoolean("hasDevice"));
		final boolean hasEmail = !StringUtils.isEmpty(StringUtils.trimToNull(session.getString("email")));
		final boolean hasMobile = !StringUtils.isEmpty(StringUtils.trimToNull(session.getString("mobile")));
		return (Mfa.withDevice() && hasDevice) || (Mfa.withTotp() && hasTotp)
				|| (Mfa.withEmail() && hasEmail) || (Mfa.withSms() && hasMobile);
	}

	/**
	 * Résout la session ; pour une modification (`requireMfa`), exige que le second facteur ait déjà
	 * été franchi dans cette session quand il s'applique au compte. Sans cette garde, un mot de passe
	 * dérobé suffirait à enregistrer sa propre application et à franchir ensuite le second facteur.
	 */
	private void withMfaSession(final HttpServerRequest request, final boolean requireMfa,
			final java.util.function.BiConsumer<JsonObject, UserInfos> handler) {
		UserUtils.getSession(eb, request, session -> {
			if (session == null) {
				unauthorized(request);
				return;
			}
			final UserInfos userInfos = UserUtils.sessionToUserInfos(session);
			if (userInfos == null) {
				unauthorized(request);
				return;
			}
			if (requireMfa && !Mfa.isNotActivatedForUser(userInfos)
					&& !Boolean.TRUE.equals(UserValidation.getIsMFA(eb, session))) {
				renderJson(request, new JsonObject().put("error", "mfa.required"), 403);
				return;
			}
			handler.accept(session, userInfos);
		});
	}

	@Delete("/sessions")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deletePermanentSessions(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, new io.vertx.core.Handler<UserInfos>() {
			@Override
			public void handle(UserInfos user) {
				if (user != null) {
					String sessionId = CookieHelper.getInstance().getSigned("oneSessionId", request);
					UserUtils.deletePermanentSession(eb, user.getUserId(), sessionId, null,
							new io.vertx.core.Handler<Boolean>() {
								@Override
								public void handle(Boolean event) {
									if (event) {
										ok(request);
									} else {
										renderError(request);
									}
								}
							});
				} else {
					unauthorized(request);
				}
			}
		});
	}

	@Post("/generate/otp")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void generateOTP(HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, user -> {
			if (user != null) {
				userAuthAccount.generateOTP(user.getUserId(), defaultResponseHandler(request));
			} else {
				unauthorized(request, "invalid.user");
			}
		});
	}

	@Get("/revalidate-terms")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void revalidateTerms(final HttpServerRequest request) {
		renderView(request);
	}

	@Get("/validate-mail")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void validateMail(HttpServerRequest request) {
		renderView(request);
	}

	@Get("/validate-mfa")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void validateMfa(HttpServerRequest request) {
		renderView(request);
	}

	public void setUserAuthAccount(UserAuthAccount userAuthAccount) {
		this.userAuthAccount = userAuthAccount;
	}

	public void setEmailFallback(EmailFallback emailFallback) {
		this.emailFallback = emailFallback != null ? emailFallback : EmailFallback.NONE;
	}

	public void setEventStore(EventStore eventStore) {
		this.eventStore = eventStore;
	}

	public void setAuthorizedHostsLogin(JsonArray authorizedHostsLogin) {
		this.authorizedHostsLogin = authorizedHostsLogin;
	}

	public void setOauthDataFactory(DataHandlerFactory oauthDataFactory) {
		this.oauthDataFactory = oauthDataFactory;
	}

	public void setCheckFederatedLogin(boolean checkFederatedLogin) {
		this.checkFederatedLogin = checkFederatedLogin;
	}

	public void setMfaService( final MfaService mfaSvc ) {
		this.mfaSvc = mfaSvc;
	}

	public void setNotification(final TimelineHelper notification) {
		this.notification = notification;
	}

	public void setDeviceService(final DeviceService deviceService) {
		this.deviceService = deviceService;
	}

	public void setNewDeviceNotifier(final NewDeviceNotifier newDeviceNotifier) {
		this.newDeviceNotifier = newDeviceNotifier;
	}

	public void setDeviceCredentialService(final DeviceCredentialService deviceCredentialService) {
		this.deviceCredentialService = deviceCredentialService;
	}


	/**
	 *
	 * This method is used to force the password change for a user
	 * @param request
	 * 				- the request with the userId, the userId to force the password change
	 *
	 * @response 200 if the force change password has been sent
	 * @response 400 if the userId is empty
	 *
	 *
	 */
	@Post("/forceChangePassword")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@ResourceFilter(AdminFilter.class)
	public void forceChangePassword(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, new io.vertx.core.Handler<JsonObject>() {
			@Override
			public void handle(JsonObject data) {

				final String userId = data.getString("userId");

				if (userId == null || userId.trim().isEmpty()) {
					badRequest(request);
					return;
				}

				userAuthAccount.forceChangePassword(userId, either -> {
					if (either.isRight()) {
						renderJson(request, either.right().getValue());
					} else {
						renderError(request);
					}
				});
			}
		});
	}

	@Post("/erasePassword")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@ResourceFilter(AdminFilter.class)
	public void erasePassword(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, new io.vertx.core.Handler<JsonObject>() {
			@Override
			public void handle(JsonObject data) {
				final String userId = data.getString("userId");

				if (userId == null || userId.trim().isEmpty()) {
					badRequest(request);
					return;
				}

				userAuthAccount.erasePassword(userId, either -> {
					if (either.isRight()) {
						renderJson(request, either.right().getValue());
					} else {
						renderError(request);
					}
				});
			}
		});

	}

	/**
	 * Allows an admin to verify a TOTP code against a user's enrolled secret.
	 * POST body: { "userId": "...", "code": "123456" }
	 * Response: { "state": "valid" | "invalid" | "not.enrolled" }
	 */
	@Post("/user/totp/verify")
	@SecuredAction(value = "", type = ActionType.RESOURCE)
	@ResourceFilter(AdminFilter.class)
	public void verifyUserTotp(final HttpServerRequest request) {
		RequestUtils.bodyToJson(request, payload -> {
			final String userId = payload.getString("userId");
			final String code = payload.getString("code");
			if (userId == null || userId.trim().isEmpty() || code == null || code.trim().isEmpty()) {
				badRequest(request);
				return;
			}
			mfaSvc.verifyTotpForUser(userId, code)
				.onSuccess(result -> renderJson(request, result))
				.onFailure(e -> renderError(request, new JsonObject().put("error", e.getMessage())));
		});
	}
}
