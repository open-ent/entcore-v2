package org.entcore.workspace.controllers;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

/** Réduction des listes de partage (une entrée par groupe) avant l'envoi de « Documents partagés ». */
public class WorkspaceCompactPartagesTest {

    private static JsonArray groupes(final String... ids) {
        final JsonArray a = new JsonArray();
        for (final String id : ids) a.add(new JsonObject().put("groupId", id).put("x|getDocument", true));
        return a;
    }

    @Test
    public void garde_seulement_les_entrees_de_l_usager_et_de_ses_groupes() {
        final JsonObject doc = new JsonObject().put("shared", groupes("g1", "g2", "g3", "g4"))
                .put("inheritedShares", groupes("g9", "g2"));
        final JsonArray liste = new JsonArray().add(doc);
        WorkspaceController.compacterPartages(liste, "u1", Arrays.asList("g2"));
        assertEquals(1, doc.getJsonArray("shared").size());
        assertEquals("g2", doc.getJsonArray("shared").getJsonObject(0).getString("groupId"));
        assertEquals(1, doc.getJsonArray("inheritedShares").size());
    }

    @Test
    public void garde_l_entree_de_l_usager_par_son_identifiant() {
        final JsonArray s = groupes("g1", "g2");
        s.add(new JsonObject().put("userId", "u1").put("x|getDocument", true));
        final JsonObject doc = new JsonObject().put("shared", s);
        WorkspaceController.compacterPartages(new JsonArray().add(doc), "u1", Collections.<String>emptyList());
        assertEquals(1, doc.getJsonArray("shared").size());
        assertEquals("u1", doc.getJsonArray("shared").getJsonObject(0).getString("userId"));
    }

    @Test
    public void document_partage_sans_entree_pour_l_usager_reste_partage() {
        final JsonObject doc = new JsonObject().put("shared", groupes("g1", "g2", "g3"));
        WorkspaceController.compacterPartages(new JsonArray().add(doc), "u1", Collections.<String>emptyList());
        assertEquals(1, doc.getJsonArray("shared").size());
    }

    @Test
    public void listes_absentes_ou_courtes_inchangees() {
        final JsonObject doc = new JsonObject().put("shared", groupes("g1"));
        final JsonObject sans = new JsonObject().put("name", "a");
        WorkspaceController.compacterPartages(new JsonArray().add(doc).add(sans), "u1", Collections.<String>emptyList());
        assertEquals(1, doc.getJsonArray("shared").size());
        assertEquals(false, sans.containsKey("shared"));
    }
}
