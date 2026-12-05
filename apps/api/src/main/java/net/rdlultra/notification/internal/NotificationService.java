package net.rdlultra.notification.internal;

import net.rdlultra.communication.Mailer;
import net.rdlultra.identity.UserDirectory;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.json.Rows;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * In-app notification centre (PLAN §5 communication): one row per user and event, read state, per-type
 * preferences (in-app / immediate e-mail) and the digest setting. Immediate and digest e-mails are
 * non-essential (category notifications / digest) and honour the unsubscribe list.
 */
@Service
class NotificationService {

    enum Mode {
        /** Never notify twice for the same key (e.g. a confirmation request for one work). */
        ONCE,
        /** Keep one unread notification per key and refresh it (e.g. inbox count). */
        LATEST
    }

    record Channel(boolean inApp, boolean email) {
    }

    record Prefs(Map<NotificationType, Channel> types, String digest, String statsDigest) {
    }

    private final JdbcTemplate jdbc;
    private final UserDirectory users;
    private final Mailer mailer;
    private final Clock clock;
    /** Public base URL: database setting (AppSettings), read at use — environment value only as a first-boot seed. */
    private final net.rdlultra.platform.AppSettings appSettings;

    NotificationService(JdbcTemplate jdbc, UserDirectory users, Mailer mailer, Clock clock,
                        net.rdlultra.platform.AppSettings appSettings) {
        this.jdbc = jdbc;
        this.users = users;
        this.mailer = mailer;
        this.clock = clock;
        this.appSettings = appSettings;
    }

    // ------------------------------------------------------------ preferences

    Prefs prefs(UUID userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select types::text as types, digest, stats_digest from notification_preference where user_id = ?", userId);
        Map<NotificationType, Channel> types = new EnumMap<>(NotificationType.class);
        for (NotificationType t : NotificationType.values()) {
            types.put(t, new Channel(t.defaultInApp, t.defaultEmail));
        }
        if (rows.isEmpty()) {
            return new Prefs(types, "WEEKLY", "MONTHLY");
        }
        Map<String, Object> r = rows.getFirst();
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> stored = Json.read((String) r.get("types"), Map.class);
        stored.forEach((k, v) -> {
            try {
                NotificationType t = NotificationType.valueOf(k);
                Channel d = types.get(t);
                types.put(t, new Channel(v.get("inApp") instanceof Boolean b ? b : d.inApp(),
                        v.get("email") instanceof Boolean b2 ? b2 : d.email()));
            } catch (IllegalArgumentException ignored) {
                // a type that no longer exists
            }
        });
        return new Prefs(types, (String) r.get("digest"), (String) r.get("stats_digest"));
    }

    @Transactional
    Prefs savePrefs(UUID userId, Map<String, Channel> changes, String digest, String statsDigest) {
        Prefs current = prefs(userId);
        Map<NotificationType, Channel> types = new EnumMap<>(current.types());
        if (changes != null) {
            changes.forEach((k, v) -> types.put(NotificationType.parse(k), v));
        }
        String d = digest == null ? current.digest() : digest;
        String s = statsDigest == null ? current.statsDigest() : statsDigest;
        if (!List.of("DAILY", "WEEKLY", "OFF").contains(d) || !List.of("MONTHLY", "OFF").contains(s)) {
            throw new DomainException.Invalid("invalid_digest_setting", d + "/" + s);
        }
        Map<String, Object> json = new LinkedHashMap<>();
        types.forEach((t, c) -> json.put(t.name(), Map.of("inApp", c.inApp(), "email", c.email())));
        jdbc.update("""
                insert into notification_preference (user_id, types, digest, stats_digest, updated_at) values (?, ?::jsonb, ?, ?, ?)
                on conflict (user_id) do update set types = excluded.types, digest = excluded.digest,
                  stats_digest = excluded.stats_digest, updated_at = excluded.updated_at""",
                userId, Json.write(json), d, s, Timestamp.from(Instant.now(clock)));
        return prefs(userId);
    }

    // ------------------------------------------------------------ producing

    /** Notifies the account of a person (no account → nothing to deliver). */
    void notifyPerson(UUID personId, NotificationType type, Map<String, Object> payload, String link, String key, Mode mode) {
        users.findByPerson(personId).ifPresent(u -> notifyUser(u.id(), type, payload, link, key, mode));
    }

    void notifyUser(UUID userId, NotificationType type, Map<String, Object> payload, String link, String key, Mode mode) {
        Optional<UserDirectory.UserSummary> user = users.find(userId).filter(u -> !"DISABLED".equals(u.status()));
        if (user.isEmpty()) {
            return;
        }
        Channel ch = prefs(userId).types().get(type);
        if (!ch.inApp() && !ch.email()) {
            return;
        }
        Instant now = Instant.now(clock);
        boolean isNew = true;
        if (key != null) {
            // at-least-once, concurrent delivery: serialise producers of the same (user, type, key) in this transaction
            jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?, 0))", userId + "|" + type.name() + "|" + key);
            if (mode == Mode.ONCE) {
                Integer n = jdbc.queryForObject("select count(*) from notification where user_id = ? and type = ? and dedupe_key = ?",
                        Integer.class, userId, type.name(), key);
                if (n != null && n > 0) {
                    return;
                }
            } else {
                int updated = jdbc.update("""
                        update notification set payload = ?::jsonb, link = ?, created_at = ?
                        where user_id = ? and type = ? and dedupe_key = ? and read_at is null""",
                        Json.write(payload), link, Timestamp.from(now), userId, type.name(), key);
                isNew = updated == 0;
            }
        }
        if (isNew && ch.inApp()) {
            jdbc.update("""
                    insert into notification (id, user_id, type, payload, link, dedupe_key, created_at)
                    values (?, ?, ?, ?::jsonb, ?, ?, ?)""", Ids.newId(), userId, type.name(), Json.write(payload), link, key,
                    Timestamp.from(now));
        } else if (isNew && key != null && mode == Mode.ONCE) {
            // e-mail only: remember that it was delivered so ONCE stays once
            jdbc.update("""
                    insert into notification (id, user_id, type, payload, link, dedupe_key, in_app, created_at, read_at, emailed_at)
                    values (?, ?, ?, ?::jsonb, ?, ?, false, ?, ?, ?)""", Ids.newId(), userId, type.name(), Json.write(payload), link, key,
                    Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));
        }
        if (isNew && ch.email()) {
            UserDirectory.UserSummary u = user.get();
            String loc = Locales.normalize(u.locale());
            boolean sent = mailer.sendNonEssential(Mailer.CATEGORY_NOTIFICATIONS, "notification.event", loc, u.email(), Map.of(
                    "name", u.displayName(), "title", type.sentence(loc, payload), "link", absolute(loc, link)));
            if (sent && ch.inApp() && key != null) {
                jdbc.update("update notification set emailed_at = ? where user_id = ? and type = ? and dedupe_key = ? and emailed_at is null",
                        Timestamp.from(now), userId, type.name(), key);
            }
        }
    }

    /** The condition behind a LATEST notification is gone (e.g. inbox emptied): mark it read. */
    void resolve(UUID userId, NotificationType type, String key) {
        jdbc.update("update notification set read_at = ? where user_id = ? and type = ? and dedupe_key = ? and read_at is null",
                Timestamp.from(Instant.now(clock)), userId, type.name(), key);
    }

    String absolute(String locale, String link) {
        if (link == null) {
            return appSettings.publicBaseUrl() + "/" + locale + "/panel/notifications";
        }
        return link.startsWith("http") ? link : appSettings.publicBaseUrl() + "/" + locale + link;
    }

    // ------------------------------------------------------------ reading

    Map<String, Object> list(UUID userId, boolean unreadOnly, int page, int size, String locale) {
        String filter = unreadOnly ? " and in_app and read_at is null" : " and in_app";
        Long total = jdbc.queryForObject("select count(*) from notification where user_id = ?" + filter, Long.class, userId);
        String loc = Locales.normalize(locale);
        List<Map<String, Object>> items = Rows.camel(jdbc.queryForList("""
                select id, type, payload::text as payload_json, link, created_at, read_at
                from notification where user_id = ?""" + filter + " order by created_at desc, id desc limit ? offset ?",
                userId, size, (long) page * size));
        for (Map<String, Object> m : items) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) m.get("payload");
                m.put("text", NotificationType.valueOf((String) m.get("type")).sentence(loc, payload == null ? Map.of() : payload));
            } catch (IllegalArgumentException e) {
                m.put("text", null);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("page", page);
        out.put("size", size);
        out.put("total", total == null ? 0 : total);
        out.put("unread", unread(userId));
        return out;
    }

    long unread(UUID userId) {
        Long n = jdbc.queryForObject("select count(*) from notification where user_id = ? and in_app and read_at is null", Long.class, userId);
        return n == null ? 0 : n;
    }

    @Transactional
    void markRead(UUID userId, UUID id) {
        int n = jdbc.update("update notification set read_at = coalesce(read_at, ?) where id = ? and user_id = ?",
                Timestamp.from(Instant.now(clock)), id, userId);
        if (n == 0) {
            throw new DomainException.NotFound("Notification", id);
        }
    }

    @Transactional
    int markAllRead(UUID userId) {
        return jdbc.update("update notification set read_at = ? where user_id = ? and read_at is null",
                Timestamp.from(Instant.now(clock)), userId);
    }
}
