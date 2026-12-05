package net.rdlultra.platform.internal;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Application settings in {@code app_setting} (V29): mail, MAW, general. Secrets are sealed with the KEK and leave
 * this class unsealed only inside {@link AppSettings.Mail} / {@link AppSettings.Maw} for the transports. Reads are
 * cached per section (refreshed after a save commits, and at the latest after {@link #TTL} so that several API
 * replicas converge). A missing section is seeded once from the environment / properties at start-up (§3: seeds
 * only).
 */
@Service
@Order(5)
class AppSettingsService implements AppSettings, AppSettingsAdmin, ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AppSettingsService.class);
    static final Duration TTL = Duration.ofSeconds(30);
    static final List<String> SECTIONS = List.of("mail", "maw", "general");
    private static final Pattern HOST = Pattern.compile("^(?=.{1,253}$)[A-Za-z0-9]([A-Za-z0-9-]{0,62})(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,62}))*$|^\\[?[0-9a-fA-F:.]{2,45}]?$");
    private static final Pattern NO_SPACE = Pattern.compile("^\\S{1,500}$");

    private final JdbcTemplate jdbc;
    private final MasterKey masterKey;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final InstitutionSettingsRepository institutions;
    private final Clock clock;
    private final Seeds seeds;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    /** First-boot seeds (environment via application.yml); never read again once a section exists. */
    record Seeds(String smtpHost, Integer smtpPort, String smtpUsername, String smtpPassword, String smtpSecurity,
                 String mailFrom, String mawBaseUrl, String mawApiKey, Duration sessionTimeout, String mfaPolicy,
                 String publicBaseUrl) {
    }

    private record Cached(Row row, Instant loadedAt) {
    }

    record Row(String section, Map<String, Object> value, byte[] secret, int version, String source, Instant updatedAt,
               UUID updatedBy, String updatedByName) {
    }

    AppSettingsService(JdbcTemplate jdbc, MasterKey masterKey, AuditLog audit, ApplicationEventPublisher events,
                       InstitutionSettingsRepository institutions, Clock clock,
                       @Value("${spring.mail.host:}") String smtpHost,
                       @Value("${spring.mail.port:0}") Integer smtpPort,
                       @Value("${spring.mail.username:}") String smtpUsername,
                       @Value("${spring.mail.password:}") String smtpPassword,
                       @Value("${app.mail.security:}") String smtpSecurity,
                       @Value("${app.mail.from:}") String mailFrom,
                       @Value("${app.maw.base-url:}") String mawBaseUrl,
                       @Value("${app.maw.api-key:}") String mawApiKey,
                       @Value("${spring.session.timeout:8h}") Duration sessionTimeout,
                       @Value("${app.security.mfa-policy:privileged}") String mfaPolicy,
                       @Value("${app.public-base-url:http://localhost:3000}") String publicBaseUrl) {
        this.jdbc = jdbc;
        this.masterKey = masterKey;
        this.audit = audit;
        this.events = events;
        this.institutions = institutions;
        this.clock = clock;
        this.seeds = new Seeds(smtpHost, smtpPort, smtpUsername, smtpPassword, smtpSecurity, mailFrom, mawBaseUrl, mawApiKey,
                sessionTimeout, mfaPolicy, publicBaseUrl);
    }

    // ================================================================== seeds

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seed();
    }

    /** Inserts every missing section from the seeds (idempotent; concurrent replicas: first insert wins). */
    void seed() {
        Instant now = clock.instant();
        if (row("mail") == null) {
            String security = seeds.smtpSecurity() == null || seeds.smtpSecurity().isBlank()
                    ? defaultSecurity(seeds.smtpPort()) : seeds.smtpSecurity().strip().toLowerCase(Locale.ROOT);
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("host", blankToNull(seeds.smtpHost()));
            v.put("port", seeds.smtpPort() == null || seeds.smtpPort() <= 0 ? 587 : seeds.smtpPort());
            v.put("security", List.of("starttls", "tls", "none").contains(security) ? security : "none");
            v.put("username", blankToNull(seeds.smtpUsername()));
            v.put("from", blankToNull(seeds.mailFrom()));
            Map<String, String> secret = new LinkedHashMap<>();
            if (seeds.smtpPassword() != null && !seeds.smtpPassword().isBlank()) {
                secret.put("password", seeds.smtpPassword());
            }
            insertSeed("mail", v, secret, now);
        }
        if (row("maw") == null) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("baseUrl", blankToNull(seeds.mawBaseUrl()));
            Map<String, String> secret = new LinkedHashMap<>();
            if (seeds.mawApiKey() != null && !seeds.mawApiKey().isBlank()) {
                secret.put("apiKey", seeds.mawApiKey());
            }
            insertSeed("maw", v, secret, now);
        }
        if (row("general") == null) {
            long minutes = seeds.sessionTimeout() == null ? 480 : seeds.sessionTimeout().toMinutes();
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("sessionIdleMinutes", (int) Math.clamp(minutes, 15, 1440));
            v.put("mfaPolicy", "all".equals(seeds.mfaPolicy()) ? "all" : "privileged");
            insertSeed("general", v, Map.of(), now);
        }
    }

    private void insertSeed(String section, Map<String, Object> value, Map<String, String> secret, Instant now) {
        byte[] sealed = secret.isEmpty() ? null : masterKey.sealString(Json.write(secret), purpose(section));
        int n = jdbc.update("""
                insert into app_setting (section, value, secret, version, source, updated_at) values (?, ?::jsonb, ?, 1, 'seed', ?)
                on conflict (section) do nothing""", section, Json.write(value), sealed, Timestamp.from(now));
        if (n > 0) {
            jdbc.update("""
                    insert into app_setting_history (section, version, value, secret_changed, source, reason, updated_at)
                    values (?, 1, ?::jsonb, ?, 'seed', 'first-boot seed from the environment', ?)""",
                    section, Json.write(value), sealed != null, Timestamp.from(now));
            log.info("Application settings: section {} seeded from the environment (later environment values are ignored)", section);
        }
    }

    static String defaultSecurity(Integer port) {
        if (port != null && port == 465) {
            return "tls";
        }
        return port != null && port == 587 ? "starttls" : "none";
    }

    // ================================================================== reads (AppSettings)

    @Override
    public Mail mail() {
        Row r = cached("mail");
        if (r == null) {
            return new Mail(null, 0, Security.NONE, null, null, null, 0);
        }
        Map<String, String> s = secrets(r);
        return new Mail(str(r.value().get("host")), intOf(r.value().get("port"), 587),
                Security.valueOf(Objects.requireNonNullElse(str(r.value().get("security")), "none").toUpperCase(Locale.ROOT)),
                str(r.value().get("username")), s.get("password"), str(r.value().get("from")), r.version());
    }

    @Override
    public Maw maw() {
        Row r = cached("maw");
        if (r == null) {
            return new Maw(null, null, 0);
        }
        return new Maw(str(r.value().get("baseUrl")), secrets(r).get("apiKey"), r.version());
    }

    @Override
    public General general() {
        Row r = cached("general");
        if (r == null) {
            return new General(480, "privileged", 0);
        }
        return new General(intOf(r.value().get("sessionIdleMinutes"), 480),
                Objects.requireNonNullElse(str(r.value().get("mfaPolicy")), "privileged"), r.version());
    }

    @Override
    public String publicBaseUrl() {
        String v = institutions.findCurrent().map(InstitutionSettings::toView)
                .map(i -> i.publicBaseUrl()).filter(s -> s != null && !s.isBlank()).orElse(seeds.publicBaseUrl());
        return v == null ? "http://localhost:3000" : v.replaceAll("/+$", "");
    }

    private Row cached(String section) {
        Cached c = cache.get(section);
        if (c != null && c.loadedAt().plus(TTL).isAfter(clock.instant())) {
            return c.row();
        }
        Row r = row(section);
        if (r != null) {
            cache.put(section, new Cached(r, clock.instant()));
        }
        return r;
    }

    Row row(String section) {
        return jdbc.query("""
                        select s.section, s.value::text, s.secret, s.version, s.source, s.updated_at, s.updated_by, u.display_name
                        from app_setting s left join user_account u on u.id = s.updated_by where s.section = ?""",
                (rs, i) -> new Row(rs.getString(1), readMap(rs.getString(2)), rs.getBytes(3), rs.getInt(4), rs.getString(5),
                        rs.getTimestamp(6).toInstant(), rs.getObject(7, UUID.class), rs.getString(8)), section)
                .stream().findFirst().orElse(null);
    }

    private Map<String, String> secrets(Row r) {
        if (r.secret() == null) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        Map<String, String> m = Json.read(masterKey.openString(r.secret(), purpose(r.section())), Map.class);
        return m;
    }

    static String purpose(String section) {
        return "app-setting-" + section;
    }

    // ================================================================== admin (AppSettingsAdmin)

    @Override
    @Transactional(readOnly = true)
    public Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mail", mailView());
        m.put("maw", mawView());
        m.put("general", generalView());
        return m;
    }

    private Map<String, Object> meta(Row r, Map<String, Object> m) {
        m.put("version", r == null ? null : r.version());
        m.put("updatedAt", r == null ? null : r.updatedAt());
        m.put("updatedByName", r == null ? null : r.updatedByName());
        m.put("source", r == null ? null : r.source());
        return m;
    }

    private Map<String, Object> mailView() {
        Row r = row("mail");
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> v = r == null ? Map.of() : r.value();
        m.put("host", v.get("host"));
        m.put("port", v.get("port"));
        m.put("security", v.get("security"));
        m.put("username", v.get("username"));
        m.put("from", v.get("from"));
        m.put("passwordSet", r != null && secrets(r).get("password") != null);
        return meta(r, m);
    }

    private Map<String, Object> mawView() {
        Row r = row("maw");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("baseUrl", r == null ? null : r.value().get("baseUrl"));
        m.put("apiKeySet", r != null && secrets(r).get("apiKey") != null);
        return meta(r, m);
    }

    private Map<String, Object> generalView() {
        Row r = row("general");
        General g = general();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("publicBaseUrl", institutions.findCurrent().map(s -> s.toView().publicBaseUrl()).orElse(null));
        m.put("sessionIdleMinutes", g.sessionIdleMinutes());
        m.put("mfaPolicy", g.mfaPolicy());
        return meta(r, m);
    }

    @Override
    @Transactional
    public Map<String, Object> saveMail(MailInput in, UUID actor, String source, String reason) {
        throwIfInvalid(validateMail(in));
        Row cur = row("mail");
        Map<String, String> secret = new LinkedHashMap<>(cur == null ? Map.of() : secrets(cur));
        boolean secretChanged = applySecret(secret, "password", in.password());
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("host", blankToNull(in.host()));
        v.put("port", in.port());
        v.put("security", in.security().strip().toLowerCase(Locale.ROOT));
        v.put("username", blankToNull(in.username()));
        v.put("from", blankToNull(in.from()));
        save("mail", cur, v, secret, secretChanged, actor, source, reason, "settings.mail.update", "passwordChanged");
        return mailView();
    }

    @Override
    @Transactional
    public Map<String, Object> saveMaw(MawInput in, UUID actor, String source, String reason) {
        throwIfInvalid(validateMaw(in));
        Row cur = row("maw");
        Map<String, String> secret = new LinkedHashMap<>(cur == null ? Map.of() : secrets(cur));
        boolean secretChanged = applySecret(secret, "apiKey", in.apiKey());
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("baseUrl", blankToNull(stripSlash(in.baseUrl())));
        save("maw", cur, v, secret, secretChanged, actor, source, reason, "settings.maw.update", "apiKeyChanged");
        return mawView();
    }

    @Override
    @Transactional
    public Map<String, Object> saveGeneral(GeneralInput in, UUID actor, String source, String reason) {
        List<Map<String, String>> errors = new ArrayList<>();
        String url = in.publicBaseUrl() == null ? null : stripSlash(in.publicBaseUrl().strip());
        if (url != null && !url.isEmpty() && !validBaseUrl(url)) {
            errors.add(err("publicBaseUrl", "invalid_url"));
        }
        if (in.sessionIdleMinutes() == null || in.sessionIdleMinutes() < 15 || in.sessionIdleMinutes() > 1440) {
            errors.add(err("sessionIdleMinutes", "out_of_range"));
        }
        if (!"privileged".equals(in.mfaPolicy()) && !"all".equals(in.mfaPolicy())) {
            errors.add(err("mfaPolicy", "invalid"));
        }
        throwIfInvalid(errors);
        Row cur = row("general");
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("sessionIdleMinutes", in.sessionIdleMinutes());
        v.put("mfaPolicy", in.mfaPolicy());
        boolean sectionChanged = cur == null || !v.equals(cur.value());
        if (sectionChanged) {
            save("general", cur, v, Map.of(), false, actor, source, reason, "settings.general.update", null);
        }
        if (url != null) {
            institutions.findCurrent().ifPresent(s -> {
                String before = s.toView().publicBaseUrl();
                String after = url.isEmpty() ? null : url;
                if (!Objects.equals(before, after)) {
                    s.setPublicBaseUrl(after);
                    Map<String, Object> ch = new LinkedHashMap<>();
                    ch.put("publicBaseUrl", java.util.Arrays.asList(before, after));
                    audit.record(AuditEntry.of("settings.general.update", "AppSetting", "general").withChanges(ch)
                            .withReason(reason));
                    events.publishEvent(new Changed("general", cur == null ? 1 : cur.version()));
                }
            });
        }
        return generalView();
    }

    @Override
    @Transactional
    public boolean followSite(String previousSiteUrl, String newSiteUrl) {
        if (newSiteUrl == null || newSiteUrl.isBlank()) {
            return false;
        }
        return institutions.findCurrent().map(s -> {
            String cur = s.toView().publicBaseUrl();
            String now = stripSlash(newSiteUrl);
            boolean follows = cur == null || cur.isBlank() || stripSlash(cur).equals(stripSlash(previousSiteUrl));
            if (!follows || stripSlash(Objects.requireNonNullElse(cur, "")).equals(now)) {
                return false;
            }
            s.setPublicBaseUrl(now);
            audit.record(AuditEntry.of("settings.general.follow_site", "AppSetting", "general")
                    .withChanges(Map.of("publicBaseUrl", java.util.Arrays.asList(cur, now))));
            return true;
        }).orElse(false);
    }

    private void save(String section, Row cur, Map<String, Object> value, Map<String, String> secret, boolean secretChanged,
                      UUID actor, String source, String reason, String auditAction, String secretFlag) {
        String src = List.of(PANEL, SETUP, IMPORT).contains(source) ? source : PANEL;
        int version = cur == null ? 1 : cur.version() + 1;
        byte[] sealed = secret.isEmpty() ? null : masterKey.sealString(Json.write(secret), purpose(section));
        Instant now = clock.instant();
        jdbc.update("""
                insert into app_setting (section, value, secret, version, source, updated_at, updated_by)
                values (?, ?::jsonb, ?, ?, ?, ?, ?)
                on conflict (section) do update set value = excluded.value, secret = excluded.secret, version = excluded.version,
                    source = excluded.source, updated_at = excluded.updated_at, updated_by = excluded.updated_by""",
                section, Json.write(value), sealed, version, src, Timestamp.from(now), actor);
        String r = reason == null || reason.isBlank() ? null : limit(reason.strip(), 1000);
        jdbc.update("""
                insert into app_setting_history (section, version, value, secret_changed, source, reason, updated_at, updated_by)
                values (?, ?, ?::jsonb, ?, ?, ?, ?, ?)""", section, version, Json.write(value), secretChanged, src, r,
                Timestamp.from(now), actor);
        Map<String, Object> changes = new LinkedHashMap<>();
        Map<String, Object> before = cur == null ? Map.of() : cur.value();
        for (String k : value.keySet()) {
            if (!Objects.equals(before.get(k), value.get(k))) {
                changes.put(k, java.util.Arrays.asList(before.get(k), value.get(k)));
            }
        }
        if (secretFlag != null && secretChanged) {
            changes.put(secretFlag, true);
        }
        changes.put("version", version);
        changes.put("source", src);
        audit.record(AuditEntry.of(auditAction, "AppSetting", section).withChanges(changes).withReason(r));
        events.publishEvent(new Changed(section, version));
        invalidateAfterCommit(section);
    }

    private void invalidateAfterCommit(String section) {
        cache.remove(section);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.remove(section);
                }
            });
        }
    }

    /** null keeps, "" removes, anything else replaces; true when the stored value changed. */
    private static boolean applySecret(Map<String, String> secret, String key, String input) {
        if (input == null) {
            return false;
        }
        if (input.isEmpty()) {
            return secret.remove(key) != null;
        }
        return !input.equals(secret.put(key, input));
    }

    @Override
    @Transactional(readOnly = true)
    public Mail candidateMail(MailInput in) {
        throwIfInvalid(validateMail(in));
        Row cur = row("mail");
        String password = in.password() == null ? (cur == null ? null : secrets(cur).get("password"))
                : in.password().isEmpty() ? null : in.password();
        return new Mail(in.host().strip(), in.port(), Security.valueOf(in.security().strip().toUpperCase(Locale.ROOT)),
                blankToNull(in.username()), password, blankToNull(in.from()), 0);
    }

    @Override
    @Transactional(readOnly = true)
    public Maw candidateMaw(MawInput in) {
        throwIfInvalid(validateMaw(in));
        Row cur = row("maw");
        String key = in.apiKey() == null ? (cur == null ? null : secrets(cur).get("apiKey"))
                : in.apiKey().isEmpty() ? null : in.apiKey();
        return new Maw(stripSlash(in.baseUrl().strip()), key, 0);
    }

    @Override
    public List<Map<String, String>> validateMail(MailInput in) {
        List<Map<String, String>> e = new ArrayList<>();
        if (in == null) {
            return List.of(err("mail", "required"));
        }
        if (in.host() == null || in.host().isBlank() || !HOST.matcher(in.host().strip()).matches()) {
            e.add(err("host", in.host() == null || in.host().isBlank() ? "required" : "invalid_host"));
        }
        if (in.port() == null || in.port() < 1 || in.port() > 65535) {
            e.add(err("port", "out_of_range"));
        }
        if (in.security() == null || !List.of("starttls", "tls", "none").contains(in.security().strip().toLowerCase(Locale.ROOT))) {
            e.add(err("security", "invalid"));
        }
        if (in.username() != null && in.username().length() > 254) {
            e.add(err("username", "too_long"));
        }
        if (in.password() != null && in.password().length() > 500) {
            e.add(err("password", "too_long"));
        }
        if (in.from() == null || in.from().isBlank()) {
            e.add(err("from", "required"));
        } else {
            try {
                InternetAddress a = new InternetAddress(in.from().strip(), true);
                if (a.getAddress() == null || !a.getAddress().contains("@") || in.from().length() > 320) {
                    e.add(err("from", "invalid_email"));
                }
            } catch (AddressException ex) {
                e.add(err("from", "invalid_email"));
            }
        }
        return e;
    }

    @Override
    public List<Map<String, String>> validateMaw(MawInput in) {
        List<Map<String, String>> e = new ArrayList<>();
        if (in == null || in.baseUrl() == null || in.baseUrl().isBlank()) {
            e.add(err("baseUrl", "required"));
        } else if (!validBaseUrl(stripSlash(in.baseUrl().strip())) || in.baseUrl().length() > 500) {
            e.add(err("baseUrl", "invalid_url"));
        }
        if (in != null && in.apiKey() != null && !in.apiKey().isEmpty() && !NO_SPACE.matcher(in.apiKey()).matches()) {
            e.add(err("apiKey", "invalid"));
        }
        return e;
    }

    /** http(s) URL with a host, without credentials, query or fragment. */
    static boolean validBaseUrl(String url) {
        try {
            URI u = new URI(url);
            return ("https".equals(u.getScheme()) || "http".equals(u.getScheme())) && u.getHost() != null
                    && u.getRawUserInfo() == null && u.getRawQuery() == null && u.getRawFragment() == null && url.length() <= 500;
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<Map<String, Object>> history(String section, int limit) {
        if (section != null && !SECTIONS.contains(section)) {
            throw new DomainException.Invalid("invalid_section", "Unknown settings section");
        }
        return jdbc.query("""
                        select h.section, h.version, h.value::text, h.secret_changed, h.updated_at, u.display_name, h.source, h.reason
                        from app_setting_history h left join user_account u on u.id = h.updated_by
                        where (?::text is null or h.section = ?) order by h.updated_at desc, h.id desc limit ?""",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("section", rs.getString(1));
                    m.put("version", rs.getInt(2));
                    m.put("value", readMap(rs.getString(3)));
                    m.put("secretChanged", rs.getBoolean(4));
                    m.put("updatedAt", rs.getTimestamp(5).toInstant());
                    m.put("updatedByName", rs.getString(6));
                    m.put("source", rs.getString(7));
                    m.put("reason", rs.getString(8));
                    return m;
                }, section, section, Math.clamp(limit, 1, 200));
    }

    // ================================================================== helpers

    private static void throwIfInvalid(List<Map<String, String>> errors) {
        if (!errors.isEmpty()) {
            throw new DomainException.Invalid("invalid_settings", errors.stream().map(m -> m.get("field") + ": " + m.get("message"))
                    .reduce((a, b) -> a + "; " + b).orElse("invalid"), errors);
        }
    }

    private static Map<String, String> err(String field, String message) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("field", field);
        m.put("message", message);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMap(String json) {
        return json == null ? new LinkedHashMap<>() : new LinkedHashMap<>(Json.read(json, Map.class));
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static int intOf(Object o, int def) {
        return o instanceof Number n ? n.intValue() : def;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String stripSlash(String s) {
        return s == null ? null : s.replaceAll("/+$", "");
    }

    private static String limit(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
