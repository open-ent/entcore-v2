package org.entcore.auth.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.entcore.common.http.request.JsonHttpServerRequest;
import org.junit.Test;

import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonObject;

public class MailBrandingTest {

    private static final HttpServerRequest REQUEST = new JsonHttpServerRequest(new JsonObject()
            .put("headers", new JsonObject().put("Host", "www.ent-scolaire.fr")));

    private static final String STRUCTURE_ID = "4b1e6f2a-0c3d-4e5f-8a9b-1c2d3e4f5a6b";
    private static final String LOGO_ID = "9f8e7d6c-5b4a-4321-8fed-cba987654321";

    @Test
    public void structureLogoGoesThroughThePublicDirectoryRoute() {
        final JsonObject branding = new JsonObject()
                .put("structureId", STRUCTURE_ID)
                .put("structureName", "Collège du Viaduc")
                .put("logo", LOGO_ID);

        final JsonObject out = MailBranding.compose(REQUEST, MailBranding.defaults(), branding);

        final String logoUrl = out.getString("logoUrl");
        // Le webmail du destinataire n'a pas de session : /workspace/document le renverrait vers la connexion.
        assertFalse(logoUrl, logoUrl.contains("/workspace/document/"));
        assertTrue(logoUrl, logoUrl.endsWith("://www.ent-scolaire.fr/directory/massmail/logo?structure="
                + STRUCTURE_ID + "&v=" + LOGO_ID));
        // La route publique cadre le logo en 2,5:1.
        assertTrue(out.getBoolean("logoFramed"));
        assertEquals("Collège du Viaduc", out.getString("brandName"));
        assertEquals("Collège du Viaduc", out.getString("signature"));
    }

    @Test
    public void withoutStructureIdentityTheCommonLogoAndBrandAreUsed() {
        final JsonObject out = MailBranding.compose(REQUEST, MailBranding.defaults(),
                new JsonObject().put("structureId", STRUCTURE_ID).put("structureName", "Collège du Viaduc"));

        assertTrue(out.getString("logoUrl").endsWith("://www.ent-scolaire.fr/directory/massmail/logo"));
        assertTrue(out.getBoolean("logoFramed"));
        assertEquals("ENT Scolaire", out.getString("brandName"));
        assertEquals("L'équipe ENT Scolaire", out.getString("signature"));
        assertEquals("#2160d8", out.getString("accentColor"));
    }
}
