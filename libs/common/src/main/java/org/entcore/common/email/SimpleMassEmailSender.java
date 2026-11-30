package org.entcore.common.email;

import fr.wseduc.webutils.Either;
import fr.wseduc.webutils.email.Bounce;
import fr.wseduc.webutils.email.EmailSender;
import io.vertx.core.AsyncResult;
import io.vertx.core.Handler;
import io.vertx.core.eventbus.Message;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Wraps a plain {@link EmailSender} (e.g. the SMTP / SendInBlue / GoMail senders from
 * web-utils, which cannot implement {@link MassEmailSender} directly) so that it exposes
 * {@link #sendEmails(List)} through the naive default implementation.
 *
 * <p>Built with sender names (SMTP only), it also chooses the {@code From} of every e-mail:
 * {@code <nom de l'ENT> <adresse configurée>}, the name depending on the host the e-mail is
 * sent for ({@code emailConfig.senderNames}), else the name carried by {@code emailConfig.email}.
 * A caller may pass a {@code from} with the same address and another name (see
 * {@link #structureSender(String, String)}). Every e-mail then goes through the list-recipient
 * overload of web-utils, the only one that honours {@code from}.</p>
 */
public class SimpleMassEmailSender implements MassEmailSender {

    private final EmailSender delegate;
    /** ENT name by host, lower-cased; {@code null}: the configured sender is passed through untouched. */
    private final Map<String, String> senderNames;

    public SimpleMassEmailSender(EmailSender delegate) {
        this(delegate, null);
    }

    /**
     * @param senderNames ENT name by host ({@code emailConfig.senderNames}); non-null enables
     *                    the named sender, even when empty (name of {@code emailConfig.email})
     */
    public SimpleMassEmailSender(EmailSender delegate, JsonObject senderNames) {
        this.delegate = delegate;
        if (senderNames == null) {
            this.senderNames = null;
        } else {
            this.senderNames = new HashMap<>();
            for (Map.Entry<String, Object> entry : senderNames) {
                final String host = hostKey(entry.getKey());
                if (host != null && entry.getValue() instanceof String) {
                    this.senderNames.put(host, (String) entry.getValue());
                }
            }
        }
    }

    @Override
    public String getSenderEmail() {
        return delegate.getSenderEmail();
    }

    @Override
    public String getHost(HttpServerRequest request) {
        return delegate.getHost(request);
    }

    @Override
    public String structureSender(String structureName, String host) {
        final String configured = delegate.getSenderEmail();
        if (senderNames == null) {
            return configured;
        }
        final String entName = entName(host != null ? host : delegate.getHost(null));
        return SenderAddress.format(SenderAddress.structureName(structureName, entName), configured);
    }

    /** ENT name for a host ({@code https://cd16.ent-scolaire.fr}, {@code cd16.ent-scolaire.fr:443}…). */
    String entName(String host) {
        final String key = hostKey(host);
        final String name = key == null || senderNames == null ? null : SenderAddress.sanitizeName(senderNames.get(key));
        return name == null || name.isEmpty() ? SenderAddress.displayName(delegate.getSenderEmail()) : name;
    }

    /**
     * {@code From} header of an e-mail. A {@code from} using the configured address is kept if it
     * carries a name of its own; another address is kept only on the list-recipient overloads,
     * which always honoured it (the string-recipient ones ignored {@code from}, and modules still
     * pass their legacy {@code email} setting there).
     */
    String senderFor(HttpServerRequest request, String from, boolean keepOtherAddress) {
        final String configured = delegate.getSenderEmail();
        if (from != null && !from.trim().isEmpty() && !from.trim().equals(configured)) {
            final String address = SenderAddress.address(configured);
            final boolean sameAddress = address != null && address.equalsIgnoreCase(SenderAddress.address(from));
            if (sameAddress ? !SenderAddress.displayName(from).isEmpty() : keepOtherAddress) {
                return SenderAddress.toHeader(from);
            }
        }
        return SenderAddress.toHeader(SenderAddress.format(entName(delegate.getHost(request)), configured));
    }

    static String hostKey(String host) {
        if (host == null) {
            return null;
        }
        String key = host.trim().toLowerCase(Locale.ROOT);
        final int scheme = key.indexOf("://");
        if (scheme >= 0) {
            key = key.substring(scheme + 3);
        }
        final int slash = key.indexOf('/');
        if (slash >= 0) {
            key = key.substring(0, slash);
        }
        final int colon = key.lastIndexOf(':');
        if (colon >= 0 && key.indexOf(']') < colon) {
            key = key.substring(0, colon);
        }
        return key.isEmpty() ? null : key;
    }

    private static List<Object> list(String address) {
        if (address == null) {
            return null;
        }
        final List<Object> addresses = new ArrayList<>();
        addresses.add(address);
        return addresses;
    }

    private void send(HttpServerRequest request, List<Object> to, String from, boolean keepOtherAddress,
                      List<Object> cc, List<Object> bcc, String subject, JsonArray attachments, String templateBody,
                      JsonObject templateParams, boolean translateSubject, JsonArray headers,
                      Handler<AsyncResult<Message<JsonObject>>> handler) {
        delegate.sendEmail(request, to, senderFor(request, from, keepOtherAddress), cc, bcc, subject, attachments,
                templateBody, templateParams, translateSubject, headers, handler);
    }

    @Override
    public void hardBounces(Date date, Handler<Either<String, List<Bounce>>> handler) {
        delegate.hardBounces(date, handler);
    }

    @Override
    public void hardBounces(Date startDate, Date endDate, Handler<Either<String, List<Bounce>>> handler) {
        delegate.hardBounces(startDate, endDate, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, String to, String cc, String bcc,
                          String subject, String templateBody, JsonObject templateParams,
                          boolean translateSubject, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, cc, bcc, subject, templateBody, templateParams, translateSubject, handler);
            return;
        }
        send(request, list(to), null, false, list(cc), list(bcc), subject, null, templateBody, templateParams,
                translateSubject, null, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, String to, String cc, String bcc,
                          String subject, JsonArray attachments, String templateBody, JsonObject templateParams,
                          boolean translateSubject, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, cc, bcc, subject, attachments, templateBody, templateParams, translateSubject, handler);
            return;
        }
        send(request, list(to), null, false, list(cc), list(bcc), subject, attachments, templateBody, templateParams,
                translateSubject, null, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, String to, String cc, String bcc,
                          String subject, String templateBody, JsonObject templateParams,
                          boolean translateSubject, JsonArray headers, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, cc, bcc, subject, templateBody, templateParams, translateSubject, headers, handler);
            return;
        }
        send(request, list(to), null, false, list(cc), list(bcc), subject, null, templateBody, templateParams,
                translateSubject, headers, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, String to, String from, String cc, String bcc,
                          String subject, String templateBody, JsonObject templateParams,
                          boolean translateSubject, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, from, cc, bcc, subject, templateBody, templateParams, translateSubject, handler);
            return;
        }
        send(request, list(to), from, false, list(cc), list(bcc), subject, null, templateBody, templateParams,
                translateSubject, null, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, String to, String from, String cc, String bcc,
                          String subject, String templateBody, JsonObject templateParams,
                          boolean translateSubject, JsonArray headers, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, from, cc, bcc, subject, templateBody, templateParams, translateSubject, headers, handler);
            return;
        }
        send(request, list(to), from, false, list(cc), list(bcc), subject, null, templateBody, templateParams,
                translateSubject, headers, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, String to, String from, String cc, String bcc,
                          String subject, JsonArray attachments, String templateBody, JsonObject templateParams,
                          boolean translateSubject, JsonArray headers, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, from, cc, bcc, subject, attachments, templateBody, templateParams, translateSubject, headers, handler);
            return;
        }
        send(request, list(to), from, false, list(cc), list(bcc), subject, attachments, templateBody, templateParams,
                translateSubject, headers, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, List<Object> to, List<Object> cc, List<Object> bcc,
                          String subject, String templateBody, JsonObject templateParams,
                          boolean translateSubject, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, cc, bcc, subject, templateBody, templateParams, translateSubject, handler);
            return;
        }
        send(request, to, null, true, cc, bcc, subject, null, templateBody, templateParams, translateSubject, null, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, List<Object> to, String from, List<Object> cc, List<Object> bcc,
                          String subject, String templateBody, JsonObject templateParams,
                          boolean translateSubject, JsonArray headers, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, from, cc, bcc, subject, templateBody, templateParams, translateSubject, headers, handler);
            return;
        }
        send(request, to, from, true, cc, bcc, subject, null, templateBody, templateParams, translateSubject, headers, handler);
    }

    @Override
    public void sendEmail(HttpServerRequest request, List<Object> to, String from, List<Object> cc, List<Object> bcc,
                          String subject, JsonArray attachments, String templateBody, JsonObject templateParams,
                          boolean translateSubject, JsonArray headers, Handler<AsyncResult<Message<JsonObject>>> handler) {
        if (senderNames == null) {
            delegate.sendEmail(request, to, from, cc, bcc, subject, attachments, templateBody, templateParams, translateSubject, headers, handler);
            return;
        }
        send(request, to, from, true, cc, bcc, subject, attachments, templateBody, templateParams, translateSubject, headers, handler);
    }

}
