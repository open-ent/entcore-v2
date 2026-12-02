package org.entcore.common.security;

import fr.wseduc.mongodb.MongoDb;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.logging.Logger;
import io.vertx.core.logging.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Bannissements en cours, lus avec un cache court : consultés à chaque création de session.
 *
 * <p>Une base injoignable n'empêche jamais de se connecter : on garde le dernier état connu.
 * Une panne ne doit pas fermer l'ENT à tout le monde.</p>
 */
public final class IpBans {

    private static final Logger log = LoggerFactory.getLogger(IpBans.class);
    private static final long TTL_MS = 60_000L;

    private static volatile List<JsonObject> cached = Collections.emptyList();
    private static volatile long cachedAt = 0L;

    private IpBans() {
    }

    /** Le bannissement qui refuse cette connexion, ou {@code null}. */
    public static Future<JsonObject> matching(final String ip, final String userId) {
        if (ip == null || IpBan.isProtected(ip)) {
            return Future.succeededFuture(null);
        }
        return active().map(bans -> {
            final long now = System.currentTimeMillis();
            for (JsonObject ban : bans) {
                if (IpBan.covers(ban, ip, userId, now)) {
                    return ban;
                }
            }
            return null;
        });
    }

    static Future<List<JsonObject>> active() {
        if (System.currentTimeMillis() - cachedAt < TTL_MS) {
            return Future.succeededFuture(cached);
        }
        final Promise<List<JsonObject>> promise = Promise.promise();
        try {
            final JsonObject query = new JsonObject().put("status", IpBan.ACTIVE)
                    .put("endsAt", new JsonObject().put("$gt", System.currentTimeMillis()));
            MongoDb.getInstance().find(IpBan.COLLECTION, query, res -> {
                if ("ok".equals(res.body().getString("status"))) {
                    final List<JsonObject> bans = new ArrayList<>();
                    for (Object o : res.body().getJsonArray("results", new JsonArray())) {
                        if (o instanceof JsonObject) {
                            bans.add((JsonObject) o);
                        }
                    }
                    cached = Collections.unmodifiableList(bans);
                } else {
                    log.warn("Unable to load ip bans : " + res.body().getString("message"));
                }
                cachedAt = System.currentTimeMillis();
                promise.complete(cached);
            });
        } catch (Exception e) {
            log.warn("Unable to load ip bans", e);
            promise.complete(cached);
        }
        return promise.future();
    }

    /** Force la relecture au prochain appel (cf. {@link IpBan#CHANGED_ADDRESS}). */
    public static void invalidate() {
        cachedAt = 0L;
    }
}
