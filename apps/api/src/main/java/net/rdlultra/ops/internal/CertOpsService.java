package net.rdlultra.ops.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.ops.OpsEvents;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TLS certificates (O6, kurulum-yonetimi §5.3, agent-protocol §5.6): status of the served certificates (agent
 * {@code GET /v1/certs}, probed from the frontend network), upload of a certificate for TLS mode {@code custom}
 * (validated and stored on the host — the private key passes through this service once and is never stored, logged
 * or audited here), and the daily check that notifies operators 30/14/7/1 days before expiry and when the automatic
 * (ACME) renewal looks stuck. Applying a custom certificate is a normal configuration apply (settings
 * {@code tls.mode = custom}, {@code tls.customCertSha256}).
 */
@Service
class CertOpsService {

    private static final Logger log = LoggerFactory.getLogger(CertOpsService.class);
    static final List<Integer> THRESHOLDS = List.of(30, 14, 7, 1);
    private static final Duration CHECK_EVERY = Duration.ofHours(23);
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(90);
    private static final int MAX_PEM = 96 * 1024;

    private final AgentClient agent;
    private final ConfigOpsService config;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final RateLimiter rateLimiter;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean mfaRequired;
    private final int actionsPerMinute;

    CertOpsService(AgentClient agent, ConfigOpsService config, JdbcTemplate jdbc, AuditLog audit,
                   ApplicationEventPublisher events, RateLimiter rateLimiter, TransactionTemplate tx, Clock clock,
                   @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired,
                   @Value("${app.ops.actions-per-minute:30}") int actionsPerMinute) {
        this.agent = agent;
        this.config = config;
        this.jdbc = jdbc;
        this.audit = audit;
        this.events = events;
        this.rateLimiter = rateLimiter;
        this.tx = tx;
        this.clock = clock;
        this.mfaRequired = mfaRequired;
        this.actionsPerMinute = actionsPerMinute;
    }

    record UploadInput(String certPem, String keyPem, String caRootPem, String reason) {
        @Override
        public String toString() {
            return "UploadInput[certPem=" + (certPem == null ? 0 : certPem.length()) + " chars, keyPem=[REDACTED], caRootPem="
                    + (caRootPem == null ? 0 : caRootPem.length()) + " chars]";
        }
    }

    /** GET certs: the last check (probing now when there is none yet). */
    Map<String, Object> certs() {
        State st = state();
        if (st.result() == null && agent.configured()) {
            return check(false);
        }
        return view(st, null);
    }

    /** POST certs/check: probe now, store, evaluate the notifications. */
    Map<String, Object> checkNow() {
        UltraPrincipal me = actor();
        Map<String, Object> m = check(true);
        audit.record(AuditEntry.of("ops.cert.check", "OpsCert", "tls")
                .withChanges(ConfigOpsService.mapOf("daysLeft", m.get("daysLeft"), "renewalStuck", m.get("renewalStuck"),
                        "error", m.get("agentError"), "requestedBy", me.userId().toString())));
        return m;
    }

    private Map<String, Object> check(boolean notify) {
        String error = null;
        JsonNode result = null;
        if (agent.configured()) {
            try {
                result = agent.get("/v1/certs", Map.of(), PROBE_TIMEOUT, 0);
            } catch (AgentException e) {
                error = e.apiCode();
            }
        } else {
            error = "agent_not_configured";
        }
        Instant now = clock.instant();
        JsonNode checked = result;
        String failed = error;
        // one transaction: the notification events are delivered after the commit (module listeners)
        tx.executeWithoutResult(s -> {
            jdbc.update("update ops_cert_state set last_check_at = ?, last_result = coalesce(?::jsonb, last_result), last_error = ?, "
                            + "updated_at = ? where id = 1", Timestamp.from(now), checked == null ? null : Json.write(checked), failed,
                    Timestamp.from(now));
            if (checked != null && notify) {
                evaluate(checked);
            }
        });
        return view(state(), error);
    }

    /** Daily (scheduled, one replica): check when the last one is older than 23 h. */
    void scheduled() {
        if (!agent.configured()) {
            return;
        }
        State st = state();
        if (st.checkedAt() != null && st.checkedAt().plus(st.error() == null ? CHECK_EVERY : Duration.ofHours(1)).isAfter(clock.instant())) {
            return;
        }
        Map<String, Object> m = check(true);
        log.info("certificate check: daysLeft={} renewalStuck={} error={}", m.get("daysLeft"), m.get("renewalStuck"), m.get("agentError"));
    }

    /**
     * Notifications: per served certificate (ACME and custom modes; the short-lived internal certificates renew
     * themselves) the most urgent threshold crossed; ACME renewal stuck. De-duplicated by the notification centre
     * (certificate fingerprint + threshold).
     */
    void evaluate(JsonNode result) {
        String mode = OpsService.text(result, "mode");
        if (!"acme".equals(mode) && !"custom".equals(mode)) {
            return;
        }
        for (JsonNode t : result.path("targets")) {
            if ("ip".equals(OpsService.text(t, "kind"))) {
                continue;
            }
            JsonNode leaf = t.path("leaf");
            String name = OpsService.text(t, "name");
            if (leaf.isMissingNode() || leaf.isNull() || name == null) {
                continue;
            }
            int days = leaf.path("daysLeft").asInt(Integer.MAX_VALUE);
            Integer threshold = threshold(days);
            Instant notAfter = OpsService.time(leaf, "notAfter");
            String sha = OpsService.text(leaf, "sha256");
            if (threshold != null && notAfter != null && sha != null) {
                events.publishEvent(new OpsEvents.CertExpiring(name, days, threshold, notAfter, sha));
            }
        }
        JsonNode acme = result.path("acme");
        if ("acme".equals(mode) && acme.path("stuck").asBoolean(false)) {
            String detail = OpsService.text(acme, "detail");
            String domain = detail == null ? "" : detail.split(":", 2)[0];
            JsonNode leaf = null;
            for (JsonNode t : result.path("targets")) {
                if (domain.equals(OpsService.text(t, "name"))) {
                    leaf = t.path("leaf");
                }
            }
            boolean hasLeaf = leaf != null && !leaf.isMissingNode() && !leaf.isNull();
            events.publishEvent(new OpsEvents.CertRenewalStuck(domain, hasLeaf ? leaf.path("daysLeft").asInt() : null,
                    hasLeaf ? OpsService.time(leaf, "notAfter") : null, detail,
                    hasLeaf && OpsService.text(leaf, "sha256") != null ? OpsService.text(leaf, "sha256") : "none"));
        }
    }

    /** The most urgent threshold crossed (30, 14, 7, 1 days), null above 30 days. */
    static Integer threshold(int daysLeft) {
        Integer t = null;
        for (int th : THRESHOLDS) {
            if (daysLeft <= th) {
                t = th;
            }
        }
        return t;
    }

    /** POST certs/upload: validated and stored on the host by the agent; the key is never kept here. */
    Map<String, Object> upload(UploadInput in) {
        UltraPrincipal me = actor();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "Uploading a certificate needs an MFA-verified session");
        }
        if (in == null) {
            throw new DomainException.Invalid("invalid_params", "certPem and keyPem are required");
        }
        String reason = OpsRules.reason(in.reason(), false);
        if (len(in.certPem()) > MAX_PEM || len(in.keyPem()) > MAX_PEM || len(in.caRootPem()) > MAX_PEM) {
            throw new DomainException.Invalid("too_large", "Certificate, key and CA root are limited to 96 KiB each");
        }
        if (!agent.configured()) {
            throw AgentException.notConfigured();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("certPem", in.certPem() == null ? "" : in.certPem());
        body.put("keyPem", in.keyPem() == null ? "" : in.keyPem());
        body.put("caRootPem", in.caRootPem() == null ? "" : in.caRootPem());
        JsonNode r = agent.postQuery("/v1/certs/upload", body, Duration.ofSeconds(30));
        Map<String, Object> out = Json.MAPPER.convertValue(r, Map.class);
        List<String> problems = new ArrayList<>();
        r.path("problems").forEach(p -> problems.add(OpsService.text(p, "code")));
        List<String> warnings = new ArrayList<>();
        r.path("warnings").forEach(p -> warnings.add(OpsService.text(p, "code")));
        JsonNode cert = r.path("cert");
        audit.record(AuditEntry.of("ops.cert.upload", "OpsCert", cert.isObject() ? String.valueOf(OpsService.text(cert, "sha256")) : "invalid")
                .withChanges(ConfigOpsService.mapOf("ok", r.path("ok").asBoolean(false), "problems", problems, "warnings", warnings,
                        "subject", OpsService.text(cert, "subject"), "issuer", OpsService.text(cert, "issuer"),
                        "notAfter", OpsService.text(cert, "notAfter"), "sans", cert.isObject() ? Json.MAPPER.convertValue(cert.path("sans"), List.class) : null))
                .withReason(reason));
        return out;
    }

    private static int len(String s) {
        return s == null ? 0 : s.length();
    }

    // ------------------------------------------------------------------ state

    record State(Instant checkedAt, JsonNode result, String error) {
    }

    private State state() {
        return jdbc.query("select last_check_at, last_result::text, last_error from ops_cert_state where id = 1", rs -> {
            if (!rs.next()) {
                return new State(null, null, null);
            }
            Timestamp t = rs.getTimestamp(1);
            String r = rs.getString(2);
            return new State(t == null ? null : t.toInstant(), r == null ? null : Json.MAPPER.readTree(r), rs.getString(3));
        });
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> view(State st, String agentError) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        m.put("agentError", agentError);
        ConfigStore.Version v = null;
        try {
            v = config.activeOrSeed();
        } catch (RuntimeException e) {
            log.debug("certs: configuration unavailable ({})", e.toString());
        }
        m.put("activeVersion", v == null ? null : v.version());
        Map<String, Object> settings = null;
        if (v != null && v.settings() != null) {
            Map<String, Object> site = v.settings().get("site") instanceof Map<?, ?> s ? (Map<String, Object>) s : Map.of();
            Map<String, Object> tls = v.settings().get("tls") instanceof Map<?, ?> s ? (Map<String, Object>) s : Map.of();
            settings = new LinkedHashMap<>();
            settings.put("domain", site.getOrDefault("domain", ""));
            settings.put("additionalDomains", site.getOrDefault("additionalDomains", List.of()));
            settings.put("ipAccess", site.getOrDefault("ipAccess", false));
            settings.put("tlsMode", tls.getOrDefault("mode", "internal"));
            settings.put("acmeCa", tls.getOrDefault("acmeCa", ""));
            settings.put("customCertSha256", tls.getOrDefault("customCertSha256", ""));
            settings.put("customCaRootSet", tls.get("customCaRoot") instanceof String r && !r.isBlank());
        }
        m.put("settings", settings);
        m.put("status", st.result() == null ? null : Json.MAPPER.convertValue(st.result(), Map.class));
        Map<String, Object> last = new LinkedHashMap<>();
        last.put("at", st.checkedAt());
        last.put("error", st.error());
        m.put("lastCheck", last);
        m.put("thresholds", THRESHOLDS);
        Integer days = null;
        boolean stuck = false;
        if (st.result() != null) {
            for (JsonNode t : st.result().path("targets")) {
                JsonNode leaf = t.path("leaf");
                if (!"ip".equals(OpsService.text(t, "kind")) && leaf.isObject() && leaf.has("daysLeft")) {
                    int d = leaf.path("daysLeft").asInt();
                    days = days == null ? d : Math.min(days, d);
                }
            }
            stuck = st.result().path("acme").path("stuck").asBoolean(false);
        }
        m.put("daysLeft", days);
        m.put("renewalStuck", stuck);
        return m;
    }

    private UltraPrincipal actor() {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), actionsPerMinute, Duration.ofMinutes(1));
        return me;
    }
}
