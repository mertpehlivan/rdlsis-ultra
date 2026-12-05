package net.rdlultra.setup.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.communication.MailProbe;
import net.rdlultra.ingestion.MawProbe;
import net.rdlultra.ops.SetupOps;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.IDN;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Setup wizard beyond the institution and the first account (kurulum-yonetimi §4.2, agent-protocol §9.8): drafts that
 * survive a reload or a domain switch, ROR lookup, DNS check, domain/TLS apply through the host agent, SMTP / MAW /
 * offsite tests, and after completion a short-lived finish ticket for the summary and the first backup.
 */
@Service
class SetupWizardService {

    private static final Logger log = LoggerFactory.getLogger(SetupWizardService.class);
    static final String SECRET_PURPOSE = "setup-draft";
    static final Set<String> SECTIONS = Set.of("institution", "site", "mail", "maw", "backup", "offsite");
    static final Set<String> SKIPPABLE = Set.of("mail", "maw", "offsite");
    private static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "CANCELLED", "ROLLED_BACK", "SUBMIT_FAILED",
            "REJECTED", "EXPIRED", "WITHDRAWN");
    private static final Pattern DOMAIN = Pattern.compile("^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]$");
    private static final Pattern TIME = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");
    private static final Duration TICKET_TTL = Duration.ofHours(2);
    private static final int MAX_DRAFT_JSON = 100_000;

    private final SetupDraftStore store;
    private final SetupOps ops;
    private final AppSettingsAdmin appSettings;
    private final MailProbe mailProbe;
    private final MawProbe mawProbe;
    private final MasterKey masterKey;
    private final AuditLog audit;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final String rorBaseUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    SetupWizardService(SetupDraftStore store, SetupOps ops, AppSettingsAdmin appSettings, MailProbe mailProbe,
                       MawProbe mawProbe, MasterKey masterKey, AuditLog audit, Clock clock, PlatformTransactionManager txm,
                       @Value("${app.setup.ror-base-url:https://api.ror.org/v2}") String rorBaseUrl) {
        this.store = store;
        this.ops = ops;
        this.appSettings = appSettings;
        this.mailProbe = mailProbe;
        this.mawProbe = mawProbe;
        this.masterKey = masterKey;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
        this.rorBaseUrl = rorBaseUrl.replaceAll("/+$", "");
    }

    // ================================================================== drafts

    Map<String, Object> draft() {
        SetupDraftStore.Draft d = refreshChecks(store.load());
        return answer(d);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> saveDraft(Integer step, String section, Map<String, Object> data, Boolean skip) {
        if (step == null || step < 0 || step > 8) {
            throw invalid("step", "out_of_range");
        }
        if (section != null && !SECTIONS.contains(section)) {
            throw invalid("section", "invalid");
        }
        if (Boolean.TRUE.equals(skip) && (section == null || !SKIPPABLE.contains(section))) {
            throw invalid("skip", "not_allowed");
        }
        if (data != null && Json.write(data).length() > MAX_DRAFT_JSON) {
            throw invalid("data", "too_large");
        }
        return tx.execute(s -> {
            SetupDraftStore.Draft d = store.load();
            Map<String, Object> values = d.data();
            Map<String, Object> secrets = secrets(d);
            List<String> skipped = d.skipped();
            if (section != null && Boolean.TRUE.equals(skip)) {
                if (!skipped.contains(section)) {
                    skipped.add(section);
                }
                if ("offsite".equals(section) && values.get("backup") instanceof Map<?, ?> b) {
                    Map<String, Object> backup = new LinkedHashMap<>((Map<String, Object>) b);
                    backup.put("offsite", null);
                    values.put("backup", backup);
                    secrets.remove("offsite");
                }
            } else if (section != null && data != null && !"offsite".equals(section)) {
                Object v = data.get(section);
                if (v != null && !(v instanceof Map<?, ?>)) {
                    throw invalid(section, "invalid");
                }
                Map<String, Object> value = v == null ? null : new LinkedHashMap<>((Map<String, Object>) v);
                switch (section) {
                    case "mail" -> value = takeSecret(value, "password", secrets, "mail", "password");
                    case "maw" -> value = takeSecret(value, "apiKey", secrets, "maw", "apiKey");
                    case "backup" -> value = backupDraft(value, values, secrets, skipped);
                    default -> {
                    }
                }
                if (value == null) {
                    values.remove(section);
                } else {
                    values.put(section, value);
                }
                skipped.remove(section);
            }
            byte[] sealed = secrets.isEmpty() ? null : masterKey.sealString(Json.write(secrets), SECRET_PURPOSE);
            SetupDraftStore.Draft next = new SetupDraftStore.Draft(step, values, sealed, skipped, d.checks());
            store.save(next, clock.instant());
            if (section != null) {
                audit.record(AuditEntry.of("setup.draft", "Installation", "1")
                        .withChanges(Map.of("section", section, "step", step, "skipped", Boolean.TRUE.equals(skip))));
            }
            return answer(next);
        });
    }

    /** Moves a write-only secret out of the stored values: absent/null = keep, "" = remove, else replace. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> takeSecret(Map<String, Object> value, String field, Map<String, Object> secrets,
                                                  String group, String key) {
        if (value == null) {
            secrets.remove(group);
            return null;
        }
        value.remove(field + "Set");
        Object given = value.remove(field);
        if (given instanceof String str) {
            Map<String, Object> g = secrets.get(group) instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m)
                    : new LinkedHashMap<>();
            if (str.isEmpty()) {
                g.remove(key);
            } else {
                g.put(key, str);
            }
            if (g.isEmpty()) {
                secrets.remove(group);
            } else {
                secrets.put(group, g);
            }
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> backupDraft(Map<String, Object> value, Map<String, Object> values,
                                                   Map<String, Object> secrets, List<String> skipped) {
        if (value == null) {
            secrets.remove("offsite");
            return null;
        }
        Object off = value.get("offsite");
        if (off == null) {
            secrets.remove("offsite");
            value.put("offsite", null);
            return value;
        }
        if (!(off instanceof Map<?, ?>)) {
            throw invalid("backup.offsite", "invalid");
        }
        Map<String, Object> offsite = new LinkedHashMap<>((Map<String, Object>) off);
        offsite.remove("secretsSet");
        Object given = offsite.remove("secrets");
        Object previousKind = values.get("backup") instanceof Map<?, ?> b && b.get("offsite") instanceof Map<?, ?> o
                ? o.get("kind") : null;
        Map<String, Object> newSecrets = new LinkedHashMap<>();
        if (given instanceof Map<?, ?> g) {
            ((Map<String, Object>) g).forEach((k, v) -> {
                if (Set.of("accessKeyId", "secretAccessKey", "password", "privateKey").contains(k)
                        && v instanceof String str && !str.isEmpty()) {
                    newSecrets.put(k, str);
                }
            });
        }
        if (!newSecrets.isEmpty()) {
            secrets.put("offsite", newSecrets);
        } else if (previousKind != null && !previousKind.equals(offsite.get("kind"))) {
            secrets.remove("offsite"); // other kind: the stored credentials do not fit
        }
        value.put("offsite", offsite);
        skipped.remove("offsite");
        return value;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> secrets(SetupDraftStore.Draft d) {
        if (d.secrets() == null) {
            return new LinkedHashMap<>();
        }
        return new LinkedHashMap<>(Json.read(masterKey.openString(d.secrets(), SECRET_PURPOSE), Map.class));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> answer(SetupDraftStore.Draft d) {
        Map<String, Object> secrets = secrets(d);
        Map<String, Object> data = Json.read(Json.write(d.data()), Map.class);
        if (data.get("mail") instanceof Map<?, ?> m) {
            ((Map<String, Object>) m).put("passwordSet", group(secrets, "mail").containsKey("password"));
        }
        if (data.get("maw") instanceof Map<?, ?> m) {
            ((Map<String, Object>) m).put("apiKeySet", group(secrets, "maw").containsKey("apiKey"));
        }
        if (data.get("backup") instanceof Map<?, ?> b && b.get("offsite") instanceof Map<?, ?> o) {
            Map<String, Object> set = new LinkedHashMap<>();
            group(secrets, "offsite").keySet().forEach(k -> set.put(k, true));
            ((Map<String, Object>) o).put("secretsSet", set);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", d.step());
        m.put("skipped", d.skipped());
        m.put("data", data);
        m.put("checks", d.checks());
        Map<String, Object> host = new LinkedHashMap<>();
        host.put("serverIp", ops.serverIp());
        host.put("siteUrl", ops.siteUrl());
        host.put("agentConfigured", ops.agentConfigured());
        m.put("host", host);
        m.put("infra", ops.infrastructure());
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> group(Map<String, Object> secrets, String name) {
        return secrets.get(name) instanceof Map<?, ?> g ? (Map<String, Object>) g : Map.of();
    }

    // ================================================================== checks

    private void check(String name, boolean ok, String detail, UUID jobId, boolean pending) {
        tx.executeWithoutResult(s -> {
            SetupDraftStore.Draft d = store.load();
            d.checks().put(name, checkValue(ok, detail, jobId, pending));
            store.save(d, clock.instant());
        });
    }

    private Map<String, Object> checkValue(boolean ok, String detail, UUID jobId, boolean pending) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("ok", ok);
        c.put("skipped", false);
        c.put("at", clock.instant().toString());
        c.put("detail", detail);
        c.put("jobId", jobId == null ? null : jobId.toString());
        if (pending) {
            c.put("pending", true);
        }
        return c;
    }

    /** Settles checks whose job (domain/TLS apply, offsite test) has ended. */
    @SuppressWarnings("unchecked")
    private SetupDraftStore.Draft refreshChecks(SetupDraftStore.Draft d) {
        Map<String, Object> checks = settle(d.checks());
        if (checks == null) {
            return d;
        }
        SetupDraftStore.Draft next = new SetupDraftStore.Draft(d.step(), d.data(), d.secrets(), d.skipped(), checks);
        tx.executeWithoutResult(s -> {
            SetupDraftStore.Draft cur = store.load();
            cur.checks().putAll(checks);
            store.save(cur, clock.instant());
        });
        return next;
    }

    /** Copy of {@code checks} with ended jobs settled; null when nothing changed. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> settle(Map<String, Object> checks) {
        boolean changed = false;
        Map<String, Object> out = new LinkedHashMap<>(checks);
        for (Map.Entry<String, Object> e : checks.entrySet()) {
            if (!(e.getValue() instanceof Map<?, ?> c) || !Boolean.TRUE.equals(c.get("pending")) || c.get("jobId") == null) {
                continue;
            }
            Map<String, Object> job;
            try {
                job = ops.job(UUID.fromString(String.valueOf(c.get("jobId"))));
            } catch (RuntimeException ex) {
                continue;
            }
            String state = job == null ? "FAILED" : String.valueOf(job.get("state"));
            if (!TERMINAL.contains(state)) {
                continue;
            }
            String detail = job == null ? "job_missing" : job.get("errorCode") == null ? null : String.valueOf(job.get("errorCode"));
            out.put(e.getKey(), checkValue("SUCCEEDED".equals(state), detail, UUID.fromString(String.valueOf(c.get("jobId"))),
                    false));
            changed = true;
        }
        return changed ? out : null;
    }

    // ================================================================== institution (ROR)

    @SuppressWarnings("unchecked")
    Map<String, Object> ror(String query) {
        String q = query == null ? "" : query.strip();
        if (q.length() < 2 || q.length() > 200) {
            throw invalid("query", "invalid");
        }
        HttpResponse<String> r;
        try {
            r = http.send(HttpRequest.newBuilder(URI.create(rorBaseUrl + "/organizations?query="
                                    + URLEncoder.encode(q, StandardCharsets.UTF_8)))
                            .timeout(Duration.ofSeconds(5)).header("Accept", "application/json").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException e) {
            throw new SetupOps.AgentProblem(502, "ror_unreachable", "The ROR registry could not be reached");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SetupOps.AgentProblem(502, "ror_unreachable", "Interrupted");
        }
        if (r.statusCode() != 200) {
            throw new SetupOps.AgentProblem(502, "ror_unreachable", "The ROR registry answered HTTP " + r.statusCode());
        }
        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Object> body = Json.read(r.body(), Map.class);
        if (body.get("items") instanceof List<?> list) {
            for (Object o : list) {
                if (items.size() >= 10 || !(o instanceof Map<?, ?> org)) {
                    continue;
                }
                items.add(rorItem((Map<String, Object>) org));
            }
        }
        return Map.of("items", items);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> rorItem(Map<String, Object> org) {
        String display = null;
        String acronym = null;
        Map<String, Object> names = new LinkedHashMap<>();
        if (org.get("names") instanceof List<?> list) {
            for (Object n : list) {
                if (!(n instanceof Map<?, ?> name)) {
                    continue;
                }
                List<?> types = name.get("types") instanceof List<?> t ? t : List.of();
                Object value = name.get("value");
                if (types.contains("ror_display") && display == null) {
                    display = String.valueOf(value);
                }
                if (types.contains("acronym") && acronym == null) {
                    acronym = String.valueOf(value);
                }
                Object lang = name.get("lang");
                if ((types.contains("label") || types.contains("ror_display")) && lang instanceof String l
                        && Set.of("tr", "en", "az").contains(l) && !names.containsKey(l)) {
                    names.put(l, String.valueOf(value));
                }
            }
        }
        if (display == null && org.get("name") != null) {
            display = String.valueOf(org.get("name")); // ROR v1 shape
        }
        String country = null;
        if (org.get("locations") instanceof List<?> locs && !locs.isEmpty() && locs.getFirst() instanceof Map<?, ?> loc
                && loc.get("geonames_details") instanceof Map<?, ?> g && g.get("country_code") != null) {
            country = String.valueOf(g.get("country_code"));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", org.get("id"));
        m.put("name", display);
        m.put("names", names);
        m.put("acronym", acronym);
        m.put("country", country);
        return m;
    }

    // ================================================================== domain & TLS

    Map<String, Object> dns(String domain, String browserHost) {
        String d = domain == null ? "" : IDN.toASCII(domain.strip().toLowerCase(Locale.ROOT).replaceAll("\\.$", ""));
        if (!DOMAIN.matcher(d).matches()) {
            throw invalid("domain", "invalid");
        }
        List<String> addresses = new ArrayList<>();
        try {
            for (InetAddress a : InetAddress.getAllByName(d)) {
                addresses.add(a.getHostAddress());
            }
        } catch (UnknownHostException e) {
            // no record: matches stays false
        }
        Set<String> expected = new LinkedHashSet<>();
        if (ops.serverIp() != null && !ops.serverIp().isBlank()) {
            expected.add(ops.serverIp());
        }
        String bh = browserHost == null ? null : browserHost.replaceAll("^\\[|]$", "");
        if (bh != null && (bh.matches("^[0-9]{1,3}(?:[.][0-9]{1,3}){3}$") || bh.matches("^[0-9a-fA-F:]*:[0-9a-fA-F:.]*$"))) {
            expected.add(bh);
        }
        boolean matches = addresses.stream().anyMatch(expected::contains);
        check("dns", matches, String.join(", ", addresses), null, false);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("domain", d);
        m.put("addresses", addresses);
        m.put("expected", List.copyOf(expected));
        m.put("matches", matches);
        return m;
    }

    Map<String, Object> sitePreview(Map<String, Object> site, Map<String, Object> tls) {
        requireSiteInput(site, tls);
        return ops.previewSite(site, tls);
    }

    Map<String, Object> siteApply(Map<String, Object> site, Map<String, Object> tls, String expectSha256) {
        requireSiteInput(site, tls);
        Map<String, Object> r = ops.applySite(site, tls, expectSha256);
        UUID jobId = r.get("jobId") instanceof UUID u ? u : null;
        check("tls", false, null, jobId, true);
        audit.record(AuditEntry.of("setup.site_apply", "Installation", "1")
                .withChanges(mapOf("version", r.get("version"), "domain", site.get("domain"), "tlsMode", tls.get("mode"),
                        "jobId", jobId == null ? null : jobId.toString())));
        return r;
    }

    private static void requireSiteInput(Map<String, Object> site, Map<String, Object> tls) {
        if (site == null) {
            throw invalid("site", "required");
        }
        if (tls == null) {
            throw invalid("tls", "required");
        }
    }

    // ================================================================== e-mail, MAW, offsite tests

    Map<String, Object> mailTest(String to, AppSettingsAdmin.MailInput in, String locale) {
        String recipient = recipient(to);
        AppSettingsAdmin.MailInput given = in == null ? draftMail() : in;
        Map<String, Object> result;
        List<Map<String, String>> errors = given == null ? List.of(Map.of("field", "host", "message", "required"))
                : appSettings.validateMail(given);
        if (!errors.isEmpty()) {
            result = result(false, "invalid_settings", null, 0);
            result.put("errors", errors);
        } else {
            String password = given.password() != null ? given.password()
                    : (String) group(secrets(store.load()), "mail").get("password");
            AppSettings.Mail candidate = new AppSettings.Mail(given.host().strip(), given.port(),
                    AppSettings.Security.valueOf(given.security().strip().toUpperCase(Locale.ROOT)),
                    blankToNull(given.username()), password == null || password.isEmpty() ? null : password,
                    given.from().strip(), 0);
            MailProbe.Result r = mailProbe.sendTest(candidate, recipient, locale);
            result = result(r.ok(), r.code(), r.detail(), r.durationMs());
        }
        check("smtp", Boolean.TRUE.equals(result.get("ok")), String.valueOf(result.get("code")), null, false);
        audit.record(AuditEntry.of("setup.test", "Installation", "1").withChanges(Map.of("kind", "smtp",
                "code", result.get("code"))));
        return result;
    }

    @SuppressWarnings("unchecked")
    private AppSettingsAdmin.MailInput draftMail() {
        Object m = store.load().data().get("mail");
        if (!(m instanceof Map<?, ?> mail)) {
            return null;
        }
        Map<String, Object> v = (Map<String, Object>) mail;
        return new AppSettingsAdmin.MailInput((String) v.get("host"), v.get("port") instanceof Number n ? n.intValue() : null,
                (String) v.get("security"), (String) v.get("username"), null, (String) v.get("from"));
    }

    Map<String, Object> mawTest(AppSettingsAdmin.MawInput in) {
        AppSettingsAdmin.MawInput given = in == null ? draftMaw() : in;
        Map<String, Object> result;
        List<Map<String, String>> errors = given == null ? List.of(Map.of("field", "baseUrl", "message", "required"))
                : appSettings.validateMaw(given);
        String key = given == null ? null : given.apiKey() != null ? given.apiKey()
                : (String) group(secrets(store.load()), "maw").get("apiKey");
        if (errors.isEmpty() && (key == null || key.isEmpty())) {
            errors = List.of(Map.of("field", "apiKey", "message", "required"));
        }
        if (!errors.isEmpty()) {
            result = result(false, "invalid_settings", null, 0);
            result.put("status", 0);
            result.put("schemaVersion", null);
            result.put("errors", errors);
        } else {
            MawProbe.Result r = mawProbe.test(new AppSettings.Maw(given.baseUrl().strip(), key, 0));
            result = result(r.ok(), r.code(), r.detail(), r.durationMs());
            result.put("status", r.status());
            result.put("schemaVersion", r.schemaVersion());
        }
        check("maw", Boolean.TRUE.equals(result.get("ok")), String.valueOf(result.get("code")), null, false);
        audit.record(AuditEntry.of("setup.test", "Installation", "1").withChanges(Map.of("kind", "maw",
                "code", result.get("code"))));
        return result;
    }

    @SuppressWarnings("unchecked")
    private AppSettingsAdmin.MawInput draftMaw() {
        Object m = store.load().data().get("maw");
        return m instanceof Map<?, ?> maw ? new AppSettingsAdmin.MawInput((String) ((Map<String, Object>) maw).get("baseUrl"), null)
                : null;
    }

    /** Stores the draft offsite target in the backup settings and starts its write-read test. */
    @SuppressWarnings("unchecked")
    Map<String, Object> offsiteTest() {
        SetupDraftStore.Draft d = store.load();
        Map<String, Object> offsite = d.data().get("backup") instanceof Map<?, ?> b && b.get("offsite") instanceof Map<?, ?> o
                ? (Map<String, Object>) o : null;
        if (offsite == null) {
            throw invalid("backup.offsite", "required");
        }
        Map<String, String> secrets = new LinkedHashMap<>();
        group(secrets(d), "offsite").forEach((k, v) -> secrets.put(k, String.valueOf(v)));
        ops.saveOffsite(offsite, secrets.isEmpty() ? null : secrets);
        UUID jobId = ops.testOffsite();
        check("offsite", false, null, jobId, true);
        audit.record(AuditEntry.of("setup.test", "Installation", "1").withChanges(Map.of("kind", "offsite",
                "jobId", jobId.toString())));
        return Map.of("jobId", jobId);
    }

    Map<String, Object> job(UUID id) {
        Map<String, Object> j = ops.job(id);
        if (j == null) {
            throw new DomainException.NotFound("SetupJob", id);
        }
        return j;
    }

    // ================================================================== completion

    record Finish(String ticket, Map<String, Object> checks, String siteUrl, UUID configJobId) {
    }

    /**
     * After the installation was completed: the drafts become settings (mail/MAW → application settings, backup time
     * and retention → a new infrastructure version, the offsite target → backup settings), the draft is deleted and a
     * finish ticket is issued. Every step is best effort: a failure is recorded as a check, never undoes the setup.
     */
    @SuppressWarnings("unchecked")
    Finish afterCompletion(UUID adminId) {
        SetupDraftStore.Draft d = refreshChecks(store.load());
        Map<String, Object> secrets = secrets(d);
        Map<String, Object> checks = new LinkedHashMap<>(d.checks());
        Map<String, Object> data = d.data();
        if (!d.skipped().contains("mail") && data.get("mail") instanceof Map<?, ?> m && ((Map<String, Object>) m).get("host") != null) {
            Map<String, Object> v = (Map<String, Object>) m;
            String pw = (String) group(secrets, "mail").get("password");
            best("mailSave", checks, () -> appSettings.saveMail(new AppSettingsAdmin.MailInput((String) v.get("host"),
                    v.get("port") instanceof Number n ? n.intValue() : null, (String) v.get("security"),
                    (String) v.get("username"), pw, (String) v.get("from")), adminId,
                    AppSettingsAdmin.SETUP, "setup wizard"));
        }
        if (!d.skipped().contains("maw") && data.get("maw") instanceof Map<?, ?> m && ((Map<String, Object>) m).get("baseUrl") != null) {
            String key = (String) group(secrets, "maw").get("apiKey");
            best("mawSave", checks, () -> appSettings.saveMaw(new AppSettingsAdmin.MawInput(
                    (String) ((Map<String, Object>) m).get("baseUrl"), key), adminId,
                    AppSettingsAdmin.SETUP, "setup wizard"));
        }
        UUID configJob = null;
        if (data.get("backup") instanceof Map<?, ?> b) {
            Map<String, Object> backup = (Map<String, Object>) b;
            Object time = backup.get("time");
            Object retention = backup.get("retentionDays");
            if (time instanceof String t && TIME.matcher(t).matches() && retention instanceof Number n) {
                try {
                    configJob = ops.applyBackupPolicy(t, n.intValue());
                } catch (RuntimeException e) {
                    log.warn("setup: backup policy could not be applied ({})", e.getMessage());
                    checks.put("backupPolicy", checkValue(false, code(e), null, false));
                }
            }
            if (backup.get("offsite") instanceof Map<?, ?> o && !d.skipped().contains("offsite") && !ops.offsiteStored()) {
                Map<String, String> sec = new LinkedHashMap<>();
                group(secrets, "offsite").forEach((k, v) -> sec.put(k, String.valueOf(v)));
                best("offsiteSave", checks, () -> {
                    ops.saveOffsite((Map<String, Object>) o, sec.isEmpty() ? null : sec);
                    return null;
                });
            }
        }
        for (String s : d.skipped()) {
            String name = switch (s) {
                case "mail" -> "smtp";
                default -> s;
            };
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("ok", false);
            c.put("skipped", true);
            c.put("at", clock.instant().toString());
            checks.put(name, c);
        }
        String siteUrl = ops.siteUrl();
        if (siteUrl != null) {
            // the institution was created just now, usually with the address the browser used (https://<server-ip>);
            // follow the configured site when the public base URL is empty or still that installation address
            String ip = ops.serverIp();
            String ipSite = ip == null || ip.isBlank() ? null : "https://" + (ip.contains(":") ? "[" + ip + "]" : ip);
            appSettings.followSite(ipSite, siteUrl);
        }
        byte[] raw = new byte[32];
        new java.security.SecureRandom().nextBytes(raw);
        String ticket = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        UUID cj = configJob;
        tx.executeWithoutResult(s -> {
            store.saveFinish(Hashing.sha256Hex(ticket), clock.instant().plus(TICKET_TTL), checks, cj);
            store.delete();
        });
        return new Finish(ticket, checks, siteUrl, configJob);
    }

    private void best(String name, Map<String, Object> checks, java.util.function.Supplier<Object> step) {
        try {
            step.get();
        } catch (RuntimeException e) {
            log.warn("setup: {} failed ({})", name, e.getMessage());
            checks.put(name, checkValue(false, code(e), null, false));
        }
    }

    private static String code(RuntimeException e) {
        return e instanceof DomainException de ? de.getCode() : e.getClass().getSimpleName();
    }

    // ================================================================== finish ticket

    /** True when {@code ticket} is the current, unexpired finish ticket. */
    boolean ticketValid(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return false;
        }
        return store.finish().filter(f -> f.ticketHash() != null && f.expiresAt() != null
                        && clock.instant().isBefore(f.expiresAt()))
                .map(f -> Hashing.constantTimeEquals(f.ticketHash(), Hashing.sha256Hex(ticket))).orElse(false);
    }

    Map<String, Object> summary() {
        SetupDraftStore.Finish f = store.finish().orElseThrow(() -> new DomainException.Forbidden("setup_ticket_invalid",
                "Invalid or expired finish ticket"));
        Map<String, Object> checks = settle(f.summary());
        if (checks != null) {
            store.saveSummary(checks);
        } else {
            checks = f.summary();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("checks", checks);
        m.put("siteUrl", ops.siteUrl());
        m.put("firstBackup", jobRef(f.firstBackupJob()));
        m.put("configJob", jobRef(f.configJob()));
        return m;
    }

    private Map<String, Object> jobRef(UUID id) {
        if (id == null) {
            return null;
        }
        Map<String, Object> j = null;
        try {
            j = ops.job(id);
        } catch (RuntimeException e) {
            log.debug("setup: job {} not readable ({})", id, e.getMessage());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jobId", id);
        m.put("state", j == null ? null : j.get("state"));
        return m;
    }

    Map<String, Object> firstBackup() {
        UUID id = tx.execute(s -> {
            if (!store.lockFirstBackupFree()) {
                throw new DomainException.Conflict("first_backup_started", "The first backup was already started");
            }
            UUID job = ops.firstBackup();
            store.setFirstBackup(job);
            return job;
        });
        audit.record(AuditEntry.of("setup.first_backup", "Installation", "1").withChanges(Map.of("jobId", id.toString())));
        return Map.of("jobId", id);
    }

    // ================================================================== helpers

    private static Map<String, Object> result(boolean ok, String code, String detail, long durationMs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("code", code);
        m.put("detail", detail);
        m.put("durationMs", durationMs);
        return m;
    }

    static String recipient(String to) {
        try {
            if (to == null || to.isBlank() || to.length() > 254) {
                throw new jakarta.mail.internet.AddressException();
            }
            jakarta.mail.internet.InternetAddress a = new jakarta.mail.internet.InternetAddress(to.strip(), true);
            if (a.getPersonal() != null || !a.getAddress().contains("@")) {
                throw new jakarta.mail.internet.AddressException();
            }
            return a.getAddress();
        } catch (jakarta.mail.internet.AddressException e) {
            throw invalid("to", "invalid");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static DomainException.Invalid invalid(String field, String message) {
        return new DomainException.Invalid("invalid_settings", field + ": " + message,
                List.of(Map.of("field", field, "message", message)));
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put((String) kv[i], kv[i + 1]);
            }
        }
        return m;
    }
}
