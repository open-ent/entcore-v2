package org.entcore.auth.security;

import fr.wseduc.mongodb.MongoDb;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.json.JsonObject;
import org.entcore.common.neo4j.Neo4j;
import org.entcore.common.geo.GeoIpLocator;
import org.entcore.common.security.IpBan;
import org.entcore.common.security.IpBans;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Accès suspendu par un bannissement d'adresse : ce que voit la personne dont le mot de passe est
 * correct, au lieu d'un « identifiant ou mot de passe incorrect » qui la pousserait à réessayer.
 *
 * <p>Elle reçoit un lien à jeton (30 minutes, lié au compte et au bannissement) vers une page
 * qui donne la référence, le motif public, la date de fin, et permet de demander une
 * explication. Aucune session ENT n'est ouverte. La base ne garde que l'empreinte du jeton.</p>
 */
public final class IpBanSuspension {

    public static final String TOKENS = "ip_ban_tokens";
    public static final String APPEALS = "ip_ban_appeals";
    public static final String PAGE = "/auth/acces-suspendu";
    static final long TOKEN_TTL_MS = 30 * 60_000L;
    private static final SecureRandom RANDOM = new SecureRandom();

    private IpBanSuspension() {
    }

    /**
     * Adresse de la page d'accès suspendu si cette connexion tombe sous un bannissement, sinon
     * {@code null}. Le super-administrateur n'est jamais concerné, comme dans le module session.
     */
    public static Future<String> pageFor(final String userId, final String ip, final String login) {
        if (userId == null || ip == null) {
            return Future.succeededFuture(null);
        }
        return IpBans.matching(ip, userId).compose(ban -> {
            if (ban == null) {
                return Future.succeededFuture((String) null);
            }
            return isSuperAdmin(userId).compose(superAdmin -> {
                if (superAdmin) {
                    return Future.succeededFuture((String) null);
                }
                final byte[] bytes = new byte[32];
                RANDOM.nextBytes(bytes);
                final String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                final long now = System.currentTimeMillis();
                final Promise<String> promise = Promise.promise();
                final MongoDb mongo = MongoDb.getInstance();
                mongo.save(IpBan.EVENTS_COLLECTION, new JsonObject().put("type", "REFUSED")
                        .put("banId", ban.getString("_id")).put("userId", userId).put("login", login)
                        .put("ip", GeoIpLocator.normalizeIp(ip)).put("date", MongoDb.now()));
                mongo.delete(TOKENS, new JsonObject().put("expiresAt", new JsonObject().put("$lt", now)));
                mongo.save(TOKENS, new JsonObject().put("_id", hash(token)).put("banId", ban.getString("_id"))
                        .put("userId", userId).put("login", login).put("expiresAt", now + TOKEN_TTL_MS), res ->
                        promise.complete("ok".equals(res.body().getString("status")) ? PAGE + "?t=" + token : null));
                return promise.future();
            });
        }).otherwise(e -> null);
    }

    /** Jeton valide et non expiré : {@code {banId, userId, login}}, sinon {@code null}. */
    public static Future<JsonObject> resolve(final String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            return Future.succeededFuture(null);
        }
        final Promise<JsonObject> promise = Promise.promise();
        MongoDb.getInstance().findOne(TOKENS, new JsonObject().put("_id", hash(token))
                .put("expiresAt", new JsonObject().put("$gt", System.currentTimeMillis())), res ->
                promise.complete(res.body().getJsonObject("result")));
        return promise.future();
    }

    private static Future<Boolean> isSuperAdmin(final String userId) {
        final Promise<Boolean> promise = Promise.promise();
        Neo4j.getInstance().execute("MATCH (u:User {id: $id})-[:HAS_FUNCTION]->(f:Function {externalId: 'SUPER_ADMIN'}) "
                + "RETURN count(f) AS n", new JsonObject().put("id", userId), res -> {
            final Object n = "ok".equals(res.body().getString("status")) && !res.body().getJsonArray("result").isEmpty()
                    ? res.body().getJsonArray("result").getJsonObject(0).getValue("n") : null;
            promise.complete(n instanceof Number && ((Number) n).longValue() > 0);
        });
        return promise.future();
    }

    static String hash(final String token) {
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            final StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
