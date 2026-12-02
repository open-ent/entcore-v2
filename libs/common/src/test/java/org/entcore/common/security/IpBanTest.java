package org.entcore.common.security;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class IpBanTest {

    private static final long NOW = 1_800_000_000_000L;

    private static JsonObject ban(String address) {
        return new JsonObject().put("address", address).put("status", IpBan.ACTIVE).put("endsAt", NOW + 1000);
    }

    @Test
    public void adressesEtPlagesAdmises() {
        assertNull(IpBan.invalidAddress("203.0.113.7"));
        assertNull(IpBan.invalidAddress("203.0.113.0/24"));
        assertNull(IpBan.invalidAddress("2001:db8::1"));
        assertNull(IpBan.invalidAddress("2001:db8::/64"));
    }

    @Test
    public void plagesTropLarges() {
        assertNotNull(IpBan.invalidAddress("203.0.112.0/23"));
        assertNotNull(IpBan.invalidAddress("0.0.0.0/0"));
        assertNotNull(IpBan.invalidAddress("2001:db8::/48"));
    }

    @Test
    public void adressesDeLaPlateformeOuPartagees() {
        for (String a : new String[] {"10.0.0.1", "192.168.1.0/24", "172.16.5.4", "127.0.0.1", "::1",
                "100.64.1.2", "fd00::1", "169.254.1.1", "0.0.0.0"}) {
            assertNotNull(a, IpBan.invalidAddress(a));
        }
    }

    @Test
    public void saisiesInvalidesSansResolutionDeNom() {
        for (String a : new String[] {"", "  ", "cafe", "beef/24", "exemple.fr", "203.0.113.7/24/8", "203.0.113.300", "1.2.3"}) {
            assertNotNull(a, IpBan.invalidAddress(a));
        }
        assertNotNull(IpBan.invalidAddress(null));
    }

    @Test
    public void duree() {
        assertEquals(Long.valueOf(NOW + 7 * 86_400_000L), IpBan.endsAt(NOW, null));
        assertEquals(Long.valueOf(NOW + 90 * 86_400_000L), IpBan.endsAt(NOW, 90));
        assertNull(IpBan.endsAt(NOW, 0));
        assertNull(IpBan.endsAt(NOW, 91));
    }

    @Test
    public void portee() {
        assertTrue(IpBan.covers(ban("203.0.113.0/24"), "203.0.113.9", "u", NOW));
        assertTrue(IpBan.covers(ban("203.0.113.7"), "203.0.113.7", null, NOW));
        assertFalse(IpBan.covers(ban("203.0.113.7"), "203.0.113.8", "u", NOW));
        assertTrue(IpBan.covers(ban("2001:db8::/64"), "2001:db8::42", "u", NOW));
    }

    @Test
    public void exemptionsFinEtLevee() {
        final JsonObject b = ban("203.0.113.0/24").put("exemptUserIds", new JsonArray().add("u"));
        assertFalse(IpBan.covers(b, "203.0.113.9", "u", NOW));
        assertTrue(IpBan.covers(b, "203.0.113.9", "v", NOW));
        assertFalse(IpBan.covers(ban("203.0.113.7").put("endsAt", NOW), "203.0.113.7", "u", NOW));
        assertFalse(IpBan.covers(ban("203.0.113.7").put("status", IpBan.LIFTED), "203.0.113.7", "u", NOW));
        assertFalse(IpBan.covers(null, "203.0.113.7", "u", NOW));
    }

    @Test
    public void motifDeRecherche() {
        final java.util.regex.Pattern single = java.util.regex.Pattern.compile(IpBan.coarsePattern("203.0.113.7"));
        assertTrue(single.matcher("203.0.113.7").find());
        assertTrue(single.matcher("198.51.100.1, 203.0.113.7").find());
        assertFalse(single.matcher("203.0.113.70").find());
        assertFalse(single.matcher("203.0.113.7, 198.51.100.1").find());
        final java.util.regex.Pattern range = java.util.regex.Pattern.compile(IpBan.coarsePattern("203.0.113.0/24"));
        assertTrue(range.matcher("203.0.113.254").find());
        assertFalse(range.matcher("203.0.114.1").find());
        assertTrue(java.util.regex.Pattern.compile(IpBan.coarsePattern("2001:db8::/64")).matcher("2001:db8::42").find());
    }

    @Test
    public void uneAdresseInterneNEstJamaisConcernee() {
        assertFalse(IpBan.covers(ban("203.0.113.7"), "10.0.0.1", "u", NOW));
        assertFalse(IpBan.covers(ban("203.0.113.7"), "inconnue", "u", NOW));
    }
}
