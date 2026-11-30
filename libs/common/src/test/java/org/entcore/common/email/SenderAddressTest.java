package org.entcore.common.email;

import fr.wseduc.webutils.email.EmailSender;
import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonObject;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SenderAddressTest {

    private static final Pattern ENCODED_WORD = Pattern.compile("=\\?UTF-8\\?B\\?([A-Za-z0-9+/=]*)\\?=");

    private static final JsonObject NAMES = new JsonObject()
            .put("cd16.ent-scolaire.fr", "ENT16 Charente")
            .put("ECLAT-BFC.ent-scolaire.fr", "ÉCLAT-BFC");

    private static String decodePhrase(String header) {
        final String phrase = header.substring(0, header.lastIndexOf('<')).trim();
        final Matcher m = ENCODED_WORD.matcher(phrase);
        final StringBuilder out = new StringBuilder();
        while (m.find()) {
            out.append(new String(Base64.getDecoder().decode(m.group(1)), StandardCharsets.UTF_8));
        }
        return out.toString();
    }

    /** Délégué qui note le {@code from} reçu par la surcharge à liste de destinataires. */
    private static EmailSender delegate(String configured, String defaultHost, List<String> froms) {
        return (EmailSender) Proxy.newProxyInstance(SenderAddressTest.class.getClassLoader(),
                new Class<?>[] { EmailSender.class }, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getSenderEmail": return configured;
                        case "getHost":
                            final HttpServerRequest request = (HttpServerRequest) args[0];
                            return request == null ? defaultHost : "https://" + request.headers().get("Host");
                        case "sendEmail":
                            if (!(args[1] instanceof List) || args.length != 12) {
                                throw new AssertionError("expected the list-recipient overload with attachments");
                            }
                            froms.add((String) args[2]);
                            return null;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static HttpServerRequest request(String host) {
        final MultiMap headers = MultiMap.caseInsensitiveMultiMap().add("Host", host);
        return (HttpServerRequest) Proxy.newProxyInstance(SenderAddressTest.class.getClassLoader(),
                new Class<?>[] { HttpServerRequest.class }, (proxy, method, args) -> {
                    if ("headers".equals(method.getName())) return headers;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    public void headerKeepsPlainNamesAndEncodesTheOthers() {
        assertEquals("noreply@ent-scolaire.fr", SenderAddress.toHeader("noreply@ent-scolaire.fr"));
        assertEquals("ENT Scolaire <noreply@ent-scolaire.fr>",
                SenderAddress.toHeader("\"ENT Scolaire\" <noreply@ent-scolaire.fr>"));
        assertEquals("\"Lycee St. Joseph\" <a@b.fr>", SenderAddress.toHeader("Lycee St. Joseph <a@b.fr>"));

        final String header = SenderAddress.toHeader("Collège Victor Hugo \u2013 ENT Scolaire <noreply@ent-scolaire.fr>");
        assertTrue(header, header.startsWith("=?UTF-8?B?"));
        assertTrue(header, header.endsWith(" <noreply@ent-scolaire.fr>"));
        assertTrue(header, header.chars().allMatch(c -> c >= 0x20 && c < 0x7f));
        assertEquals("Collège Victor Hugo \u2013 ENT Scolaire", decodePhrase(header));
    }

    @Test
    public void longNamesAreSplitIntoShortEncodedWordsWithoutCuttingACharacter() {
        final String name = String.join(" ", Collections.nCopies(20, "Éé€"));
        final String header = SenderAddress.toHeader(SenderAddress.format(name, "a@b.fr"));
        final Matcher m = ENCODED_WORD.matcher(header);
        int words = 0;
        while (m.find()) {
            words++;
            assertTrue(m.group(), m.group().length() <= 75);
            assertTrue(new String(Base64.getDecoder().decode(m.group(1)), StandardCharsets.UTF_8).indexOf('\uFFFD') < 0);
        }
        assertTrue(words > 1);
        assertEquals(name, decodePhrase(header));
    }

    @Test
    public void namesCannotInjectHeadersOrBreakTheAddress() {
        assertEquals("Evil Bcc: x@y.fr <a@b.fr>", SenderAddress.format("Evil\r\nBcc: x@y.fr", "a@b.fr"));
        assertEquals("Le Pin <a@b.fr>", SenderAddress.format("\"Le <Pin>\"", "a@b.fr"));
        assertEquals("a@b.fr", SenderAddress.format("  ", "a@b.fr"));
        assertEquals(SenderAddress.MAX_NAME_LENGTH,
                SenderAddress.sanitizeName(String.join("", Collections.nCopies(300, "é"))).length());
    }

    @Test
    public void structureNameKeepsTheEntNameWhenTruncated() {
        assertEquals("Collège Victor Hugo \u2013 ENT Scolaire", SenderAddress.structureName("Collège Victor Hugo", "ENT Scolaire"));
        assertEquals("ENT Scolaire", SenderAddress.structureName(" ", "ENT Scolaire"));
        assertEquals("Collège Victor Hugo", SenderAddress.structureName("Collège Victor Hugo", ""));
        final String name = SenderAddress.structureName(String.join("", Collections.nCopies(200, "x")), "ENT Scolaire");
        assertEquals(SenderAddress.MAX_NAME_LENGTH, name.length());
        assertTrue(name.endsWith(" \u2013 ENT Scolaire"));
    }

    @Test
    public void entNameFollowsTheHostThenTheConfiguredSender() {
        final List<String> froms = new ArrayList<>();
        final SimpleMassEmailSender sender = new SimpleMassEmailSender(
                delegate("ENT Scolaire <noreply@ent-scolaire.fr>", "https://www.ent-scolaire.fr", froms), NAMES);

        sender.sendEmail(request("cd16.ent-scolaire.fr"), "to@x.fr", null, null, "s", "b", null, false, ar -> {});
        sender.sendEmail(request("eclat-bfc.ent-scolaire.fr:443"), "to@x.fr", null, null, "s", "b", null, false, ar -> {});
        sender.sendEmail(request("www.ent-scolaire.fr"), "to@x.fr", null, null, "s", "b", null, false, ar -> {});
        sender.sendEmail(null, "to@x.fr", null, null, "s", "b", null, false, ar -> {});

        assertEquals("ENT16 Charente <noreply@ent-scolaire.fr>", froms.get(0));
        assertEquals("ÉCLAT-BFC", decodePhrase(froms.get(1)));
        assertEquals("ENT Scolaire <noreply@ent-scolaire.fr>", froms.get(2));
        assertEquals("ENT Scolaire <noreply@ent-scolaire.fr>", froms.get(3));
    }

    @Test
    public void fromIsKeptOnlyWhenItKeepsTheConfiguredAddress() {
        final List<String> froms = new ArrayList<>();
        final SimpleMassEmailSender sender = new SimpleMassEmailSender(
                delegate("noreply@ent-scolaire.fr", null, froms), NAMES);
        final String structure = sender.structureSender("Collège Victor Hugo", "https://cd16.ent-scolaire.fr");
        assertEquals("Collège Victor Hugo \u2013 ENT16 Charente <noreply@ent-scolaire.fr>", structure);

        sender.sendEmail(null, "to@x.fr", structure, null, null, "s", "b", null, false, ar -> {});
        // Valeur « email » historique des modules, que les surcharges à destinataire unique ignoraient.
        sender.sendEmail(null, "to@x.fr", "noreply@entcore.org", null, null, "s", "b", null, false, ar -> {});
        sender.sendEmail(null, Collections.singletonList("to@x.fr"), "other@x.fr", null, null, "s", "b", null, false, null, ar -> {});
        sender.sendEmail(request("cd16.ent-scolaire.fr"), Collections.singletonList("to@x.fr"), "noreply@ent-scolaire.fr",
                null, null, "s", "b", null, false, null, ar -> {});

        assertEquals("Collège Victor Hugo \u2013 ENT16 Charente", decodePhrase(froms.get(0)));
        assertEquals("noreply@ent-scolaire.fr", froms.get(1));
        assertEquals("other@x.fr", froms.get(2));
        assertEquals("ENT16 Charente <noreply@ent-scolaire.fr>", froms.get(3));
    }

    @Test
    public void structureSenderFallsBackToTheConfiguredSenderWithoutNames() {
        final EmailSender plain = delegate("noreply@ent-scolaire.fr", null, new ArrayList<>());
        assertEquals("noreply@ent-scolaire.fr", new SimpleMassEmailSender(plain).structureSender("Collège", null));
        assertEquals("noreply@ent-scolaire.fr", SenderAddress.forStructure(plain, "Collège", null));
    }
}
