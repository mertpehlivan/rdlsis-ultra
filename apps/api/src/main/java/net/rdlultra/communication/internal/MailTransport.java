package net.rdlultra.communication.internal;

import net.rdlultra.communication.MailProbe;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.shared.domain.Locales;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * SMTP transport built from the database settings ({@link AppSettings#mail()}): rebuilt when the mail section's
 * version changes, so a saved change applies to the next message without a restart (kurulum-yonetimi.md §3).
 */
@Component
class MailTransport implements MailProbe {

    static final String DEFAULT_FROM = "RDL Ultra <no-reply@localhost>";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final Map<String, String[]> TEST_TEXT = Map.of(
            Locales.TR, new String[]{"RDL Ultra deneme e-postası",
                    "Bu ileti RDL Ultra e-posta ayarlarını denemek için gönderildi. İletiyi aldıysanız ayarlar çalışıyor demektir."},
            Locales.EN, new String[]{"RDL Ultra test e-mail",
                    "This message was sent to test the RDL Ultra e-mail settings. If you received it, the settings work."},
            Locales.AZ, new String[]{"RDL Ultra sınaq e-poçtu",
                    "Bu məktub RDL Ultra e-poçt ayarlarını sınamaq üçün göndərilib. Məktubu almısınızsa, ayarlar işləyir."});

    private final AppSettings settings;
    private volatile Built built;

    private record Built(int version, JavaMailSenderImpl sender, String from, boolean configured) {
    }

    MailTransport(AppSettings settings) {
        this.settings = settings;
    }

    /** Sender of the current settings; null when no SMTP server is configured (messages stay queued). */
    JavaMailSenderImpl sender() {
        return current().configured() ? current().sender() : null;
    }

    String from() {
        return current().from();
    }

    private Built current() {
        AppSettings.Mail m = settings.mail();
        Built b = built;
        if (b == null || b.version() != m.version()) {
            b = new Built(m.version(), m.configured() ? build(m, TIMEOUT) : null,
                    m.from() == null || m.from().isBlank() ? DEFAULT_FROM : m.from(), m.configured());
            built = b;
        }
        return b;
    }

    static JavaMailSenderImpl build(AppSettings.Mail m, Duration timeout) {
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        String proto = m.security() == AppSettings.Security.TLS ? "smtps" : "smtp";
        s.setProtocol(proto);
        s.setHost(m.host());
        s.setPort(m.port());
        s.setDefaultEncoding("UTF-8");
        boolean auth = m.username() != null && !m.username().isBlank();
        if (auth) {
            s.setUsername(m.username());
            s.setPassword(m.password());
        }
        Properties p = s.getJavaMailProperties();
        String ms = Long.toString(timeout.toMillis());
        p.put("mail." + proto + ".auth", Boolean.toString(auth));
        p.put("mail." + proto + ".connectiontimeout", ms);
        p.put("mail." + proto + ".timeout", ms);
        p.put("mail." + proto + ".writetimeout", ms);
        if (m.security() == AppSettings.Security.STARTTLS) {
            p.put("mail.smtp.starttls.enable", "true");
            p.put("mail.smtp.starttls.required", "true");
        }
        if (m.security() != AppSettings.Security.NONE) {
            p.put("mail." + proto + ".ssl.checkserveridentity", "true");
        }
        return s;
    }

    @Override
    public Result sendTest(AppSettings.Mail candidate, String to, String locale) {
        long start = System.nanoTime();
        String[] text = TEST_TEXT.getOrDefault(Locales.normalize(locale), TEST_TEXT.get(Locales.EN));
        try {
            JavaMailSenderImpl s = build(candidate, TIMEOUT);
            var mime = s.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(mime, false, "UTF-8");
            h.setFrom(candidate.from() == null || candidate.from().isBlank() ? DEFAULT_FROM : candidate.from());
            h.setTo(to);
            h.setSubject(text[0]);
            h.setText(text[1]);
            s.send(mime);
            return new Result(true, "ok", null, ms(start));
        } catch (Exception e) {
            return new Result(false, classify(e), detail(e, candidate), ms(start));
        }
    }

    /** Stable code of an SMTP failure (the panel translates it). */
    static String classify(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String n = t.getClass().getName();
            if (t instanceof jakarta.mail.AuthenticationFailedException
                    || n.endsWith("MailAuthenticationException")) {
                return "smtp_auth_failed";
            }
            if (t instanceof javax.net.ssl.SSLException) {
                return "smtp_tls_failed";
            }
            if (t instanceof java.net.SocketTimeoutException) {
                return "smtp_timeout";
            }
            if (t instanceof java.net.ConnectException || t instanceof java.net.UnknownHostException
                    || n.endsWith("MailConnectException")) {
                return "smtp_connect_failed";
            }
            if (t instanceof jakarta.mail.SendFailedException) {
                return "smtp_rejected";
            }
            String msg = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (msg.contains("starttls")) {
                return "smtp_tls_failed";
            }
        }
        return "smtp_failed";
    }

    private static String detail(Throwable e, AppSettings.Mail m) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String d = (e.getMessage() == null ? "" : e.getMessage())
                + (root != e && root.getMessage() != null ? " (" + root.getMessage() + ")" : "");
        if (m.password() != null && !m.password().isEmpty()) {
            d = d.replace(m.password(), "[REDACTED]");
        }
        d = d.replaceAll("[\\r\\n]+", " ").strip();
        return d.length() > 300 ? d.substring(0, 300) : d;
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
