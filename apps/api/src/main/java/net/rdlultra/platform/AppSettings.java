package net.rdlultra.platform;

/**
 * Public API: application settings that live in the database and take effect without a restart (kurulum-yonetimi.md
 * §3, agent-protocol.md §9.7). Environment values are first-boot seeds only. Reads are cached and refreshed when a
 * section is saved ({@link Changed}) — consumers read at use (or compare {@code version}) instead of copying values
 * at start-up.
 */
public interface AppSettings {

    /** Outgoing e-mail. The password is unsealed only in memory for the mail transport; never serialised. */
    Mail mail();

    /** MAW connection. The API key is unsealed only in memory for the MAW client; never serialised. */
    Maw maw();

    /** Session lifetime and MFA policy. */
    General general();

    /**
     * Public base URL of the installation without a trailing slash: the institution setting
     * ({@code institution_settings.public_base_url}, its only home), before setup the seed {@code PUBLIC_BASE_URL}.
     */
    String publicBaseUrl();

    /** SMTP transport security. */
    enum Security { STARTTLS, TLS, NONE }

    record Mail(String host, int port, Security security, String username, String password, String from, int version) {

        public boolean configured() {
            return host != null && !host.isBlank() && port > 0;
        }

        @Override
        public String toString() {
            return "Mail[host=" + host + ", port=" + port + ", security=" + security + ", username=" + username
                    + ", password=" + (password == null ? "none" : "[REDACTED]") + ", from=" + from + ", version=" + version + "]";
        }
    }

    record Maw(String baseUrl, String apiKey, int version) {

        public boolean configured() {
            return baseUrl != null && !baseUrl.isBlank() && apiKey != null && !apiKey.isBlank();
        }

        @Override
        public String toString() {
            return "Maw[baseUrl=" + baseUrl + ", apiKey=" + (apiKey == null ? "none" : "[REDACTED]") + ", version=" + version + "]";
        }
    }

    /** {@code mfaPolicy}: {@code privileged} (default; enforced for privileged permissions) or {@code all}. */
    record General(int sessionIdleMinutes, String mfaPolicy, int version) {

        public boolean mfaForAll() {
            return "all".equals(mfaPolicy);
        }
    }

    /** Published after a section was saved (in the saving transaction). */
    record Changed(String section, int version) {
    }
}
