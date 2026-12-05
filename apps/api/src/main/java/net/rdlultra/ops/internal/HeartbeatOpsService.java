package net.rdlultra.ops.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fleet heartbeat (O8, K28; agent-protocol §5.11 / §9.12). The institution's decision is the {@code fleet} section of
 * the versioned infrastructure settings ({@code ops_setting}); switching it is a new settings version applied by
 * {@code config.apply} (MFA, written reason, audited {@code ops.heartbeat.enabled|disabled} besides the usual
 * {@code ops.config.*} entries). The agent sends the daily payload itself; the API shows exactly what is (or would
 * be) sent and the last attempt, both checked against the shared schema.
 */
@Service
class HeartbeatOpsService {

    private static final Logger log = LoggerFactory.getLogger(HeartbeatOpsService.class);
    static final Duration CARRY_OVER_RETRY = Duration.ofHours(24);

    private final AgentClient agent;
    private final ConfigOpsService config;
    private final ConfigStore settings;
    private final OpsStore store;
    private final OpsService ops;
    private final AuditLog audit;
    private final RateLimiter rateLimiter;
    private final Clock clock;
    private final boolean mfaRequired;
    private volatile Instant lastCarryOverAttempt;

    HeartbeatOpsService(AgentClient agent, ConfigOpsService config, ConfigStore settings, OpsStore store, OpsService ops,
                        AuditLog audit, RateLimiter rateLimiter, Clock clock,
                        @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired) {
        this.agent = agent;
        this.config = config;
        this.settings = settings;
        this.store = store;
        this.ops = ops;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.mfaRequired = mfaRequired;
    }

    /** The decision recorded in a settings document; null = none (written before O8). */
    static Boolean decision(Map<String, Object> doc) {
        return doc != null && doc.get("fleet") instanceof Map<?, ?> f && f.get("heartbeat") instanceof Boolean b ? b : null;
    }

    // ================================================================== view

    /** §9.12 GET heartbeat. */
    Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        m.put("agentError", null);
        m.put("schema", HeartbeatSchema.SCHEMA);
        config.reconcile();
        ConfigStore.Version active = agent.configured() ? config.activeOrSeed() : settings.active().orElse(null);
        // null = the active document predates O8 (the carry-over records the earlier panel decision)
        Boolean enabled = active == null ? Boolean.valueOf(store.policy().heartbeatEnabled()) : decision(active.settings());
        m.put("enabled", enabled);
        m.put("settingsVersion", active == null ? null : active.version());
        m.put("pending", settings.applying().filter(v -> active == null
                        || !java.util.Objects.equals(decision(v.settings()), decision(active.settings())))
                .map(v -> {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("version", v.version());
                    p.put("enabled", decision(v.settings()));
                    p.put("job", v.jobId() == null ? null : store.view(v.jobId()).orElse(null));
                    return p;
                }).orElse(null));
        JsonNode preview = null;
        if (agent.configured()) {
            try {
                preview = agent.get("/v1/heartbeat/preview", Map.of());
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        if (preview == null) {
            m.put("agent", null);
            m.put("payloadText", null);
            m.put("sha256", null);
            m.put("payload", null);
            m.put("schemaValid", null);
            m.put("violations", List.of());
            m.put("last", null);
            m.put("lastSuccessAt", null);
            return m;
        }
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("state", HeartbeatSchema.text(preview.get("state")));
        a.put("enabled", preview.path("enabled").asBoolean(false));
        a.put("endpoint", HeartbeatSchema.text(preview.get("endpoint")));
        a.put("intervalSeconds", preview.path("intervalSeconds").asLong(0));
        a.put("nextAttemptAt", HeartbeatSchema.text(preview.get("nextAttemptAt")));
        m.put("agent", a);
        String text = HeartbeatSchema.text(preview.get("payloadText"));
        List<String> violations = HeartbeatSchema.violations(text);
        if (!violations.isEmpty()) {
            log.warn("Heartbeat preview violates {}: {}", HeartbeatSchema.SCHEMA, violations);
        }
        m.put("payloadText", text);
        m.put("sha256", text == null ? null : sha256(text));
        m.put("payload", text == null || !violations.isEmpty() ? preview.get("payload") : Json.MAPPER.readTree(text));
        m.put("schemaValid", violations.isEmpty());
        m.put("violations", violations);
        JsonNode last = preview.get("last");
        if (last == null || last.isNull()) {
            m.put("last", null);
        } else {
            Map<String, Object> l = new LinkedHashMap<>();
            String lastText = HeartbeatSchema.text(last.get("payloadText"));
            l.put("at", HeartbeatSchema.text(last.get("at")));
            l.put("result", HeartbeatSchema.text(last.get("result")));
            l.put("httpStatus", last.path("httpStatus").isIntegralNumber() ? last.get("httpStatus").asInt() : null);
            String code = HeartbeatSchema.text(last.get("errorCode"));
            l.put("errorCode", code == null || code.isBlank() ? null : code);
            l.put("payloadText", lastText == null || lastText.isEmpty() ? null : lastText);
            l.put("sha256", lastText == null || lastText.isEmpty() ? null : sha256(lastText));
            m.put("last", l);
        }
        m.put("lastSuccessAt", HeartbeatSchema.text(preview.get("lastSuccessAt")));
        return m;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ================================================================== switch

    /** §9.12 PUT heartbeat: a new settings version with {@code fleet.heartbeat = enabled}, applied by config.apply. */
    Map<String, Object> set(Boolean enabled, String reason) {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), 30, Duration.ofMinutes(1));
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "This action needs an MFA-verified session");
        }
        if (enabled == null) {
            throw new DomainException.Invalid("invalid_settings", "enabled is required",
                    List.of(Map.of("field", "enabled", "message", "required")));
        }
        String r = OpsRules.reason(reason, true);
        ops.requireAgent();
        config.reconcile();
        ConfigStore.Version active = config.activeOrSeed();
        if (active == null) {
            throw new DomainException.Conflict("config_unavailable", "The installed settings could not be read from the agent");
        }
        if (enabled.equals(decision(active.settings()))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("unchanged", true);
            m.put("version", null);
            m.put("job", null);
            return m;
        }
        Map<String, Object> result = apply(active, enabled, r, "panel", me.userId());
        audit.record(AuditEntry.of(enabled ? "ops.heartbeat.enabled" : "ops.heartbeat.disabled", "OpsSetting",
                        String.valueOf(result.get("version")))
                .withChanges(ConfigOpsService.mapOf("heartbeat", java.util.Arrays.asList(decision(active.settings()), enabled),
                        "settingsVersion", result.get("version")))
                .withReason(r));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unchanged", false);
        m.putAll(result);
        return m;
    }

    /** Render (for the base hash) and apply the active document with the fleet section set; mirrors ops_policy. */
    private Map<String, Object> apply(ConfigStore.Version active, boolean enabled, String reason, String source, UUID actor) {
        Map<String, Object> doc = new LinkedHashMap<>(active.settings());
        doc.put("fleet", ConfigOpsService.mapOf("heartbeat", enabled));
        JsonNode render = (JsonNode) config.render(doc).get("render");
        if (render == null || !render.path("valid").asBoolean(false)) {
            List<Map<String, String>> problems = new ArrayList<>();
            if (render != null) {
                render.path("problems").forEach(p -> problems.add(Map.of("field", p.path("field").asString(""),
                        "message", p.path("code").asString("invalid"))));
            }
            throw new DomainException.Invalid("invalid_settings", "The installed settings do not validate", problems);
        }
        Map<String, Object> started = config.startDocument(doc, render.path("baseSha256").asString(), reason, null, source, actor);
        OpsStore.Policy p = store.policy();
        store.savePolicy(p.fourEyes(), enabled, actor, clock.instant());
        return started;
    }

    // ================================================================== carry-over (installations from before O8)

    /**
     * The active settings carry no heartbeat decision (written before O8): the earlier panel setting
     * ({@code ops_policy.heartbeat_enabled}, default on) becomes a new settings version (source {@code system}),
     * once a day at most. Until then the agent sends nothing.
     */
    void carryOver() {
        if (!agent.configured()) {
            return;
        }
        Instant now = clock.instant();
        if (lastCarryOverAttempt != null && lastCarryOverAttempt.plus(CARRY_OVER_RETRY).isAfter(now)) {
            return;
        }
        config.reconcile();
        if (settings.applying().isPresent()) {
            return;
        }
        ConfigStore.Version active = config.activeOrSeed();
        if (active == null || decision(active.settings()) != null) {
            return;
        }
        lastCarryOverAttempt = now;
        boolean enabled = store.policy().heartbeatEnabled();
        try {
            Map<String, Object> r = apply(active, enabled, "K28: heartbeat decision carried into the settings (O8)", "system", null);
            audit.record(AuditEntry.of(enabled ? "ops.heartbeat.enabled" : "ops.heartbeat.disabled", "OpsSetting",
                    String.valueOf(r.get("version"))).withChanges(ConfigOpsService.mapOf("heartbeat", enabled,
                    "source", "system", "settingsVersion", r.get("version"))));
            log.info("heartbeat decision ({}) carried into settings version {}", enabled, r.get("version"));
        } catch (RuntimeException e) {
            log.warn("heartbeat decision carry-over failed (retried in 24 h): {}", e.toString());
        }
    }
}
