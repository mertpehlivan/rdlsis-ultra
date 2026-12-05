package net.rdlultra.ops.internal;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.communication.MailProbe;
import net.rdlultra.ingestion.MawProbe;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Application settings in the panel (Sistem → Yapılandırma, agent-protocol §9.7 {@code settings/app*}): saved at once
 * (no agent involved), SMTP and MAW connection tests. MFA-verified session, throttled per user; secrets are
 * write-only.
 */
@Service
class AppSettingsOps {

    private static final int TESTS_PER_MINUTE = 6;

    private final AppSettings settings;
    private final AppSettingsAdmin admin;
    private final MailProbe mailProbe;
    private final MawProbe mawProbe;
    private final ConfigOpsService config;
    private final AuditLog audit;
    private final RateLimiter rateLimiter;
    private final boolean mfaRequired;

    AppSettingsOps(AppSettings settings, AppSettingsAdmin admin, MailProbe mailProbe, MawProbe mawProbe,
                   ConfigOpsService config, AuditLog audit, RateLimiter rateLimiter,
                   @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired) {
        this.settings = settings;
        this.admin = admin;
        this.mailProbe = mailProbe;
        this.mawProbe = mawProbe;
        this.config = config;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.mfaRequired = mfaRequired;
    }

    record MailTest(String to, AppSettingsAdmin.MailInput mail) {
    }

    record MawTest(AppSettingsAdmin.MawInput maw) {
    }

    Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>(admin.view());
        m.put("siteUrl", config.siteUrl());
        return m;
    }

    Map<String, Object> saveMail(AppSettingsAdmin.MailInput in, String reason) {
        UltraPrincipal me = actor();
        return admin.saveMail(require(in), me.userId(), AppSettingsAdmin.PANEL, reason(reason));
    }

    Map<String, Object> saveMaw(AppSettingsAdmin.MawInput in, String reason) {
        UltraPrincipal me = actor();
        return admin.saveMaw(require(in), me.userId(), AppSettingsAdmin.PANEL, reason(reason));
    }

    Map<String, Object> saveGeneral(AppSettingsAdmin.GeneralInput in, String reason) {
        UltraPrincipal me = actor();
        return admin.saveGeneral(require(in), me.userId(), AppSettingsAdmin.PANEL, reason(reason));
    }

    Map<String, Object> history(String section) {
        return Map.of("items", admin.history(section, 50));
    }

    /** Synchronous test e-mail with the candidate values (stored password when none is given). */
    Map<String, Object> testMail(MailTest in) {
        UltraPrincipal me = actor();
        rateLimiter.hit("settings-test", me.userId().toString(), TESTS_PER_MINUTE, Duration.ofMinutes(1));
        String to = recipient(in == null ? null : in.to());
        Map<String, Object> result;
        try {
            AppSettings.Mail candidate = in.mail() == null ? settings.mail() : admin.candidateMail(in.mail());
            if (!candidate.configured()) {
                result = mailResult(new MailProbe.Result(false, "invalid_settings", "no SMTP server configured", 0));
            } else {
                result = mailResult(mailProbe.sendTest(candidate, to, me.locale()));
            }
        } catch (DomainException.Invalid e) {
            result = mailResult(new MailProbe.Result(false, "invalid_settings", e.getMessage(), 0));
            result.put("errors", e.errors());
        }
        audit.record(AuditEntry.of("settings.mail.test", "AppSetting", "mail")
                .withChanges(Map.of("code", result.get("code"), "recipientDomain", to.substring(to.indexOf('@') + 1))));
        return result;
    }

    Map<String, Object> testMaw(MawTest in) {
        UltraPrincipal me = actor();
        rateLimiter.hit("settings-test", me.userId().toString(), TESTS_PER_MINUTE, Duration.ofMinutes(1));
        Map<String, Object> result;
        try {
            AppSettings.Maw candidate = in == null || in.maw() == null ? settings.maw() : admin.candidateMaw(in.maw());
            if (!candidate.configured()) {
                result = mawResult(new MawProbe.Result(false, "invalid_settings", 0, null, "MAW URL and key are required", 0));
            } else {
                result = mawResult(mawProbe.test(candidate));
            }
        } catch (DomainException.Invalid e) {
            result = mawResult(new MawProbe.Result(false, "invalid_settings", 0, null, e.getMessage(), 0));
            result.put("errors", e.errors());
        }
        audit.record(AuditEntry.of("settings.maw.test", "AppSetting", "maw").withChanges(Map.of("code", result.get("code"))));
        return result;
    }

    static Map<String, Object> mailResult(MailProbe.Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", r.ok());
        m.put("code", r.code());
        m.put("detail", r.detail());
        m.put("durationMs", r.durationMs());
        return m;
    }

    static Map<String, Object> mawResult(MawProbe.Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", r.ok());
        m.put("code", r.code());
        m.put("status", r.status());
        m.put("schemaVersion", r.schemaVersion());
        m.put("detail", r.detail());
        m.put("durationMs", r.durationMs());
        return m;
    }

    /** One address, strictly parsed (no list, no display-name tricks). */
    static String recipient(String to) {
        try {
            if (to == null || to.isBlank() || to.length() > 254) {
                throw new AddressException();
            }
            InternetAddress a = new InternetAddress(to.strip(), true);
            if (a.getPersonal() != null || !a.getAddress().contains("@")) {
                throw new AddressException();
            }
            return a.getAddress();
        } catch (AddressException e) {
            throw new DomainException.Invalid("invalid_settings", "A valid recipient address is required",
                    List.of(Map.of("field", "to", "message", "invalid")));
        }
    }

    private UltraPrincipal actor() {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), 30, Duration.ofMinutes(1));
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "This action needs an MFA-verified session");
        }
        return me;
    }

    private static <T> T require(T in) {
        if (in == null) {
            throw new DomainException.Invalid("invalid_params", "Body required");
        }
        return in;
    }

    private static String reason(String reason) {
        return OpsRules.reason(reason, false);
    }
}
