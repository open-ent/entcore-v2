package org.entcore.auth.security;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class InternalSecretTest {

    private static final String SECRET = "k3Y-partagee-entre-socle-et-dashboard-0123456789";

    @Test
    public void accepteLeBonSecret() {
        assertTrue(InternalSecret.matches(SECRET, SECRET));
    }

    @Test
    public void refuseUnAutreSecret() {
        assertFalse(InternalSecret.matches(SECRET + "x", SECRET));
        assertFalse(InternalSecret.matches(SECRET.substring(1), SECRET));
        assertFalse(InternalSecret.matches("", SECRET));
        assertFalse(InternalSecret.matches(null, SECRET));
    }

    @Test
    public void sansSecretConfigureLaRouteEstFermee() {
        assertFalse(InternalSecret.configured(null));
        assertFalse(InternalSecret.configured(""));
        assertFalse(InternalSecret.matches("", ""));
        assertFalse(InternalSecret.matches(null, null));
    }

    @Test
    public void unSecretTropCourtEquivautAAucun() {
        assertFalse(InternalSecret.configured("court"));
        assertFalse(InternalSecret.matches("court", "court"));
    }
}
