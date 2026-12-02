package org.entcore.auth.services;

import fr.wseduc.mongodb.MongoDb;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.logging.Logger;
import io.vertx.core.logging.LoggerFactory;
import org.entcore.auth.security.InternalSecret;
import org.entcore.auth.security.IpBanSuspension;

import java.util.HashSet;
import java.util.Set;

/**
 * Envoi horaire au dashboard des événements utiles à la détection des comportements inhabituels
 * (assistances, échecs de connexion, connexions des comptes assistés et de leurs assistants) et
 * des nouvelles demandes d'explication. Le dashboard calcule les signaux et prévient les
 * super-administrateurs : la règle de détection reste en un seul endroit.
 *
 * <p>Les données sortent du socle vers le dashboard, authentifiées par le secret partagé ; aucune
 * route ne les rend à la demande. Sans URL ni secret valide, l'envoi est inactif.</p>
 */
public final class BehaviorEventsPublisher {

    private static final Logger log = LoggerFactory.getLogger(BehaviorEventsPublisher.class);
    static final long HOUR_MS = 3_600_000L;
    /** 25 heures : une journée entière de comptage, plus le délai « connexion après assistance ». */
    static final long WINDOW_MS = 25 * HOUR_MS;
    private static final int MAX_EVENTS = 20_000;
    private static final JsonObject KEYS = new JsonObject().put("event-type", 1).put("date", 1).put("userId", 1)
            .put("ip", 1).put("reason", 1).put("targetUserId", 1).put("_id", 0);

    private final MongoDb mongo = MongoDb.getInstance();
    private final HttpClient http;
    private final String url;
    private final String secret;
    private long appealsSince;

    private BehaviorEventsPublisher(final Vertx vertx, final String url, final String secret) {
        this.http = vertx.createHttpClient(new HttpClientOptions().setConnectTimeout(5000).setIdleTimeout(30));
        this.url = url;
        this.secret = secret;
        this.appealsSince = System.currentTimeMillis() - HOUR_MS;
    }

    /** Démarre l'envoi si {@code behaviorEvents.url} et {@code behaviorEvents.secret} sont configurés. */
    public static void start(final Vertx vertx, final JsonObject config) {
        final JsonObject conf = config.getJsonObject("behaviorEvents", new JsonObject());
        final String url = conf.getString("url");
        final String secret = conf.getString("secret");
        if (url == null || url.isEmpty() || !InternalSecret.configured(secret)) {
            log.info("[behavior] Envoi horaire des événements inactif (behaviorEvents.url ou secret absent).");
            return;
        }
        final BehaviorEventsPublisher publisher = new BehaviorEventsPublisher(vertx, url, secret);
        vertx.setTimer(conf.getLong("firstDelayMs", 5 * 60_000L), t -> publisher.run());
        vertx.setPeriodic(conf.getLong("periodMs", HOUR_MS), t -> publisher.run());
        log.info("[behavior] Envoi horaire des événements vers " + url);
    }

    void run() {
        final long now = System.currentTimeMillis();
        final long from = now - WINDOW_MS;
        final long since = appealsSince;
        find("events", new JsonObject().put("date", new JsonObject().put("$gte", from))
                .put("event-type", new JsonObject().put("$in", new JsonArray().add("IMPERSONATION_START").add("LOGIN_FAILURE"))), KEYS)
        .compose(events -> {
            // Seules les connexions des comptes assistés et de leurs assistants servent à la détection.
            final Set<String> ids = new HashSet<>();
            for (Object o : events) {
                final JsonObject e = (JsonObject) o;
                if ("IMPERSONATION_START".equals(e.getString("event-type"))) {
                    if (e.getString("userId") != null) ids.add(e.getString("userId"));
                    if (e.getString("targetUserId") != null) ids.add(e.getString("targetUserId"));
                }
            }
            final Future<JsonArray> logins = ids.isEmpty() ? Future.succeededFuture(new JsonArray())
                    : find("events", new JsonObject().put("event-type", "LOGIN").put("date", new JsonObject().put("$gte", from))
                            .put("userId", new JsonObject().put("$in", new JsonArray(new java.util.ArrayList<>(ids)))), KEYS);
            return logins.map(l -> events.addAll(l));
        })
        .compose(events -> find(IpBanSuspension.APPEALS, new JsonObject().put("createdAt", new JsonObject().put("$gt", since)),
                new JsonObject().put("reference", 1).put("login", 1).put("createdAt", 1).put("_id", 0))
                .map(appeals -> new JsonObject().put("events", events).put("appeals", appeals).put("from", from).put("to", now)))
        .compose(this::post)
        .onSuccess(status -> {
            if (status < 300) {
                appealsSince = now;
            } else {
                log.error("[behavior] Envoi refusé par le dashboard : HTTP " + status);
            }
        })
        .onFailure(e -> log.error("[behavior] Envoi des événements impossible", e));
    }

    private Future<JsonArray> find(final String collection, final JsonObject query, final JsonObject keys) {
        final Promise<JsonArray> promise = Promise.promise();
        mongo.find(collection, query, new JsonObject().put("date", 1), keys, 0, MAX_EVENTS, MAX_EVENTS, res -> {
            if ("ok".equals(res.body().getString("status"))) {
                promise.complete(res.body().getJsonArray("results", new JsonArray()));
            } else {
                promise.fail(res.body().getString("message", "mongo"));
            }
        });
        return promise.future();
    }

    private Future<Integer> post(final JsonObject payload) {
        return http.request(new RequestOptions().setMethod(HttpMethod.POST).setAbsoluteURI(url)
                        .putHeader("Content-Type", "application/json").putHeader("X-Internal-Secret", secret))
                .compose(req -> req.send(payload.encode()))
                .map(res -> res.statusCode());
    }
}
