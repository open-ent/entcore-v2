package org.entcore.auth.services;

import fr.wseduc.mongodb.MongoDb;
import fr.wseduc.webutils.http.Renders;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Habillage des e-mails transactionnels du module {@code auth} (code de vérification, second
 * facteur…) : logo, couleur d'accent, nom et signature.
 *
 * <p>Trois niveaux se superposent, du plus général au plus particulier :</p>
 * <ol>
 *   <li>les valeurs par défaut de la plateforme ({@link #defaults()}) ;</li>
 *   <li>le document Mongo {@code email_templates/<id>}, que le super-administrateur règle pour
 *       toute la plateforme (même collection que l'alerte de nouvel appareil) ;</li>
 *   <li>le branding de l'établissement de la personne ({@code get-user-branding} sur
 *       {@code entcore.directory}) : logo et couleur d'accent propres, et signature au nom de
 *       l'établissement. Un établissement sans identité propre garde les niveaux précédents.</li>
 * </ol>
 *
 * <p>L'habillage est un décor posé sur un message qui doit partir : toute panne de lecture
 * (Mongo, annuaire) retombe sur le niveau du dessous, jamais sur un échec d'envoi.</p>
 */
public final class MailBranding {

    private static final String DIRECTORY_ADDRESS = "entcore.directory";
    private static final String EMAIL_TEMPLATES_COLLECTION = "email_templates";
    /** Logo commun des e-mails, celui du thème cadré par l'annuaire (cf. portal-mui). */
    private static final String COMMON_EMAIL_LOGO_PATH = "/directory/massmail/logo";

    private MailBranding() {}

    /** Valeurs par défaut, alignées sur celles de l'alerte de nouvel appareil. */
    static JsonObject defaults() {
        return new JsonObject()
                .put("brandName", "ENT Scolaire")
                .put("accentColor", "#2160d8")
                .put("logoUrl", "")
                .put("logoSource", "")
                .put("signature", "")
                .put("footerNote", "Ce message est généré automatiquement, merci de ne pas y répondre.");
    }

    /**
     * Paramètres de gabarit à fusionner dans ceux de l'e-mail : {@code logoUrl}, {@code logoFramed},
     * {@code accentColor}, {@code brandName}, {@code signature}, {@code footerNote}, {@code hasFooter}.
     *
     * @param templateId identifiant du document {@code email_templates} (ex. {@code mfa})
     * @param userId     destinataire, pour retrouver le branding de son établissement ; peut être nul
     */
    public static Future<JsonObject> resolve(final EventBus eb, final HttpServerRequest request,
                                             final String templateId, final String userId) {
        return loadPlatformTemplate(templateId).compose(tpl ->
            loadStructureBranding(eb, userId).map(branding -> compose(request, tpl, branding)));
    }

    static JsonObject compose(final HttpServerRequest request, final JsonObject tpl, final JsonObject branding) {
        final String origin = Renders.getScheme(request) + "://" + Renders.getHost(request);
        final String structureLogoId = branding.getString("logo");
        final String structureId = branding.getString("structureId");
        final String platformLogo = tpl.getString("logoUrl", "");
        final String source = tpl.getString("logoSource", "");
        final boolean platformCustomLogo = !platformLogo.isEmpty() && ("url".equals(source) || source.isEmpty());

        final String logoUrl;
        final boolean framed;
        if (structureLogoId != null && structureId != null) {
            // Route publique de l'annuaire, qui relit le logo sur la structure et le cadre en 2,5:1.
            // Pas /workspace/document/<id> : la messagerie du destinataire n'a pas de session, elle
            // serait renvoyée vers la page de connexion et afficherait une image cassée.
            logoUrl = origin + COMMON_EMAIL_LOGO_PATH + "?structure=" + urlEncode(structureId)
                    + "&v=" + urlEncode(structureLogoId);
            framed = true;
        } else if (platformCustomLogo) {
            logoUrl = platformLogo;
            framed = false;
        } else {
            logoUrl = origin + COMMON_EMAIL_LOGO_PATH;
            framed = true;
        }

        final String accent = firstColor(branding.getString("accentColor"), branding.getString("primaryColor"),
                tpl.getString("accentColor"));

        final boolean hasStructureIdentity = structureLogoId != null || branding.containsKey("primaryColor")
                || branding.containsKey("accentColor");
        final String structureName = branding.getString("structureName", "");
        final String brandName = tpl.getString("brandName");
        String signature = tpl.getString("signature", "");
        if (signature.isEmpty()) {
            signature = (hasStructureIdentity && !structureName.isEmpty()) ? structureName : "L'équipe " + brandName;
        }
        final String footerNote = tpl.getString("footerNote", "");

        return new JsonObject()
                .put("logoUrl", logoUrl)
                .put("logoFramed", framed)
                .put("brandName", hasStructureIdentity && !structureName.isEmpty() ? structureName : brandName)
                .put("accentColor", accent)
                .put("signature", signature)
                .put("footerNote", footerNote)
                .put("hasFooter", !footerNote.isEmpty());
    }

    /** Première valeur qui est une couleur CSS hexadécimale sûre ; injectée dans un attribut {@code style}. */
    static String firstColor(final String... candidates) {
        for (String c : candidates) {
            if (c != null && c.matches("#[0-9a-fA-F]{3}|#[0-9a-fA-F]{6}")) {
                return c;
            }
        }
        return "#2160d8";
    }

    private static String urlEncode(final String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static Future<JsonObject> loadPlatformTemplate(final String templateId) {
        final Promise<JsonObject> promise = Promise.promise();
        final JsonObject merged = defaults();
        try {
            MongoDb.getInstance().findOne(EMAIL_TEMPLATES_COLLECTION, new JsonObject().put("_id", templateId), res -> {
                final JsonObject stored = "ok".equals(res.body().getString("status"))
                        ? res.body().getJsonObject("result") : null;
                if (stored != null) {
                    for (String k : merged.fieldNames().toArray(new String[0])) {
                        final Object v = stored.getValue(k);
                        if (v instanceof String) {
                            merged.put(k, v);
                        }
                    }
                }
                promise.complete(merged);
            });
        } catch (RuntimeException e) {
            promise.complete(merged);
        }
        return promise.future();
    }

    private static Future<JsonObject> loadStructureBranding(final EventBus eb, final String userId) {
        if (eb == null || userId == null || userId.isEmpty()) {
            return Future.succeededFuture(new JsonObject());
        }
        final Promise<JsonObject> promise = Promise.promise();
        eb.request(DIRECTORY_ADDRESS, new JsonObject().put("action", "get-user-branding").put("userId", userId), ar -> {
            final Object body = ar.succeeded() ? ar.result().body() : null;
            promise.complete(body instanceof JsonObject ? (JsonObject) body : new JsonObject());
        });
        return promise.future();
    }
}
