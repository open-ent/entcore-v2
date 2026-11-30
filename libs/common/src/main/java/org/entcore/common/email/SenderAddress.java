package org.entcore.common.email;

import fr.wseduc.webutils.email.EmailSender;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Expéditeur d'un e-mail sous la forme {@code Nom affiché <adresse>}, par exemple
 * {@code ENT Scolaire <noreply@ent-scolaire.fr>} ou
 * {@code Collège Victor Hugo – ENT Scolaire <noreply@ent-scolaire.fr>}.
 *
 * <p>Seul le nom affiché change d'un e-mail à l'autre : l'adresse reste celle de
 * {@code emailConfig.email}, la seule que le relais SMTP accepte et que SPF/DKIM couvrent.
 * La forme « brute » (UTF-8, non encodée) circule entre les appelants ; {@link #toHeader(String)}
 * la rend utilisable telle quelle dans l'en-tête {@code From} (RFC 5322 / RFC 2047).</p>
 */
public final class SenderAddress {

    /** Longueur maximale, en caractères, d'un nom affiché. */
    static final int MAX_NAME_LENGTH = 120;
    /** Séparateur entre l'établissement et l'ENT : « Collège Victor Hugo – ENT Scolaire ». */
    static final String STRUCTURE_SEPARATOR = " \u2013 ";
    /** 45 octets donnent 60 caractères base64, soit des mots encodés de 72 caractères (≤ 75, RFC 2047). */
    private static final int ENCODED_WORD_BYTES = 45;
    private static final String ATEXT_SPECIALS = "!#$%&'*+-/=?^_`{|}~";

    private SenderAddress() {}

    /** Adresse seule : {@code noreply@x.fr} pour {@code Nom <noreply@x.fr>} comme pour {@code noreply@x.fr}. */
    public static String address(String mailbox) {
        if (mailbox == null) {
            return null;
        }
        final String value = mailbox.trim();
        final int open = value.lastIndexOf('<');
        final int close = value.lastIndexOf('>');
        return open >= 0 && close > open ? value.substring(open + 1, close).trim() : value;
    }

    /** Nom affiché de {@code Nom <adresse>} (guillemets retirés), chaîne vide s'il n'y en a pas. */
    public static String displayName(String mailbox) {
        if (mailbox == null) {
            return "";
        }
        final String value = mailbox.trim();
        final int open = value.lastIndexOf('<');
        if (open <= 0 || value.indexOf('>', open) < 0) {
            return "";
        }
        return sanitizeName(value.substring(0, open));
    }

    /**
     * Nom affiché sans caractère de contrôle (pas d'injection d'en-tête), sans chevron ni
     * guillemet (qui casseraient l'adresse), espaces normalisés et longueur bornée.
     */
    public static String sanitizeName(String name) {
        if (name == null) {
            return "";
        }
        final StringBuilder out = new StringBuilder();
        name.codePoints().forEach(cp -> {
            if (Character.isISOControl(cp) || Character.isWhitespace(cp)) {
                out.append(' ');
            } else if (cp != '<' && cp != '>' && cp != '"' && cp != '\\') {
                out.appendCodePoint(cp);
            }
        });
        return truncate(out.toString().replaceAll(" +", " ").trim(), MAX_NAME_LENGTH);
    }

    /** {@code Nom <adresse>}, ou l'adresse seule si le nom est vide. */
    public static String format(String name, String mailbox) {
        final String address = address(mailbox);
        final String cleanName = sanitizeName(name);
        if (address == null || address.isEmpty() || cleanName.isEmpty()) {
            return address;
        }
        return cleanName + " <" + address + ">";
    }

    /** « Établissement – ENT », raccourci côté établissement pour que le nom de l'ENT reste lisible. */
    static String structureName(String structureName, String entName) {
        final String structure = sanitizeName(structureName);
        final String ent = sanitizeName(entName);
        if (structure.isEmpty()) {
            return ent;
        }
        if (ent.isEmpty()) {
            return structure;
        }
        final int room = MAX_NAME_LENGTH - ent.codePointCount(0, ent.length()) - STRUCTURE_SEPARATOR.length();
        return room <= 0 ? ent : truncate(structure, room) + STRUCTURE_SEPARATOR + ent;
    }

    /**
     * Valeur de l'en-tête {@code From} : nom en atomes s'il est en ASCII simple, entre guillemets
     * s'il contient de la ponctuation, en mots encodés RFC 2047 (UTF-8, base64) s'il contient des
     * accents ou un tiret long. Le client mail de Vert.x transmet ces formes telles quelles et
     * en extrait l'adresse pour {@code MAIL FROM}.
     */
    public static String toHeader(String mailbox) {
        if (mailbox == null) {
            return null;
        }
        final String address = address(mailbox);
        final String name = displayName(mailbox);
        return name.isEmpty() ? address : encodePhrase(name) + " <" + address + ">";
    }

    /**
     * Expéditeur « Établissement – ENT » d'un e-mail envoyé au nom d'un établissement, avec
     * l'adresse configurée. Retombe sur l'expéditeur configuré si le sender ne sait pas
     * afficher de nom (SendInBlue, GoMail, file PostgreSQL).
     *
     * @param host hôte de l'ENT concerné ({@code https://cd16.ent-scolaire.fr} ou {@code cd16.ent-scolaire.fr}),
     *             {@code null} pour l'hôte par défaut
     */
    public static String forStructure(EmailSender sender, String structureName, String host) {
        if (sender instanceof MassEmailSender) {
            return ((MassEmailSender) sender).structureSender(structureName, host);
        }
        return sender == null ? null : sender.getSenderEmail();
    }

    static String encodePhrase(String name) {
        if (!isAscii(name)) {
            return encodedWords(name);
        }
        return isAtoms(name) && !name.contains("=?") ? name : '"' + name + '"';
    }

    private static String encodedWords(String name) {
        final StringBuilder out = new StringBuilder();
        final StringBuilder chunk = new StringBuilder();
        int chunkBytes = 0;
        for (int i = 0; i < name.length(); ) {
            final int cp = name.codePointAt(i);
            final String character = new String(Character.toChars(cp));
            final int bytes = character.getBytes(StandardCharsets.UTF_8).length;
            if (chunkBytes + bytes > ENCODED_WORD_BYTES) {
                appendEncodedWord(out, chunk.toString());
                chunk.setLength(0);
                chunkBytes = 0;
            }
            chunk.append(character);
            chunkBytes += bytes;
            i += Character.charCount(cp);
        }
        appendEncodedWord(out, chunk.toString());
        return out.toString();
    }

    private static void appendEncodedWord(StringBuilder out, String text) {
        if (text.isEmpty()) {
            return;
        }
        if (out.length() > 0) {
            out.append(' ');
        }
        out.append("=?UTF-8?B?")
                .append(Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)))
                .append("?=");
    }

    private static boolean isAscii(String value) {
        return value.chars().allMatch(c -> c >= 0x20 && c < 0x7f);
    }

    private static boolean isAtoms(String value) {
        return value.chars().allMatch(c -> c == ' ' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || ATEXT_SPECIALS.indexOf(c) >= 0);
    }

    private static String truncate(String value, int maxCodePoints) {
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints)).trim();
    }
}
