package net.rdlultra.communication.internal;

import net.rdlultra.communication.Mailer;
import net.rdlultra.shared.crypto.MasterKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Unsubscribe state per address for non-essential categories, and the signed stateless tokens used in
 * unsubscribe links (no login needed, cannot be forged for another address).
 */
@Component
class EmailPreferences {

    static final String ALL = "all";
    static final List<String> CATEGORIES = List.of(Mailer.CATEGORY_ANNOUNCEMENTS, Mailer.CATEGORY_NOTIFICATIONS,
            Mailer.CATEGORY_DIGEST, Mailer.CATEGORY_STATISTICS);
    private static final String PURPOSE = "email-unsubscribe";

    private final JdbcTemplate jdbc;
    private final MasterKey key;
    private final Clock clock;
    /** Public base URL: database setting (AppSettings), read at use — environment value only as a first-boot seed. */
    private final net.rdlultra.platform.AppSettings appSettings;

    EmailPreferences(JdbcTemplate jdbc, MasterKey key, Clock clock, net.rdlultra.platform.AppSettings appSettings) {
        this.jdbc = jdbc;
        this.key = key;
        this.clock = clock;
        this.appSettings = appSettings;
    }

    static boolean isCategory(String c) {
        return CATEGORIES.contains(c) || ALL.equals(c);
    }

    Set<String> unsubscribed(String email) {
        List<String[]> rows = jdbc.query("select unsubscribed from email_preference where email = ?",
                (rs, i) -> (String[]) rs.getArray(1).getArray(), norm(email));
        return rows.isEmpty() ? Set.of() : new LinkedHashSet<>(List.of(rows.getFirst()));
    }

    boolean isUnsubscribed(String email, String category) {
        Set<String> s = unsubscribed(email);
        return s.contains(ALL) || s.contains(category);
    }

    @Transactional
    void set(String email, Set<String> unsubscribedCategories) {
        jdbc.update("""
                insert into email_preference (email, unsubscribed, updated_at) values (?, ?::text[], ?)
                on conflict (email) do update set unsubscribed = excluded.unsubscribed, updated_at = excluded.updated_at""",
                norm(email), "{" + String.join(",", unsubscribedCategories) + "}", Timestamp.from(Instant.now(clock)));
    }

    @Transactional
    void unsubscribe(String email, String category) {
        Set<String> s = new LinkedHashSet<>(unsubscribed(email));
        s.add(category);
        set(email, s);
    }

    // ------------------------------------------------------------ signed tokens

    record Parsed(String email, String category) {
    }

    String token(String email, String category) {
        String payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((norm(email) + "\n" + category).getBytes(StandardCharsets.UTF_8));
        return payload + "." + key.mac(PURPOSE, payload);
    }

    Optional<Parsed> parse(String token) {
        if (token == null) {
            return Optional.empty();
        }
        int dot = token.lastIndexOf('.');
        if (dot <= 0) {
            return Optional.empty();
        }
        String payload = token.substring(0, dot);
        if (!key.macMatches(PURPOSE, payload, token.substring(dot + 1))) { // retired KEKs within the grace window (O6)
            return Optional.empty();
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8).split("\n", 2);
            return parts.length == 2 && isCategory(parts[1]) ? Optional.of(new Parsed(parts[0], parts[1])) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    String unsubscribeUrl(String email, String category, String locale) {
        return appSettings.publicBaseUrl() + "/" + locale + "/email/unsubscribe/" + token(email, category);
    }

    static String norm(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
