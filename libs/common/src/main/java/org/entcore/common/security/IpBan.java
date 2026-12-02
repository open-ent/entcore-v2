package org.entcore.common.security;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.entcore.common.geo.GeoAccessPolicy;
import org.entcore.common.geo.GeoIpLocator;

import java.net.InetAddress;

/**
 * Règles d'un bannissement d'adresse IP, sans accès aux données : ce qu'on a le droit de bannir,
 * pour combien de temps, et si une connexion est concernée.
 *
 * <p>Un bannissement porte sur une adresse ou une plage étroite ({@code /24} en IPv4, {@code /64}
 * en IPv6) : au-delà, on toucherait un établissement ou un opérateur entier. Il a toujours une
 * fin (90 jours au plus). Les adresses privées, locales ou partagées par un opérateur ne se
 * bannissent pas : elles désignent la plateforme elle-même ou des milliers de personnes.</p>
 */
public final class IpBan {

    public static final String COLLECTION = "ip_bans";
    public static final String EVENTS_COLLECTION = "ip_ban_events";
    /** Publié à chaque modification : chaque nœud relit ses bannissements sans attendre le cache. */
    public static final String CHANGED_ADDRESS = "openent.ip-bans.changed";
    public static final String ACTIVE = "ACTIVE";
    public static final String LIFTED = "LIFTED";
    public static final int DEFAULT_DAYS = 7;
    public static final int MAX_DAYS = 90;
    static final int MIN_PREFIX_V4 = 24;
    static final int MIN_PREFIX_V6 = 64;
    private static final long DAY_MS = 86_400_000L;

    private IpBan() {
    }

    /** {@code null} si l'adresse ou la plage peut être bannie, sinon la raison du refus. */
    public static String invalidAddress(final String address) {
        if (address == null || address.trim().isEmpty()) {
            return "Indiquez une adresse ou une plage.";
        }
        final String[] parts = address.trim().split("/");
        if (parts.length > 2 || !isLiteral(parts[0]) || !GeoAccessPolicy.isValidCidr(address.trim())) {
            return "Adresse ou plage invalide.";
        }
        final InetAddress ip = parse(parts[0]);
        if (ip == null) {
            return "Adresse ou plage invalide.";
        }
        if (parts.length == 2) {
            final int bits = Integer.parseInt(parts[1].trim());
            final int min = ip.getAddress().length == 4 ? MIN_PREFIX_V4 : MIN_PREFIX_V6;
            if (bits < min) {
                return "Plage trop large : /" + MIN_PREFIX_V4 + " au plus en IPv4, /" + MIN_PREFIX_V6 + " en IPv6.";
            }
        }
        if (isProtected(ip)) {
            return "Adresse privée, locale ou partagée par un opérateur : elle ne se bannit pas.";
        }
        return null;
    }

    /** Adresse de la plateforme ou partagée par beaucoup : jamais bannie, jamais concernée. */
    public static boolean isProtected(final String ip) {
        final InetAddress address = isLiteral(ip) ? parse(ip) : null;
        return address == null || isProtected(address);
    }

    private static boolean isProtected(final InetAddress ip) {
        if (ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                || ip.isSiteLocalAddress() || ip.isMulticastAddress()) {
            return true;
        }
        final byte[] b = ip.getAddress();
        if (b.length == 4) {
            // 100.64.0.0/10 : adresses partagées derrière le NAT d'un opérateur (RFC 6598).
            return (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64;
        }
        // fc00::/7 : adresses locales uniques IPv6.
        return (b[0] & 0xFE) == 0xFC;
    }

    /** Fin d'un bannissement de {@code days} jours, ou {@code null} si la durée est hors bornes. */
    public static Long endsAt(final long now, final Integer days) {
        final int d = days == null ? DEFAULT_DAYS : days;
        return d < 1 || d > MAX_DAYS ? null : now + d * DAY_MS;
    }

    /** La connexion de {@code userId} depuis {@code ip} tombe-t-elle sous ce bannissement ? */
    public static boolean covers(final JsonObject ban, final String ip, final String userId, final long now) {
        if (ban == null || !ACTIVE.equals(ban.getString("status")) || ban.getLong("endsAt", 0L) <= now) {
            return false;
        }
        final String normalized = GeoIpLocator.normalizeIp(ip);
        if (normalized == null || !isLiteral(normalized) || isProtected(normalized)) {
            return false;
        }
        final JsonArray exempt = ban.getJsonArray("exemptUserIds", new JsonArray());
        return (userId == null || !exempt.contains(userId))
                && GeoAccessPolicy.inCidr(normalized, ban.getString("address"));
    }

    /**
     * Motif Mongo qui retient au moins les adresses couvertes, dernier maillon de
     * {@code X-Forwarded-For} compris ; le tri fin se fait ensuite avec {@link #covers}. En IPv6,
     * l'écriture abrégée interdit un préfixe textuel fiable : on retient toutes les adresses IPv6.
     */
    public static String coarsePattern(final String address) {
        final String[] parts = address.trim().split("/");
        if (parts[0].contains(":")) {
            return "(^|[ ,])[0-9a-fA-F:.]*:[0-9a-fA-F:.]*$";
        }
        final String[] octets = parts[0].split("\\.");
        final String head = parts.length == 1
                ? parts[0].replace(".", "\\.")
                : octets[0] + "\\." + octets[1] + "\\." + octets[2] + "\\.\\d{1,3}";
        return "(^|[ ,])" + head + "$";
    }

    /** Adresse littérale seulement : une saisie comme « cafe » ne doit jamais partir en DNS. */
    static boolean isLiteral(final String value) {
        return value != null && (value.matches("\\d{1,3}(\\.\\d{1,3}){3}") || (value.contains(":") && value.matches("[0-9a-fA-F:.]+")));
    }

    private static InetAddress parse(final String literal) {
        try {
            return InetAddress.getByName(literal.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
