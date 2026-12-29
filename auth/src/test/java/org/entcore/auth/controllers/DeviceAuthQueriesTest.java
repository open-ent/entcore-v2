package org.entcore.auth.controllers;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Les requêtes au graphe doivent nommer leurs paramètres « $id » : ArcadeDB refuse « {id} »
 * (Deprecated syntax: legacy parameter), et l'appelant ne voit qu'un résultat vide.
 */
public class DeviceAuthQueriesTest {

    @Test
    public void lesParametresUtilisentLaFormeAccepteeParArcadeDb() {
        final String[] requetes = { DeviceAuthController.CLEAR_DEVICE_MFA_QUERY,
                DeviceAuthController.USER_STRUCTURES_QUERY, DeviceAuthController.PROJECT_DEVICE_MFA_QUERY };
        for (final String requete : requetes) {
            assertFalse(requete, requete.matches("(?s).*\\{\\s*\\w+\\s*}.*"));
            assertTrue(requete, requete.contains("$"));
        }
    }
}
