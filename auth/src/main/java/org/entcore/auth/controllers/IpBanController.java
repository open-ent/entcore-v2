package org.entcore.auth.controllers;

import fr.wseduc.mongodb.MongoDb;
import fr.wseduc.rs.Get;
import fr.wseduc.rs.Post;
import fr.wseduc.security.ActionType;
import fr.wseduc.security.SecuredAction;
import fr.wseduc.webutils.http.BaseController;
import fr.wseduc.webutils.request.RequestUtils;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.eventbus.DeliveryOptions;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.logging.Logger;
import io.vertx.core.logging.LoggerFactory;
import org.entcore.auth.security.IpBanSuspension;
import org.entcore.common.http.ClientIp;
import org.entcore.common.neo4j.Neo4j;
import org.entcore.common.security.IpBan;
import org.entcore.common.security.IpBans;
import org.entcore.common.user.UserInfos;
import org.entcore.common.user.UserUtils;
import org.vertx.java.core.http.RouteMatcher;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bannissement d'adresses IP, réservé au super-administrateur.
 *
 * <p>Le refus des connexions se fait dans le module session ({@code AuthManager.bannedIp}), au
 * passage commun à toutes les créations de session. Ce contrôleur administre : aperçu de ce
 * qu'un bannissement toucherait, pose, levée, exemption d'un compte, journal.</p>
 *
 * <p>Garde-fous : adresse ou plage étroite seulement ({@link IpBan#invalidAddress}), fin
 * obligatoire, jamais l'adresse de l'auteur, et confirmation explicite dès que l'aperçu touche
 * plus de {@value #CONFIRM_ACCOUNTS} comptes ou un élève.</p>
 */
public class IpBanController extends BaseController {

    private static final Logger log = LoggerFactory.getLogger(IpBanController.class);
    private static final String EVENTS = "events";
    private static final String SESSIONS = "sessions";
    private static final int IMPACT_DAYS = 30;
    static final int CONFIRM_ACCOUNTS = 5;
    private static final int MAX_PUBLIC = 500;
    private static final int MAX_INTERNAL = 2000;
    private static final int SHOWN_ACCOUNTS = 50;
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom random = new SecureRandom();

    private MongoDb mongo;

    @Override
    public void init(Vertx vertx, JsonObject config, RouteMatcher rm,
                     Map<String, fr.wseduc.webutils.security.SecuredAction> securedActions) {
        super.init(vertx, config, rm, securedActions);
        this.mongo = MongoDb.getInstance();
        mongo.command(new JsonObject().put("createIndexes", IpBan.EVENTS_COLLECTION).put("indexes", new JsonArray()
                .add(new JsonObject().put("name", "banId_date").put("key", new JsonObject().put("banId", 1).put("date", -1)))).encode(),
                res -> { });
    }

    private void withSuperAdmin(final HttpServerRequest request, final io.vertx.core.Handler<UserInfos> handler) {
        UserUtils.getUserInfos(eb, request, user -> {
            if (user == null || !user.isADMC()) {
                unauthorized(request);
                return;
            }
            handler.handle(user);
        });
    }

    private void changed(final String banId, final String type, final UserInfos user, final JsonObject details) {
        IpBans.invalidate();
        vertx.eventBus().publish(IpBan.CHANGED_ADDRESS, new JsonObject().put("banId", banId));
        mongo.save(IpBan.EVENTS_COLLECTION, new JsonObject()
                .put("type", type).put("banId", banId)
                .put("by", new JsonObject().put("id", user.getUserId()).put("name", user.getUsername()))
                .put("details", details).put("date", MongoDb.now()));
    }

    // ───────────────────────────── Lecture ─────────────────────────────

    @Get("/admin/ip-bans")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void list(final HttpServerRequest request) {
        withSuperAdmin(request, user -> mongo.find(IpBan.COLLECTION, new JsonObject(),
                new JsonObject().put("createdAt", -1), null, 0, 200, 200, res -> {
            if (!"ok".equals(res.body().getString("status"))) {
                renderError(request);
                return;
            }
            final JsonArray bans = res.body().getJsonArray("results", new JsonArray());
            final JsonArray pipeline = new JsonArray()
                    .add(new JsonObject().put("$match", new JsonObject().put("type", "REFUSED")))
                    .add(new JsonObject().put("$group", new JsonObject().put("_id", "$banId")
                            .put("refused", new JsonObject().put("$sum", 1))
                            .put("last", new JsonObject().put("$max", "$date"))));
            mongo.command(new JsonObject().put("aggregate", IpBan.EVENTS_COLLECTION).put("pipeline", pipeline)
                    .put("cursor", new JsonObject()).encode(), agg -> {
                final JsonObject counts = new JsonObject();
                if ("ok".equals(agg.body().getString("status"))) {
                    for (Object o : agg.body().getJsonObject("result", new JsonObject())
                            .getJsonObject("cursor", new JsonObject()).getJsonArray("firstBatch", new JsonArray())) {
                        final JsonObject row = (JsonObject) o;
                        counts.put(row.getString("_id"), row);
                    }
                }
                final long now = System.currentTimeMillis();
                for (Object o : bans) {
                    final JsonObject ban = (JsonObject) o;
                    final JsonObject c = counts.getJsonObject(ban.getString("_id"));
                    ban.put("refused", c != null ? c.getInteger("refused", 0) : 0);
                    if (c != null && c.getValue("last") != null) {
                        ban.put("lastRefused", c.getValue("last"));
                    }
                    ban.put("current", IpBan.ACTIVE.equals(ban.getString("status")) && ban.getLong("endsAt", 0L) > now);
                }
                renderJson(request, new JsonObject().put("bans", bans)
                        .put("maxDays", IpBan.MAX_DAYS).put("defaultDays", IpBan.DEFAULT_DAYS)
                        .put("yourAddress", ClientIp.of(request)));
            });
        }));
    }

    @Get("/admin/ip-bans/:id/events")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void events(final HttpServerRequest request) {
        withSuperAdmin(request, user -> mongo.find(IpBan.EVENTS_COLLECTION,
                new JsonObject().put("banId", request.params().get("id")),
                new JsonObject().put("date", -1), null, 0, 200, 200,
                res -> renderJson(request, new JsonObject().put("events",
                        res.body().getJsonArray("results", new JsonArray())))));
    }

    /** Ce qu'un bannissement toucherait : comptes vus depuis l'adresse sur 30 jours. */
    @Get("/admin/ip-bans/impact")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void preview(final HttpServerRequest request) {
        withSuperAdmin(request, user -> {
            final String address = trimmed(request.params().get("address"));
            final String invalid = IpBan.invalidAddress(address);
            if (invalid != null) {
                renderJson(request, new JsonObject().put("error", invalid), 400);
                return;
            }
            impact(address).onComplete(ar -> {
                if (ar.failed()) {
                    renderError(request);
                    return;
                }
                renderJson(request, ar.result().put("ownAddress", IpBan.covers(probe(address), ClientIp.of(request), null, 0L)));
            });
        });
    }

    // ───────────────────────────── Écriture ─────────────────────────────

    @Post("/admin/ip-bans")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void create(final HttpServerRequest request) {
        withSuperAdmin(request, user -> RequestUtils.bodyToJson(request, body -> {
            final String address = trimmed(body.getString("address"));
            final String invalid = IpBan.invalidAddress(address);
            final String publicReason = trimmed(body.getString("publicReason"));
            final String internalReason = trimmed(body.getString("internalReason"));
            final long now = System.currentTimeMillis();
            final Long endsAt = IpBan.endsAt(now, body.getInteger("days"));
            final String error = invalid != null ? invalid
                    : endsAt == null ? "Durée entre 1 et " + IpBan.MAX_DAYS + " jours."
                    : publicReason == null || publicReason.length() > MAX_PUBLIC
                        ? "Indiquez le motif communiqué à la personne (" + MAX_PUBLIC + " caractères au plus)."
                    : internalReason != null && internalReason.length() > MAX_INTERNAL
                        ? "Le motif interne est limité à " + MAX_INTERNAL + " caractères."
                    : IpBan.covers(probe(address), ClientIp.of(request), null, 0L)
                        ? "C’est votre propre adresse : vous ne pouvez pas la bannir." : null;
            if (error != null) {
                renderJson(request, new JsonObject().put("error", error), 400);
                return;
            }
            mongo.findOne(IpBan.COLLECTION, new JsonObject().put("address", address).put("status", IpBan.ACTIVE)
                    .put("endsAt", new JsonObject().put("$gt", now)), existing -> {
                if (existing.body().getJsonObject("result") != null) {
                    renderJson(request, new JsonObject().put("error", "Cette adresse est déjà bannie."), 409);
                    return;
                }
                impact(address).onComplete(ar -> {
                    final JsonObject impact = ar.succeeded() ? ar.result() : new JsonObject().put("unknown", true);
                    final boolean wide = !ar.succeeded() || impact.getInteger("userCount", 0) > CONFIRM_ACCOUNTS
                            || impact.getInteger("students", 0) > 0;
                    if (wide && !Boolean.TRUE.equals(body.getBoolean("confirm"))) {
                        renderJson(request, new JsonObject().put("error", "confirm").put("impact", impact), 409);
                        return;
                    }
                    final String id = UUID.randomUUID().toString();
                    final JsonObject ban = new JsonObject().put("_id", id).put("reference", reference())
                            .put("address", address).put("status", IpBan.ACTIVE)
                            .put("publicReason", publicReason).put("internalReason", internalReason)
                            .put("createdAt", now).put("endsAt", endsAt)
                            .put("createdBy", new JsonObject().put("id", user.getUserId()).put("name", user.getUsername()))
                            .put("exemptUserIds", new JsonArray())
                            .put("impact", new JsonObject().put("userCount", impact.getInteger("userCount", 0))
                                    .put("students", impact.getInteger("students", 0)));
                    mongo.save(IpBan.COLLECTION, ban, saved -> {
                        if (!"ok".equals(saved.body().getString("status"))) {
                            renderError(request);
                            return;
                        }
                        changed(id, "CREATED", user, new JsonObject().put("address", address)
                                .put("endsAt", endsAt).put("confirmed", wide));
                        log.info("IP ban " + id + " on " + address + " by " + user.getUserId());
                        closeSessions(ban).onComplete(closed -> renderJson(request, ban.copy()
                                .put("closedSessions", closed.succeeded() ? closed.result() : 0), 201));
                    });
                });
            });
        }));
    }

    @Post("/admin/ip-bans/:id/lift")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void lift(final HttpServerRequest request) {
        withSuperAdmin(request, user -> RequestUtils.bodyToJson(request, body -> {
            final String id = request.params().get("id");
            final String reason = trimmed(body.getString("reason"));
            mongo.update(IpBan.COLLECTION, new JsonObject().put("_id", id).put("status", IpBan.ACTIVE),
                    new JsonObject().put("$set", new JsonObject().put("status", IpBan.LIFTED)
                            .put("liftedAt", System.currentTimeMillis()).put("liftReason", reason)
                            .put("liftedBy", new JsonObject().put("id", user.getUserId()).put("name", user.getUsername()))),
                    res -> {
                        if (res.body().getInteger("number", 0) == 0) {
                            notFound(request);
                            return;
                        }
                        changed(id, "LIFTED", user, new JsonObject().put("reason", reason));
                        renderJson(request, new JsonObject().put("status", IpBan.LIFTED));
                    });
        }));
    }

    /** Laisse passer un compte précis : adresse partagée (établissement, famille, opérateur). */
    @Post("/admin/ip-bans/:id/exempt")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void exempt(final HttpServerRequest request) {
        withSuperAdmin(request, user -> RequestUtils.bodyToJson(request, body -> {
            final String id = request.params().get("id");
            final String userId = trimmed(body.getString("userId"));
            if (userId == null || !userId.matches("[A-Za-z0-9-]{1,64}")) {
                badRequest(request);
                return;
            }
            mongo.update(IpBan.COLLECTION, new JsonObject().put("_id", id),
                    new JsonObject().put("$addToSet", new JsonObject().put("exemptUserIds", userId)), res -> {
                        if (res.body().getInteger("number", 0) == 0) {
                            notFound(request);
                            return;
                        }
                        changed(id, "EXEMPTED", user, new JsonObject().put("userId", userId));
                        renderJson(request, new JsonObject().put("exempted", userId));
                    });
        }));
    }

    // ───────────────────────────── Accès suspendu (public, à jeton) ─────────────────────────────

    private static final int MAX_APPEAL = 2000;
    private static final int MIN_APPEAL = 10;

    @Get("/acces-suspendu")
    public void suspendedPage(final HttpServerRequest request) {
        request.response().putHeader("Referrer-Policy", "no-referrer").putHeader("X-Robots-Tag", "noindex")
                .putHeader("Cache-Control", "no-store");
        renderView(request, new JsonObject(), "acces-suspendu.html", null);
    }

    /** Ce que la page affiche : jamais le motif interne, ni les autres comptes, ni l'adresse. */
    @Post("/acces-suspendu/etat")
    public void suspendedState(final HttpServerRequest request) {
        withSuspension(request, (token, ban, body) -> mongo.findOne(IpBanSuspension.APPEALS,
                new JsonObject().put("banId", ban.getString("_id")).put("userId", token.getString("userId")), res -> {
            final JsonObject appeal = res.body().getJsonObject("result");
            final JsonObject state = new JsonObject().put("reference", ban.getString("reference"))
                    .put("publicReason", ban.getString("publicReason")).put("endsAt", ban.getLong("endsAt"))
                    .put("lifted", !IpBan.ACTIVE.equals(ban.getString("status")) || ban.getLong("endsAt", 0L) <= System.currentTimeMillis());
            if (appeal != null) {
                state.put("appeal", new JsonObject().put("status", appeal.getString("status"))
                        .put("message", appeal.getString("message")).put("createdAt", appeal.getLong("createdAt"))
                        .put("answer", appeal.getString("answer")).put("decision", appeal.getString("decision"))
                        .put("answeredAt", appeal.getLong("answeredAt")));
            }
            renderJson(request, state);
        }));
    }

    @Post("/acces-suspendu/demande")
    public void appeal(final HttpServerRequest request) {
        withSuspension(request, (token, ban, body) -> {
            final String message = trimmed(body.getString("message"));
            if (message == null || message.length() < MIN_APPEAL || message.length() > MAX_APPEAL) {
                renderJson(request, new JsonObject().put("error",
                        "Votre message doit compter entre " + MIN_APPEAL + " et " + MAX_APPEAL + " caractères."), 400);
                return;
            }
            final String id = UUID.randomUUID().toString();
            // Une seule demande par compte et par bannissement : _id composé, l'insertion refuse le doublon.
            final JsonObject appeal = new JsonObject().put("_id", ban.getString("_id") + ":" + token.getString("userId"))
                    .put("appealId", id).put("banId", ban.getString("_id")).put("reference", ban.getString("reference"))
                    .put("userId", token.getString("userId")).put("login", token.getString("login"))
                    .put("message", message).put("status", "OPEN").put("createdAt", System.currentTimeMillis());
            mongo.insert(IpBanSuspension.APPEALS, appeal, res -> {
                if (!"ok".equals(res.body().getString("status"))) {
                    renderJson(request, new JsonObject().put("error", "Vous avez déjà envoyé une demande."), 409);
                    return;
                }
                mongo.save(IpBan.EVENTS_COLLECTION, new JsonObject().put("type", "APPEALED")
                        .put("banId", ban.getString("_id")).put("userId", token.getString("userId"))
                        .put("date", MongoDb.now()));
                renderJson(request, new JsonObject().put("status", "OPEN"), 201);
            });
        });
    }

    private interface SuspensionHandler {
        void handle(JsonObject token, JsonObject ban, JsonObject body);
    }

    private void withSuspension(final HttpServerRequest request, final SuspensionHandler handler) {
        request.response().putHeader("Cache-Control", "no-store");
        RequestUtils.bodyToJson(request, body -> IpBanSuspension.resolve(body.getString("t")).onComplete(t -> {
            if (t.failed() || t.result() == null) {
                renderJson(request, new JsonObject().put("error",
                        "Ce lien n’est plus valable. Reconnectez-vous pour en obtenir un nouveau."), 400);
                return;
            }
            mongo.findOne(IpBan.COLLECTION, new JsonObject().put("_id", t.result().getString("banId")), res -> {
                final JsonObject ban = res.body().getJsonObject("result");
                if (ban == null) {
                    renderJson(request, new JsonObject().put("error", "Ce lien n’est plus valable."), 400);
                    return;
                }
                handler.handle(t.result(), ban, body);
            });
        }));
    }

    // ───────────────────────────── Demandes (administration) ─────────────────────────────

    @Get("/admin/ip-bans/appeals")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void appeals(final HttpServerRequest request) {
        withSuperAdmin(request, user -> mongo.find(IpBanSuspension.APPEALS, new JsonObject(),
                new JsonObject().put("createdAt", -1), null, 0, 200, 200,
                res -> renderJson(request, new JsonObject().put("appeals",
                        res.body().getJsonArray("results", new JsonArray())))));
    }

    /** Réponse à une demande : maintenir, exempter ce compte (adresse partagée) ou lever. */
    @Post("/admin/ip-bans/appeals/:banId/:userId/answer")
    @SecuredAction(value = "", type = ActionType.AUTHENTICATED)
    public void answer(final HttpServerRequest request) {
        withSuperAdmin(request, user -> RequestUtils.bodyToJson(request, body -> {
            final String banId = request.params().get("banId");
            final String userId = request.params().get("userId");
            final String answer = trimmed(body.getString("answer"));
            final String decision = body.getString("decision");
            if (answer == null || answer.length() > MAX_APPEAL
                    || !("KEEP".equals(decision) || "EXEMPT".equals(decision) || "LIFT".equals(decision))) {
                renderJson(request, new JsonObject().put("error", "Indiquez une réponse et une décision."), 400);
                return;
            }
            final long now = System.currentTimeMillis();
            mongo.update(IpBanSuspension.APPEALS, new JsonObject().put("_id", banId + ":" + userId).put("status", "OPEN"),
                    new JsonObject().put("$set", new JsonObject().put("status", "ANSWERED").put("answer", answer)
                            .put("decision", decision).put("answeredAt", now)
                            .put("answeredBy", new JsonObject().put("id", user.getUserId()).put("name", user.getUsername()))),
                    res -> {
                        if (res.body().getInteger("number", 0) == 0) {
                            renderJson(request, new JsonObject().put("error", "Demande introuvable ou déjà traitée."), 409);
                            return;
                        }
                        final JsonObject update = "EXEMPT".equals(decision)
                                ? new JsonObject().put("$addToSet", new JsonObject().put("exemptUserIds", userId))
                                : "LIFT".equals(decision)
                                ? new JsonObject().put("$set", new JsonObject().put("status", IpBan.LIFTED).put("liftedAt", now)
                                        .put("liftReason", "Demande d’explication").put("liftedBy",
                                                new JsonObject().put("id", user.getUserId()).put("name", user.getUsername())))
                                : null;
                        final io.vertx.core.Handler<Void> done = v -> {
                            changed(banId, "ANSWERED", user, new JsonObject().put("userId", userId).put("decision", decision));
                            renderJson(request, new JsonObject().put("status", "ANSWERED").put("decision", decision));
                        };
                        if (update == null) {
                            done.handle(null);
                        } else {
                            mongo.update(IpBan.COLLECTION, new JsonObject().put("_id", banId), update, u -> done.handle(null));
                        }
                    });
        }));
    }

    // ───────────────────────────── Interne ─────────────────────────────

    /** Bannissement fictif, actif, pour tester si une adresse tombe dans {@code address}. */
    private static JsonObject probe(final String address) {
        return new JsonObject().put("address", address).put("status", IpBan.ACTIVE).put("endsAt", Long.MAX_VALUE);
    }

    private Future<JsonObject> impact(final String address) {
        final Promise<JsonObject> promise = Promise.promise();
        final JsonObject match = new JsonObject().put("event-type", "LOGIN")
                .put("date", new JsonObject().put("$gte", System.currentTimeMillis() - IMPACT_DAYS * 86_400_000L))
                .put("ip", new JsonObject().put("$regex", IpBan.coarsePattern(address)));
        final JsonArray pipeline = new JsonArray()
                .add(new JsonObject().put("$match", match))
                .add(new JsonObject().put("$group", new JsonObject().put("_id", "$ip")
                        .put("count", new JsonObject().put("$sum", 1))
                        .put("users", new JsonObject().put("$addToSet", "$userId"))
                        .put("last", new JsonObject().put("$max", "$date"))))
                .add(new JsonObject().put("$limit", 5000));
        mongo.command(new JsonObject().put("aggregate", EVENTS).put("allowDiskUse", true).put("pipeline", pipeline)
                .put("cursor", new JsonObject().put("batchSize", 5000)).encode(),
                new DeliveryOptions().setSendTimeout(60_000L), res -> {
            if (!"ok".equals(res.body().getString("status"))) {
                log.error("IP ban impact aggregation failed : " + res.body().encode());
                promise.fail("aggregation");
                return;
            }
            final JsonObject ban = probe(address);
            final Set<String> users = new HashSet<>();
            int logins = 0;
            final JsonArray ips = new JsonArray();
            for (Object o : res.body().getJsonObject("result", new JsonObject())
                    .getJsonObject("cursor", new JsonObject()).getJsonArray("firstBatch", new JsonArray())) {
                final JsonObject row = (JsonObject) o;
                final String ip = ClientIp.lastHop(row.getString("_id"));
                if (!IpBan.covers(ban, ip, null, 0L)) {
                    continue;
                }
                logins += row.getInteger("count", 0);
                ips.add(ip);
                for (Object u : row.getJsonArray("users", new JsonArray())) {
                    if (u instanceof String) {
                        users.add((String) u);
                    }
                }
            }
            final int loginCount = logins;
            final List<String> ids = new ArrayList<>(users);
            final JsonObject result = new JsonObject().put("days", IMPACT_DAYS).put("logins", loginCount)
                    .put("ips", ips).put("userCount", ids.size());
            if (ids.isEmpty()) {
                promise.complete(result.put("students", 0).put("accounts", new JsonArray()));
                return;
            }
            Neo4j.getInstance().execute("MATCH (u:User) WHERE u.id IN $ids RETURN u.id AS id, "
                    + "u.displayName AS displayName, u.login AS login, u.profiles AS profiles",
                    new JsonObject().put("ids", new JsonArray(ids)), neo -> {
                final JsonArray rows = "ok".equals(neo.body().getString("status"))
                        ? neo.body().getJsonArray("result", new JsonArray()) : new JsonArray();
                int students = 0;
                final JsonArray accounts = new JsonArray();
                for (Object o : rows) {
                    final JsonObject row = (JsonObject) o;
                    final JsonArray profiles = row.getJsonArray("profiles", new JsonArray());
                    if (profiles.contains("Student")) {
                        students++;
                    }
                    if (accounts.size() < SHOWN_ACCOUNTS) {
                        accounts.add(new JsonObject().put("id", row.getString("id"))
                                .put("displayName", row.getString("displayName")).put("login", row.getString("login"))
                                .put("profile", profiles.isEmpty() ? null : profiles.getString(0)));
                    }
                }
                promise.complete(result.put("students", students).put("accounts", accounts));
            });
        });
        return promise.future();
    }

    /** Ferme les sessions ouvertes depuis l'adresse bannie (comptes exemptés exclus). */
    private Future<Integer> closeSessions(final JsonObject ban) {
        final Promise<Integer> promise = Promise.promise();
        mongo.find(SESSIONS, new JsonObject().put("ip", new JsonObject()
                .put("$regex", IpBan.coarsePattern(ban.getString("address")))), res -> {
            int closed = 0;
            for (Object o : res.body().getJsonArray("results", new JsonArray())) {
                final JsonObject session = (JsonObject) o;
                if (IpBan.covers(ban, ClientIp.lastHop(session.getString("ip")), session.getString("userId"),
                        System.currentTimeMillis())) {
                    UserUtils.deleteSessionPermanently(eb, session.getString("_id"), done -> { });
                    closed++;
                }
            }
            promise.complete(closed);
        });
        return promise.future();
    }

    /** Référence courte à communiquer : lisible au téléphone, sans 0/O ni 1/I. */
    private String reference() {
        final StringBuilder sb = new StringBuilder("B-");
        for (int i = 0; i < 6; i++) {
            sb.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        }
        return sb.toString();
    }

    private static String trimmed(final String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }
}
