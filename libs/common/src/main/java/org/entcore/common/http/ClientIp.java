package org.entcore.common.http;

import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.net.SocketAddress;
import org.entcore.common.geo.GeoIpLocator;

import java.util.Collections;
import java.util.List;

/**
 * Adresse IP du client, telle que l'a constatée le mandataire de la plateforme.
 *
 * <p>Seul le <b>dernier</b> maillon de {@code X-Forwarded-For} est ajouté par notre mandataire :
 * ceux qui précèdent, comme {@code X-Real-IP}, peuvent avoir été écrits par le client. Une décision
 * de sécurité (zone de connexion, bannissement) ne doit reposer que sur cette adresse.</p>
 *
 * <p>Suppose exactement un mandataire devant le socle. En insérer un second (CDN, répartiteur de
 * niveau 7) ferait de son adresse celle de tous les usagers : cette classe serait à revoir.</p>
 */
public final class ClientIp {

    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private ClientIp() {
    }

    /** Adresse du client, ou {@code null} si elle est indéterminable. */
    public static String of(final HttpServerRequest request) {
        if (request == null) {
            return null;
        }
        // Un en-tête répété compte pour une seule liste, dans l'ordre (RFC 9110, 5.3)
        final List<String> headers = request.headers() != null
                ? request.headers().getAll(FORWARDED_FOR) : Collections.<String>emptyList();
        if (headers != null && !headers.isEmpty()) {
            final String hop = lastHop(String.join(",", headers));
            if (hop != null) {
                return hop;
            }
        }
        final SocketAddress remote = request.remoteAddress();
        return remote != null ? GeoIpLocator.normalizeIp(remote.host()) : null;
    }

    /** Dernier maillon d'un en-tête {@code X-Forwarded-For}, sans port ; {@code null} s'il est vide. */
    public static String lastHop(final String forwardedFor) {
        if (forwardedFor == null) {
            return null;
        }
        return GeoIpLocator.normalizeIp(forwardedFor.substring(forwardedFor.lastIndexOf(',') + 1));
    }
}
