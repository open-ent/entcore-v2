/*
 * Copyright © "Open ENT", 2026
 *
 * This program is free software, licensed under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, version 3 of the License.
 */

package org.entcore.auth.controllers;

import fr.wseduc.mongodb.MongoDb;
import fr.wseduc.rs.ApiDoc;
import fr.wseduc.rs.Get;
import fr.wseduc.rs.Post;
import fr.wseduc.webutils.http.BaseController;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.entcore.auth.security.ClientDevice;
import org.entcore.auth.security.IpBanSuspension;
import org.entcore.auth.security.SessionCookies;
import org.entcore.common.events.EventStore;
import org.entcore.common.neo4j.Neo4j;
import org.entcore.common.user.DefaultFunctions;
import org.entcore.common.user.UserUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * Accès à la démonstration par lien personnel.
 *
 * <p>Le visiteur qui demande à découvrir l'ENT (vitrine {@code /discover} de portal-mui) reçoit
 * par courriel un lien à son nom au lieu du login et du mot de passe d'un compte partagé. Le lien
 * porte un jeton ; la demande ({@code demo_leads}) en garde l'empreinte, son échéance et le login
 * du compte de démonstration du rôle choisi. Chaque entrée par ce lien ouvre une session
 * <b>ordinaire</b> de ce compte et s'inscrit dans l'historique du prospect
 * ({@code demo_lead_events}, type {@code login}) : on sait qui utilise la démonstration, et quand.</p>
 *
 * <p>Ce n'est pas le mode assistance : la session n'est ni en lecture seule ni bornée à deux
 * heures — le visiteur doit pouvoir écrire —, et ce n'est pas un administrateur qui l'ouvre mais
 * le jeton. D'où les garde-fous sur le compte visé : seul un compte aux identifiants verrouillés
 * ({@code lockedCredentials}), non bloqué, et sans fonction de super-administrateur ni
 * d'administrateur de collectivité peut être ouvert ainsi.
 * Une demande mal renseignée ou un jeton dérobé ne peut donc ouvrir qu'un compte de démonstration.</p>
 *
 * <p>Deux temps, comme la désinscription de la vitrine : le {@code GET} n'affiche qu'une page avec
 * un bouton, et c'est le {@code POST} qui ouvre la session et la compte. Les messageries ouvrent
 * les liens d'un courriel pour les analyser ; sans ce second temps, chaque analyse passerait pour
 * une visite.</p>
 */
public class DemoAccessController extends BaseController {

	public static final String LEADS_COLLECTION = "demo_leads";
	public static final String LEAD_EVENTS_COLLECTION = "demo_lead_events";

	/** Jeton de la vitrine : 32 octets aléatoires en base64url sans remplissage. */
	private static final String TOKEN_PATTERN = "[A-Za-z0-9_-]{43}";

	private static final String TARGET_QUERY =
			"MATCH (u:User {login: $login}) " +
			"OPTIONAL MATCH (u)-[:HAS_FUNCTION]->(f:Function) " +
			"RETURN u.id as id, u.displayName as displayName, u.blocked as blocked, " +
			"u.lockedCredentials as lockedCredentials, collect(distinct f.externalId) as functions";

	private EventStore eventStore;

	@Get("/demo/enter")
	@ApiDoc("Page d'entrée dans la démonstration par lien personnel (n'ouvre rien)")
	public void enterPage(final HttpServerRequest request) {
		final String token = request.params().get("t");
		if (token == null || !token.matches(TOKEN_PATTERN)) {
			page(request, 400, "Ce lien de démonstration est incomplet. Copiez-le en entier depuis "
					+ "le courriel reçu, ou refaites une demande sur la page de découverte.", null);
			return;
		}
		page(request, 200, "Vous allez entrer dans l'ENT avec un compte de démonstration. "
				+ "Ce compte est partagé : n'y saisissez aucune donnée personnelle.", token);
	}

	@Post("/demo/enter")
	@ApiDoc("Ouvre une session de démonstration à partir d'un lien personnel")
	public void enter(final HttpServerRequest request) {
		request.setExpectMultipart(true);
		request.endHandler(v -> {
			final String token = request.formAttributes().get("t");
			if (token == null || !token.matches(TOKEN_PATTERN)) {
				refuse(request);
				return;
			}
			findLead(token)
				.compose(lead -> lead == null
						? Future.failedFuture("demo.access.invalid")
						: checkTarget(lead.getString("demoLogin")).map(target -> new JsonObject()
								.put("lead", lead).put("target", target)))
				.onFailure(th -> {
					log.info("Accès démo refusé : " + th.getMessage());
					refuse(request);
				})
				.onSuccess(found -> open(request, found.getJsonObject("lead"), found.getJsonObject("target")));
		});
	}

	/** Demande dont le jeton correspond et n'a pas expiré, sinon {@code null}. */
	private Future<JsonObject> findLead(final String token) {
		final Promise<JsonObject> promise = Promise.promise();
		MongoDb.getInstance().findOne(LEADS_COLLECTION, new JsonObject()
				.put("accessTokenHash", sha256(token))
				.put("accessExpiresAt", new JsonObject().put("$gt", System.currentTimeMillis())), res ->
				promise.complete("ok".equals(res.body().getString("status"))
						? res.body().getJsonObject("result") : null));
		return promise.future();
	}

	/** Le compte visé doit être un compte de démonstration : verrouillé, actif, sans administration globale. */
	private Future<JsonObject> checkTarget(final String login) {
		if (login == null || login.trim().isEmpty()) {
			return Future.failedFuture("demo.access.no.login");
		}
		final Promise<JsonObject> promise = Promise.promise();
		Neo4j.getInstance().execute(TARGET_QUERY, new JsonObject().put("login", login), res -> {
			final JsonArray result = "ok".equals(res.body().getString("status"))
					? res.body().getJsonArray("result") : null;
			if (result == null || result.isEmpty() || result.getJsonObject(0).getString("id") == null) {
				promise.fail("demo.access.target.notfound: " + login);
				return;
			}
			final JsonObject target = result.getJsonObject(0);
			final JsonArray functions = target.getJsonArray("functions", new JsonArray());
			if (!Boolean.TRUE.equals(target.getBoolean("lockedCredentials"))) {
				promise.fail("demo.access.target.not.locked: " + login);
			} else if (Boolean.TRUE.equals(target.getBoolean("blocked"))) {
				promise.fail("demo.access.target.blocked: " + login);
			} else if (functions.contains(DefaultFunctions.SUPER_ADMIN)
					|| functions.contains(DefaultFunctions.ADMIN_COLLECTIVITE)) {
				// L'administration locale reste permise : le compte « direction » de la démonstration
				// la porte, c'est ce qu'il montre. Son périmètre se limite à l'établissement de démo,
				// et le verrou, posé par un super-administrateur, désigne le compte comme tel.
				promise.fail("demo.access.target.admin: " + login);
			} else {
				promise.complete(target.put("login", login));
			}
		});
		return promise.future();
	}

	private void open(final HttpServerRequest request, final JsonObject lead, final JsonObject target) {
		final String userId = target.getString("id");
		final JsonObject device = ClientDevice.infos(request);
		// Même contrôle qu'une connexion par mot de passe : une adresse bannie reçoit la page
		// d'accès suspendu, pas une session.
		IpBanSuspension.pageFor(userId, device.getString("ip"), target.getString("login")).onComplete(ban -> {
			if (ban.succeeded() && ban.result() != null) {
				request.response().setStatusCode(302).putHeader("Location", ban.result()).end();
				return;
			}
			UserUtils.createSession(eb, userId, false, device, sessionId -> {
				if (sessionId == null || sessionId.trim().isEmpty()) {
					log.error("Accès démo : session non créée pour " + target.getString("login"));
					renderError(request);
					return;
				}
				SessionCookies.open(request, sessionId, false, config);
				record(lead, target, device);
				eventStore.createAndStoreEventByUserId(AuthController.AuthEvent.LOGIN.name(), userId, null, request);
				// Redirection relative : elle reste sur l'hôte du lien, celui du compte (collège ou
				// école), là où le cookie vient d'être posé.
				request.response().setStatusCode(302).putHeader("Location", "/").end();
			});
		});
	}

	/** Trace l'entrée dans l'historique du prospect et met à jour ses compteurs. */
	private void record(final JsonObject lead, final JsonObject target, final JsonObject device) {
		final String leadId = lead.getString("_id");
		final JsonObject now = MongoDb.now();
		MongoDb.getInstance().insert(LEAD_EVENTS_COLLECTION, new JsonObject()
				.put("_id", UUID.randomUUID().toString())
				.put("leadId", leadId)
				.put("type", "login")
				.put("at", now)
				.putNull("by")
				.put("payload", new JsonObject()
						.put("login", target.getString("login"))
						.put("displayName", target.getString("displayName"))
						.put("role", lead.getString("role"))
						.put("ip", device.getString("ip"))
						.put("userAgent", device.getString("ua"))));
		MongoDb.getInstance().update(LEADS_COLLECTION, new JsonObject().put("_id", leadId), new JsonObject()
				.put("$set", new JsonObject().put("lastLoginAt", now))
				.put("$inc", new JsonObject().put("loginCount", 1)));
	}

	private void refuse(final HttpServerRequest request) {
		page(request, 403, "Ce lien de démonstration n'est plus valable : il a expiré ou n'existe pas. "
				+ "Refaites une demande sur la page de découverte pour en recevoir un nouveau.", null);
	}

	/**
	 * Page minimale, servie telle quelle : on y arrive depuis un courriel, une réponse JSON s'y
	 * afficherait brute. Le jeton figure dans l'adresse : ni cache ni référent.
	 */
	private void page(final HttpServerRequest request, final int status, final String message,
			final String token) {
		final StringBuilder html = new StringBuilder()
				.append("<!doctype html><html lang=\"fr\"><head><meta charset=\"utf-8\">")
				.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
				.append("<meta name=\"robots\" content=\"noindex\">")
				.append("<title>Démonstration</title></head><body style=\"font-family:sans-serif;")
				.append("max-width:34rem;margin:4rem auto;padding:0 1rem;line-height:1.5\">")
				.append("<h1>Démonstration</h1><p>").append(message).append("</p>");
		if (token != null) {
			html.append("<form method=\"post\" action=\"/auth/demo/enter\">")
				.append("<input type=\"hidden\" name=\"t\" value=\"").append(token).append("\">")
				.append("<button type=\"submit\" style=\"font-size:1.1rem;padding:.6rem 1.4rem;")
				.append("cursor:pointer\">Entrer dans la démonstration</button></form>");
		} else {
			html.append("<p><a href=\"/discover\">Page de découverte</a></p>");
		}
		html.append("</body></html>");
		request.response().setStatusCode(status)
				.putHeader("content-type", "text/html; charset=utf-8")
				.putHeader("Cache-Control", "no-store")
				.putHeader("Referrer-Policy", "no-referrer")
				.end(html.toString());
	}

	/** Empreinte du jeton, seule forme sous laquelle la demande le conserve. */
	public static String sha256(final String value) {
		try {
			final byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
			final StringBuilder sb = new StringBuilder();
			for (byte b : digest) {
				sb.append(String.format("%02x", b));
			}
			return sb.toString();
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	public void setEventStore(final EventStore eventStore) {
		this.eventStore = eventStore;
	}
}
