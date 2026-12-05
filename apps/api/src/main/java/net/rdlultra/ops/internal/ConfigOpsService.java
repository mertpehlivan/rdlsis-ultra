package net.rdlultra.ops.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.ops.OpsEvents;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Infrastructure settings (kurulum-yonetimi §3, agent-protocol §5.5 / §9.7): versions in {@code ops_setting}, preview
 * through {@code config.render}, apply through the {@code config.apply} job, history, revert, settings package export
 * and import analysis. The agent renders, validates, writes, recreates, runs the health gate and rolls back; the API
 * keeps the versions and their outcome.
 */
@Service
class ConfigOpsService {

    private static final Logger log = LoggerFactory.getLogger(ConfigOpsService.class);
    static final String APPLY = "config.apply";
    static final int PACK_FORMAT = 1;
    static final String PACK_KIND = "rdlultra.settings";
    static final String MIN_APP_VERSION = "0.3.0";
    private static final Duration RENDER_TIMEOUT = Duration.ofSeconds(45);
    private static final Set<String> TOP_LEVEL = Set.of("site", "tls", "proxy", "backup", "resources", "fleet");
    /** system = the API itself (O8: the earlier heartbeat decision carried into the settings). */
    private static final Set<String> SOURCES = Set.of("panel", "setup", "revert", "import", "system");

    private final AgentClient agent;
    private final OpsService ops;
    private final ConfigStore store;
    private final OpsStore jobs;
    private final AuditLog audit;
    private final AppSettingsAdmin appSettings;
    private final InstitutionInfo institution;
    private final TransactionTemplate tx;
    private final RateLimiter rateLimiter;
    private final Clock clock;
    private final boolean mfaRequired;
    private volatile String lastServerIp;

    ConfigOpsService(AgentClient agent, OpsService ops, ConfigStore store, OpsStore jobs, AuditLog audit,
                     AppSettingsAdmin appSettings, InstitutionInfo institution, TransactionTemplate tx,
                     RateLimiter rateLimiter, Clock clock,
                     @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired) {
        this.agent = agent;
        this.ops = ops;
        this.store = store;
        this.jobs = jobs;
        this.audit = audit;
        this.appSettings = appSettings;
        this.institution = institution;
        this.tx = tx;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.mfaRequired = mfaRequired;
    }

    // ================================================================== overview

    /** §9.7 GET config. */
    Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        JsonNode current = null;
        String error = null;
        if (agent.configured()) {
            try {
                current = agent.get("/v1/config", Map.of());
            } catch (AgentException e) {
                error = e.apiCode();
            }
        }
        m.put("agentError", error);
        if (current != null) {
            seedIfEmpty(current);
            lastServerIp = OpsService.text(current.path("host"), "serverIp");
            adoptMigrated(current);
        }
        reconcile();
        ConfigStore.Version active = store.active().orElse(null);
        m.put("active", active == null ? null : active.view(true));
        m.put("agent", current);
        m.put("drift", active != null && current != null && drift(active, current));
        m.put("pending", store.applying().map(v -> v.view(true)).orElse(null));
        m.put("defaults", defaults());
        Map<String, Object> host = new LinkedHashMap<>();
        host.put("serverIp", lastServerIp);
        m.put("host", host);
        return m;
    }

    /** The installation's settings differ from the active version (someone used the host CLI, or an older restore). */
    @SuppressWarnings("unchecked")
    static boolean drift(ConfigStore.Version active, JsonNode current) {
        int agentVersion = current.path("settingsVersion").asInt(0);
        if (agentVersion > 0) {
            return agentVersion != active.version();
        }
        Map<String, Object> agentSettings = Json.read(current.path("settings").toString(), Map.class);
        return !Json.MAPPER.valueToTree(agentSettings).equals(Json.MAPPER.valueToTree(active.settings()));
    }

    /** First read: version 1 = the installed configuration (agent config.current), state INSTALLED, source install. */
    @SuppressWarnings("unchecked")
    void seedIfEmpty(JsonNode current) {
        if (store.count() > 0 || current == null || !current.path("settings").isObject()) {
            return;
        }
        Map<String, Object> settings = Json.read(current.path("settings").toString(), Map.class);
        tx.executeWithoutResult(s -> {
            if (store.insert(1, settings, ConfigStore.INSTALLED, "install", "installed configuration ("
                    + OpsService.text(current, "source") + ")", null, null, clock.instant(), clock.instant())) {
                audit.record(AuditEntry.of("ops.config.seed", "OpsSetting", "1")
                        .withChanges(Map.of("source", String.valueOf(OpsService.text(current, "source")))));
            }
        });
    }

    /**
     * O7 migration package restored with a new domain ({@code install.sh --restore --domain}): the target host wrote
     * settings version n+1 (source "migration") over the restored database's version n. That version is adopted as
     * INSTALLED (source import) so that the panel does not report drift, and URLs that followed the old site address
     * follow the new one.
     */
    @SuppressWarnings("unchecked")
    void adoptMigrated(JsonNode current) {
        int agentVersion = current.path("settingsVersion").asInt(0);
        if (!"migration".equals(OpsService.text(current, "source")) || !current.path("settings").isObject()) {
            return;
        }
        ConfigStore.Version active = store.active().orElse(null);
        if (active == null || agentVersion <= active.version() || store.applying().isPresent()) {
            return;
        }
        Map<String, Object> settings = Json.read(current.path("settings").toString(), Map.class);
        String previousSite = siteUrl(active.settings(), lastServerIp);
        boolean adopted = Boolean.TRUE.equals(tx.execute(s -> {
            if (!store.insert(agentVersion, settings, ConfigStore.INSTALLED, "import",
                    "settings of the migrated installation (install.sh --restore)", null, null, clock.instant(), clock.instant())) {
                return false;
            }
            store.supersedeBefore(agentVersion);
            audit.record(AuditEntry.of("ops.config.adopted", "OpsSetting", String.valueOf(agentVersion))
                    .withChanges(mapOf("source", "migration", "previousVersion", active.version())));
            return true;
        }));
        String newSite = siteUrl(settings, lastServerIp);
        if (adopted && newSite != null && !Objects.equals(previousSite, newSite)) {
            appSettings.followSite(previousSite, newSite);
        }
    }

    /** Settings of the active version, seeding it from the agent when none exists yet; null without either. */
    ConfigStore.Version activeOrSeed() {
        ConfigStore.Version v = store.active().orElse(null);
        if (v == null && agent.configured()) {
            try {
                JsonNode current = agent.get("/v1/config", Map.of());
                lastServerIp = OpsService.text(current.path("host"), "serverIp");
                seedIfEmpty(current);
                adoptMigrated(current);
            } catch (AgentException e) {
                log.info("config: agent config.current unavailable ({})", e.apiCode());
            }
            v = store.active().orElse(null);
        }
        return v;
    }

    /** Server address the agent reported last (host fact, not a setting). */
    String serverIp() {
        if (lastServerIp == null && agent.configured()) {
            try {
                lastServerIp = OpsService.text(agent.get("/v1/config", Map.of()).path("host"), "serverIp");
            } catch (AgentException e) {
                return null;
            }
        }
        return lastServerIp;
    }

    /** {@code https://<domain>}, or {@code https://<serverIp>} without a domain; null when unknown. */
    @SuppressWarnings("unchecked")
    static String siteUrl(Map<String, Object> settings, String serverIp) {
        Map<String, Object> site = settings != null && settings.get("site") instanceof Map<?, ?> s ? (Map<String, Object>) s : Map.of();
        Object d = site.get("domain");
        if (d instanceof String domain && !domain.isBlank()) {
            return "https://" + domain;
        }
        return serverIp == null || serverIp.isBlank() ? null
                : "https://" + (serverIp.contains(":") ? "[" + serverIp + "]" : serverIp);
    }

    String siteUrl() {
        ConfigStore.Version v = store.active().orElse(null);
        return siteUrl(v == null ? null : v.settings(), serverIp());
    }

    // ================================================================== preview / apply

    /** §9.7 POST config/preview: render + validate, nothing written. */
    Map<String, Object> preview(Map<String, Object> settings) {
        return render(withActiveFleet(settings));
    }

    /** Render + validate of a document as given (the heartbeat setting renders its own fleet section). */
    Map<String, Object> render(Map<String, Object> settings) {
        ops.requireAgent();
        check(settings);
        int version = store.nextVersion();
        JsonNode render = agent.postQuery("/v1/config/render", Map.of("settingsVersion", version, "settings", settings),
                RENDER_TIMEOUT);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", version);
        m.put("render", render);
        return m;
    }

    /** §9.7 POST config/apply from the panel (MFA, written reason, throttled). */
    Map<String, Object> apply(Map<String, Object> settings, String expectSha256, String reason, Integer revertOf) {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), 30, Duration.ofMinutes(1));
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "This action needs an MFA-verified session");
        }
        String r = OpsRules.reason(reason, true);
        if (revertOf != null) {
            store.require(revertOf);
        }
        return start(settings, expectSha256, r, revertOf, revertOf == null ? "panel" : "revert", me.userId());
    }

    /**
     * Records a new APPLYING version and submits its config.apply job. {@code actor} null = the setup wizard (origin
     * setup). Answers {@code {version, job}}.
     */
    Map<String, Object> start(Map<String, Object> settings, String expectSha256, String reason, Integer revertOf,
                              String source, UUID actor) {
        reconcile();
        return startDocument(withActiveFleet(settings), expectSha256, reason, revertOf, source, actor);
    }

    /**
     * The fleet section (K28 heartbeat decision, O8) belongs to Sistem → Filo bildirimi: every other apply (panel
     * form, wizard, revert, import) carries the active version's decision forward unchanged, so that neither a form
     * that does not know the section nor a revert to an older version can switch the heartbeat on or off.
     */
    Map<String, Object> withActiveFleet(Map<String, Object> settings) {
        if (settings == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>(settings);
        Object fleet = store.active().map(v -> v.settings().get("fleet")).orElse(null);
        if (fleet == null) {
            out.remove("fleet");
        } else {
            out.put("fleet", fleet);
        }
        return out;
    }

    /** Records and applies a document exactly as given (fleet section included). */
    Map<String, Object> startDocument(Map<String, Object> settings, String expectSha256, String reason, Integer revertOf,
                                      String source, UUID actor) {
        ops.requireAgent();
        check(settings);
        if (!SOURCES.contains(source)) {
            throw new IllegalArgumentException("source " + source);
        }
        if (expectSha256 == null || !expectSha256.matches("^[0-9a-f]{64}$")) {
            throw new DomainException.Invalid("invalid_settings", "expectSha256 (from the preview) is required",
                    List.of(Map.of("field", "expectSha256", "message", "required")));
        }
        reconcile();
        if (store.applying().isPresent()) {
            throw new DomainException.Conflict("config_apply_running", "Another settings version is being applied");
        }
        int version;
        try {
            version = tx.execute(s -> {
                int v = store.nextVersion();
                if (!store.insert(v, settings, ConfigStore.APPLYING, source, reason, revertOf, actor, clock.instant(), null)) {
                    throw new DomainException.Conflict("config_apply_running", "Another settings version is being applied");
                }
                return v;
            });
        } catch (DuplicateKeyException e) {
            throw new DomainException.Conflict("config_apply_running", "Another settings version is being applied");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("settingsVersion", version);
        params.put("settings", settings);
        params.put("expectSha256", expectSha256);
        String auditAction = revertOf != null ? "ops.config.revert" : "ops.config.apply";
        UUID jobId;
        try {
            if (actor == null) {
                jobId = ops.submitAs(APPLY, params, reason, auditAction, null, "system".equals(source) ? "schedule" : "setup", true);
            } else {
                Object id = ops.submitNew(APPLY, params, reason, auditAction).get("id");
                jobId = id instanceof UUID u ? u : UUID.fromString(String.valueOf(id));
            }
        } catch (AgentException e) {
            store.finish(version, ConfigStore.FAILED, e.apiCode(), clock.instant());
            linkLatestJob(version);
            throw e;
        }
        store.linkJob(version, jobId);
        // the job may already be terminal (agent answered with a finished document): settle at once
        reconcile();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", version);
        m.put("job", jobs.view(jobId).orElse(Map.of("id", jobId)));
        return m;
    }

    private void linkLatestJob(int version) {
        // a submission that failed is recorded as SUBMIT_FAILED; link it for the history (params.settingsVersion)
        List<UUID> ids = jobs.idsByParam(APPLY, "settingsVersion", String.valueOf(version));
        if (!ids.isEmpty()) {
            store.linkJob(version, ids.getFirst());
        }
    }

    /** Settings shape check before the agent sees them (the agent validates every field). */
    @SuppressWarnings("unchecked")
    static void check(Map<String, Object> settings) {
        List<Map<String, String>> errors = new ArrayList<>();
        if (settings == null) {
            errors.add(Map.of("field", "settings", "message", "required"));
        } else {
            for (String k : settings.keySet()) {
                if (!TOP_LEVEL.contains(k)) {
                    errors.add(Map.of("field", "settings." + k, "message", "not_allowed"));
                }
            }
            for (String k : TOP_LEVEL) {
                if (settings.containsKey(k) && !(settings.get(k) instanceof Map<?, ?>)) {
                    errors.add(Map.of("field", "settings." + k, "message", "invalid"));
                }
            }
            if (settings.get("fleet") instanceof Map<?, ?> fleet
                    && (!fleet.keySet().equals(Set.of("heartbeat")) || !(fleet.get("heartbeat") instanceof Boolean))) {
                errors.add(Map.of("field", "settings.fleet", "message", "invalid"));
            }
            if (Json.write(settings).length() > 200_000) {
                errors.add(Map.of("field", "settings", "message", "too_large"));
            }
        }
        if (!errors.isEmpty()) {
            throw new DomainException.Invalid("invalid_settings", "The settings document is invalid", List.copyOf(errors));
        }
    }

    // ================================================================== outcome

    /** Settles the APPLYING version when its job reached a terminal state (lost event, submit never confirmed). */
    void reconcile() {
        store.applying().ifPresent(v -> {
            String state = v.jobId() == null ? null : v.jobState();
            if (v.jobId() == null) {
                // submission still in flight or the API stopped before linking: look the job up by its parameters
                List<UUID> ids = jobs.idsByParam(APPLY, "settingsVersion", String.valueOf(v.version()));
                if (!ids.isEmpty()) {
                    store.linkJob(v.version(), ids.getFirst());
                    state = jobs.row(ids.getFirst()).map(r -> (String) r.get("state")).orElse(null);
                } else if (v.createdAt().isBefore(clock.instant().minus(OpsService.SUBMIT_GRACE))) {
                    state = "SUBMIT_FAILED";
                }
            }
            if (state != null && OpsStore.TERMINAL.contains(state) || "SUBMIT_FAILED".equals(state)) {
                String code = v.jobId() == null ? "submit_failed"
                        : jobs.row(v.jobId()).map(r -> (String) r.get("error_code")).orElse(null);
                settle(v, state, code);
            }
        });
    }

    @EventListener
    void on(OpsEvents.JobFinished e) {
        if (!APPLY.equals(e.operation())) {
            return;
        }
        try {
            ConfigStore.Version v = store.byJob(e.jobId()).orElse(null);
            if (v == null) {
                Object p = jobs.row(e.jobId()).map(r -> r.get("params")).orElse(null);
                Map<?, ?> params = p == null ? Map.of() : Json.read(String.valueOf(p), Map.class);
                if (params.get("settingsVersion") instanceof Number n) {
                    store.linkJob(n.intValue(), e.jobId());
                    v = store.find(n.intValue()).orElse(null);
                }
            }
            if (v != null && ConfigStore.APPLYING.equals(v.state())) {
                settle(v, e.state(), e.errorCode());
            }
        } catch (RuntimeException ex) {
            log.warn("config: could not settle version of job {} (reconciled later)", e.jobId(), ex);
        }
    }

    private void settle(ConfigStore.Version v, String jobState, String errorCode) {
        String state = switch (jobState) {
            case "SUCCEEDED" -> ConfigStore.APPLIED;
            case "ROLLED_BACK" -> ConfigStore.ROLLED_BACK;
            default -> ConfigStore.FAILED;
        };
        if (ConfigStore.ROLLED_BACK.equals(state) && v.jobId() != null) {
            // the job's own code is the generic "rolled_back"; the version records why (e.g. health_gate_failed)
            errorCode = jobs.row(v.jobId()).map(r -> r.get("result")).map(r -> {
                Object cause = Json.read(String.valueOf(r), Map.class).get("cause");
                return cause instanceof String c && !c.isBlank() ? c : null;
            }).orElse(errorCode);
        }
        String previousSite = store.active().map(a -> siteUrl(a.settings(), lastServerIp)).orElse(null);
        if (!store.finish(v.version(), state, ConfigStore.APPLIED.equals(state) ? null : errorCode, clock.instant())) {
            return;
        }
        audit.record(AuditEntry.of("ops.config.result", "OpsSetting", String.valueOf(v.version()))
                .withChanges(mapOf("state", state, "errorCode", errorCode, "jobId", v.jobId() == null ? null : v.jobId().toString())));
        if (ConfigStore.APPLIED.equals(state)) {
            String newSite = siteUrl(v.settings(), lastServerIp);
            if (newSite != null && !Objects.equals(previousSite, newSite)) {
                appSettings.followSite(previousSite, newSite);
            }
        }
    }

    // ================================================================== history

    Map<String, Object> history(int page, int size) {
        reconcile();
        int p = Math.max(0, page);
        int s = Math.clamp(size, 1, 100);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", store.page(p, s).stream().map(v -> v.view(false)).toList());
        m.put("page", p);
        m.put("size", s);
        m.put("total", store.count());
        return m;
    }

    Map<String, Object> version(int version) {
        return store.require(version).view(true);
    }

    // ================================================================== settings package (export / import analysis)

    @SuppressWarnings("unchecked")
    Map<String, Object> export() {
        ConfigStore.Version active = activeOrSeed();
        Map<String, Object> app = appSettings.view();
        Map<String, Object> mail = (Map<String, Object>) app.get("mail");
        Map<String, Object> maw = (Map<String, Object>) app.get("maw");
        Map<String, Object> general = (Map<String, Object>) app.get("general");
        Map<String, Object> application = new LinkedHashMap<>();
        application.put("mail", pick(mail, "host", "port", "security", "username", "from"));
        application.put("maw", pick(maw, "baseUrl"));
        application.put("general", pick(general, "publicBaseUrl", "sessionIdleMinutes", "mfaPolicy"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("format", PACK_FORMAT);
        payload.put("kind", PACK_KIND);
        payload.put("minAppVersion", MIN_APP_VERSION);
        payload.put("exportedAt", clock.instant().toString());
        payload.put("sourceInstitution", institution.current()
                .map(i -> i.rorId() == null ? i.shortName() : i.rorId()).orElse(null));
        payload.put("infrastructure", active == null ? defaults() : active.settings());
        payload.put("application", application);
        payload.put("secretsExcluded", List.of("mail.password", "maw.apiKey", "offsite.credentials"));
        // normalised once through JSON so the checksum is computed over exactly what the file contains
        Map<String, Object> normalised = Json.read(Json.write(payload), Map.class);
        Map<String, Object> pack = new LinkedHashMap<>();
        pack.put("payload", normalised);
        pack.put("checksum", Hashing.sha256Hex(Json.write(normalised)));
        audit.record(AuditEntry.of("ops.config.export", "OpsSetting", active == null ? "defaults" : String.valueOf(active.version())));
        return pack;
    }

    String exportFilename() {
        String shortName = institution.current().map(i -> i.shortName()).filter(s -> s != null && !s.isBlank())
                .orElse("rdlultra");
        // ASCII file name: Turkish/Azerbaijani letters transliterated (LABÜ → labu), other characters → "-"
        shortName = java.text.Normalizer.normalize(shortName.replace("ı", "i").replace("İ", "I").replace("ə", "e")
                        .replace("Ə", "E"), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (shortName.isEmpty()) {
            shortName = "rdlultra";
        }
        return "rdlultra-settings-" + shortName + "-" + LocalDate.now(clock.withZone(ZoneOffset.UTC)) + ".rdlpack";
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> analyseImport(Map<String, Object> pack) {
        if (pack == null || !(pack.get("payload") instanceof Map<?, ?>)) {
            throw new DomainException.Invalid("pack_kind_invalid", "Not a settings package");
        }
        Map<String, Object> payload = (Map<String, Object>) pack.get("payload");
        if (!PACK_KIND.equals(payload.get("kind"))) {
            throw new DomainException.Invalid("pack_kind_invalid", "Not a settings package");
        }
        boolean checksum = Objects.equals(pack.get("checksum"), Hashing.sha256Hex(Json.write(payload)));
        boolean format = payload.get("format") instanceof Number n && n.intValue() == PACK_FORMAT;
        if (!checksum) {
            throw new DomainException.Invalid("pack_checksum_invalid", "Package checksum does not match its content");
        }
        if (!format) {
            throw new DomainException.Invalid("pack_format_unsupported", "Package format is not supported");
        }
        Map<String, Object> infra = payload.get("infrastructure") instanceof Map<?, ?> i ? (Map<String, Object>) i : null;
        if (infra != null) {
            check(infra);
        }
        List<String> warnings = new ArrayList<>();
        warnings.add("secrets_not_included");
        ConfigStore.Version active = store.active().orElse(null);
        if (infra != null && active != null) {
            Object a = ConfigStore.summary(active.settings()).get("domain");
            Object b = ConfigStore.summary(infra).get("domain");
            if (!Objects.equals(a, b)) {
                warnings.add("domain_differs");
            }
        }
        Object src = payload.get("sourceInstitution");
        String here = institution.current().map(i -> i.rorId() == null ? i.shortName() : i.rorId()).orElse(null);
        if (src != null && here != null && !src.equals(here)) {
            warnings.add("other_institution");
        }
        audit.record(AuditEntry.of("ops.config.import_analyzed", "OpsSetting", String.valueOf(pack.get("checksum")))
                .withChanges(mapOf("sourceInstitution", src, "warnings", warnings)));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("checksumValid", true);
        m.put("formatSupported", true);
        m.put("infrastructure", infra);
        m.put("application", payload.get("application"));
        m.put("warnings", warnings);
        return m;
    }

    // ================================================================== helpers

    /** The agent's default document (agent-protocol §5.5): internal TLS, no domain, backup 02:30 / 35 days. */
    static Map<String, Object> defaults() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("site", mapOf("domain", "", "additionalDomains", List.of(), "ipAccess", false));
        d.put("tls", mapOf("mode", "internal", "acmeEmail", "", "acmeCa", "", "acmeDirectory", "", "acmeCaRoot", "",
                "trustedProxies", List.of(), "customCertSha256", "", "customCaRoot", ""));
        d.put("proxy", mapOf("httpProxy", "", "noProxy", ""));
        d.put("backup", mapOf("time", "02:30", "retentionDays", 35));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("postgres", mapOf("memory", "4g", "cpus", 2));
        r.put("api", mapOf("memory", "2g", "cpus", 2));
        r.put("web", mapOf("memory", "1g", "cpus", 1));
        r.put("valkey", mapOf("memory", "768m", "cpus", 1));
        r.put("s3", mapOf("memory", "1g", "cpus", 1));
        r.put("caddy", mapOf("memory", "512m", "cpus", 1));
        r.put("backup", mapOf("memory", "1g", "cpus", 1));
        d.put("resources", r);
        return d;
    }

    private static Map<String, Object> pick(Map<String, Object> m, String... keys) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : keys) {
            out.put(k, m == null ? null : m.get(k));
        }
        return out;
    }

    static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put((String) kv[i], kv[i + 1]);
            }
        }
        return m;
    }

    Instant now() {
        return clock.instant();
    }
}
