package net.rdlultra.platform;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Public API: writing the application settings (Sistem → Yapılandırma, setup wizard). Every save is versioned,
 * audited (changed keys, never a secret value) and published as {@link AppSettings.Changed}. Secret inputs follow one
 * rule: {@code null} keeps the stored value, {@code ""} removes it, anything else replaces it.
 */
public interface AppSettingsAdmin {

    /** Sources of a save. */
    String PANEL = "panel";
    String SETUP = "setup";
    String IMPORT = "import";

    record MailInput(String host, Integer port, String security, String username, String password, String from) {
        @Override
        public String toString() {
            return "MailInput[host=" + host + ", port=" + port + ", security=" + security + ", username=" + username
                    + ", password=" + (password == null ? "keep" : "[REDACTED]") + ", from=" + from + "]";
        }
    }

    record MawInput(String baseUrl, String apiKey) {
        @Override
        public String toString() {
            return "MawInput[baseUrl=" + baseUrl + ", apiKey=" + (apiKey == null ? "keep" : "[REDACTED]") + "]";
        }
    }

    record GeneralInput(String publicBaseUrl, Integer sessionIdleMinutes, String mfaPolicy) {
    }

    /** {@code {mail, maw, general}} without secrets ({@code passwordSet}, {@code apiKeySet}). */
    Map<String, Object> view();

    Map<String, Object> saveMail(MailInput in, UUID actor, String source, String reason);

    Map<String, Object> saveMaw(MawInput in, UUID actor, String source, String reason);

    Map<String, Object> saveGeneral(GeneralInput in, UUID actor, String source, String reason);

    /** A candidate merged over the stored values (stored secrets where the candidate has none), validated; for tests. */
    AppSettings.Mail candidateMail(MailInput in);

    AppSettings.Maw candidateMaw(MawInput in);

    /** Validation problems of an input ({@code [{field, message}]}); empty when valid. */
    List<Map<String, String>> validateMail(MailInput in);

    List<Map<String, String>> validateMaw(MawInput in);

    List<Map<String, Object>> history(String section, int limit);

    /**
     * The site address changed (an infrastructure version was applied): the public base URL follows when it was
     * empty or pointed at the previous site. Returns true when it was changed.
     */
    boolean followSite(String previousSiteUrl, String newSiteUrl);
}
