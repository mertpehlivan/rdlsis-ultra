package net.rdlultra.communication;

import net.rdlultra.platform.AppSettings;

/**
 * Public API: sends one test e-mail synchronously with candidate SMTP settings (Sistem → Yapılandırma, setup wizard),
 * so an administrator sees at once whether the server, TLS mode and credentials work. Nothing is queued or stored.
 */
public interface MailProbe {

    /**
     * @param code {@code ok}, {@code smtp_connect_failed}, {@code smtp_auth_failed}, {@code smtp_tls_failed},
     *             {@code smtp_rejected}, {@code smtp_timeout}, {@code smtp_failed}
     * @param detail short diagnostic text of the SMTP library (never contains the password)
     */
    record Result(boolean ok, String code, String detail, long durationMs) {
    }

    Result sendTest(AppSettings.Mail candidate, String to, String locale);
}
