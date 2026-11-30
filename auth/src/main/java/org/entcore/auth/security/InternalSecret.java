package org.entcore.auth.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Secret partagé entre le socle et un service de la plateforme (le dashboard), pour une route
 * appelée sans session. Un secret vide désactive la route : fermée par défaut, jamais ouverte.
 */
public final class InternalSecret {

    /** En dessous, un secret se devine : il est refusé comme s'il était absent. */
    static final int MIN_LENGTH = 32;

    private InternalSecret() {
    }

    public static boolean configured(final String expected) {
        return expected != null && expected.length() >= MIN_LENGTH;
    }

    /** Comparaison à durée constante, sur des condensats de même longueur. */
    public static boolean matches(final String provided, final String expected) {
        if (!configured(expected) || provided == null || provided.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(sha256(provided), sha256(expected));
    }

    private static byte[] sha256(final String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
