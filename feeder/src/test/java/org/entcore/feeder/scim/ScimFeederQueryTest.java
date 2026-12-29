package org.entcore.feeder.scim;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Texte de la requête de retrait des membres, sans base de données. */
public class ScimFeederQueryTest {

    @Test
    public void removeMembersNeverAddsAnAggregationInTheSameStep() {
        // Régression du 29/12/2026 : ArcadeDB refuse « direct + collect(r) » (AmbiguousAggregationExpression).
        for (boolean onlyGivenUsers : new boolean[] {true, false}) {
            final String q = ScimFeeder.removeMembersQuery(onlyGivenUsers);
            assertFalse(q, q.contains("+ collect("));
            assertTrue(q, q.contains("WITH direct + viaClass AS rels"));
        }
    }

    @Test
    public void removeMembersFiltersBothMembershipKinds() {
        // Avec une liste d'utilisateurs, le filtre porte sur l'adhésion directe ET sur celle de la classe.
        assertEquals(3, ScimFeeder.removeMembersQuery(true).split("u\\.id IN \\$users", -1).length);
        assertFalse(ScimFeeder.removeMembersQuery(false).contains("$users"));
    }
}
