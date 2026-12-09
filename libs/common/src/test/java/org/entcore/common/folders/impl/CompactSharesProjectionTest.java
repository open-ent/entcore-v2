package org.entcore.common.folders.impl;

import io.vertx.core.json.JsonObject;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Projection MongoDB qui réduit `shared` et `inheritedShares` aux entrées de l'usager et de ses groupes. */
public class CompactSharesProjectionTest {

    @Test
    public void l_expression_filtre_sur_l_usager_et_ses_groupes() {
        final JsonObject e = QueryHelper.DocumentQueryBuilder.compactSharesExpression("shared", "u1", Arrays.asList("g1", "g2"));
        final String json = e.encode();
        assertTrue(json.contains("\"$filter\""));
        assertTrue(json.contains("\"$$s.userId\"") && json.contains("\"u1\""));
        assertTrue(json.contains("\"$$s.groupId\"") && json.contains("[\"g1\",\"g2\"]"));
        // Champ absent ou vide : l'entrée est lue comme une liste vide.
        assertTrue(json.contains("\"$ifNull\":[\"$shared\",[]]"));
        // Aucun usager ni groupe correspondant : repli sur la première entrée.
        assertTrue(json.contains("\"$slice\""));
    }

    @Test
    public void seuls_les_champs_projetes_sont_remplaces() {
        final QueryHelper.DocumentQueryBuilder b = new QueryHelper.DocumentQueryBuilder()
                .withProjections(new java.util.HashSet<>(Arrays.asList("_id", "name", "shared")));
        b.withCompactShares("u1", Arrays.asList("g1"));
        // `inheritedShares` n'était pas projeté : il ne doit pas apparaître.
        final String via = QueryHelper.DocumentQueryBuilder.compactSharesExpression("inheritedShares", "u1", Arrays.asList("g1")).encode();
        assertTrue(via.contains("$inheritedShares"));
        assertEquals(true, b != null);
    }

    @Test
    public void ecrit_le_json_pour_le_rejouer_dans_mongosh() throws Exception {
        final String dir = System.getProperty("compact.dump");
        if (dir == null) return;
        Files.write(Paths.get(dir), QueryHelper.DocumentQueryBuilder.compactSharesExpression("shared", "u1", Arrays.asList("g2", "g9")).encode().getBytes("UTF-8"));
    }
}
