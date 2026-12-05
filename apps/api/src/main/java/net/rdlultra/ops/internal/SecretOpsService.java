package net.rdlultra.ops.internal;

import net.rdlultra.platform.AppSettings;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.crypto.KekParticipant;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.crypto.SealedColumn;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Secret rotation (O6, kurulum-yonetimi §5.4, agent-protocol §5.7). SMTP password and MAW key are rotated by saving the
 * application settings (write-only inputs); the database password and the agent key by a {@code secret.rotate} job
 * (MFA, written reason); the KEK by a four-eyes {@code secret.rotate} request with a typed confirmation.
 *
 * <p>KEK rotation, API side: the agent stages the new KEK ({@code APP_KEK_NEXT_BASE64}); {@link MasterKey} picks it up
 * and seals with it. {@link #drive()} (scheduled) then re-seals every sealed column ({@link SealedColumn} beans of the
 * modules) and re-chains the erasure ledger ({@link KekParticipant}), and reports the counts to the agent
 * ({@code POST /v1/secrets/kek/report}, phase {@code resealed}). The agent promotes the new KEK (old one into the KEK
 * history); the driver confirms with phase {@code retired} and the values still under another key. Re-sealing is
 * idempotent and resumable (values already under the sealing key are skipped; compare-and-set updates). An hourly
 * {@link #sweep()} re-seals values found under a retired key (restore of a pre-rotation backup).
 */
@Service
class SecretOpsService {

    private static final Logger log = LoggerFactory.getLogger(SecretOpsService.class);
    private static final int BATCH = 200;

    private final AgentClient agent;
    private final OpsService ops;
    private final JdbcTemplate jdbc;
    private final MasterKey masterKey;
    private final List<SealedColumn> columns;
    private final List<KekParticipant> participants;
    private final AppSettings appSettings;
    private final AppSettingsAdmin appSettingsAdmin;
    private final InstitutionInfo institution;
    private final boolean mfaRequired;
    private final Map<String, Boolean> reported = new ConcurrentHashMap<>();

    SecretOpsService(AgentClient agent, OpsService ops, JdbcTemplate jdbc, MasterKey masterKey,
                     List<SealedColumn> columns, List<KekParticipant> participants, AppSettings appSettings,
                     AppSettingsAdmin appSettingsAdmin, InstitutionInfo institution,
                     @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired) {
        this.agent = agent;
        this.ops = ops;
        this.jdbc = jdbc;
        this.masterKey = masterKey;
        this.columns = List.copyOf(columns);
        this.participants = List.copyOf(participants);
        this.appSettings = appSettings;
        this.appSettingsAdmin = appSettingsAdmin;
        this.institution = institution;
        this.mfaRequired = mfaRequired;
    }

    // ================================================================== panel

    /** GET secrets: what can be rotated, when it last was, the KEK ring (ids only) and the sealed values per purpose. */
    Map<String, Object> secrets() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        m.put("agentError", null);
        JsonNode st = null;
        if (agent.configured()) {
            try {
                st = agent.get("/v1/secrets", Map.of());
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        m.put("policy", ops.policy());
        List<Map<String, Object>> items = new ArrayList<>();
        AppSettings.Mail mail = appSettings.mail();
        items.add(settingsItem("smtp", "mail", mail.configured() && mail.password() != null && !mail.password().isEmpty()));
        items.add(settingsItem("maw", "maw", appSettings.maw().configured()));
        for (String kind : OpsRules.ROTATED_SECRETS) {
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("kind", kind);
            it.put("configured", true);
            it.put("method", "job");
            it.put("fourEyes", "kek".equals(kind));
            Map<String, Object> last = lastJob(kind, true);
            it.put("lastRotatedAt", last == null ? null : last.get("finishedAt"));
            it.put("lastRotatedByName", last == null ? null : last.get("requestedByName"));
            it.put("lastJob", lastJob(kind, false));
            Map<String, Object> open = openJob(kind);
            it.put("openJob", open == null || "PENDING_APPROVAL".equals(open.get("state")) ? null : open);
            switch (kind) {
                case "agent" -> it.put("keyId", st == null ? null : OpsService.text(st.path("agentKey"), "currentId"));
                case "kek" -> {
                    it.put("keyId", masterKey.currentKid());
                    it.put("pendingApproval", open != null && "PENDING_APPROVAL".equals(open.get("state")) ? Map.of(
                            "id", open.get("id"), "requestedByName", String.valueOf(open.get("requestedByName")),
                            "requestedAt", open.get("requestedAt"), "expiresAt", String.valueOf(open.get("expiresAt"))) : null);
                }
                default -> {
                }
            }
            items.add(it);
        }
        m.put("items", items);
        Map<String, Object> kek = new LinkedHashMap<>();
        kek.put("currentKid", masterKey.currentKid());
        kek.put("sealingKid", masterKey.sealingKid());
        kek.put("nextKid", masterKey.nextKid());
        List<Map<String, Object>> retired = new ArrayList<>();
        for (MasterKey.KeyInfo k : masterKey.keys()) {
            if ("retired".equals(k.role())) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("kid", k.kid());
                r.put("retiredAt", k.retiredAt());
                retired.add(r);
            }
        }
        kek.put("retired", retired);
        kek.put("macGraceDays", masterKey.macGrace().toDays());
        kek.put("values", valueCounts());
        kek.put("loadProblem", masterKey.loadProblem());
        m.put("kek", kek);
        m.put("confirmation", Map.of("kek", OpsRules.KEK_WORDS));
        m.put("institutionShortName", institution.current().map(InstitutionInfo.Institution::shortName).orElse(null));
        return m;
    }

    private Map<String, Object> settingsItem(String kind, String section, boolean configured) {
        Map<String, Object> it = new LinkedHashMap<>();
        it.put("kind", kind);
        it.put("configured", configured);
        it.put("method", "settings");
        it.put("fourEyes", false);
        Map<String, Object> last = null;
        for (Map<String, Object> h : appSettingsAdmin.history(section, 200)) {
            Object src = h.get("source");
            if (Boolean.TRUE.equals(h.get("secretChanged")) && !"seed".equals(src) && !"setup".equals(src)) {
                last = h;
                break;
            }
        }
        it.put("lastRotatedAt", last == null ? null : last.get("updatedAt"));
        it.put("lastRotatedByName", last == null ? null : last.get("updatedByName"));
        return it;
    }

    /** Last finished (or successful) rotation job of a secret. */
    private Map<String, Object> lastJob(String kind, boolean succeededOnly) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select j.id, j.state, j.finished_at, j.error_code, u.display_name
                from ops_job j left join user_account u on u.id = j.requested_by
                where j.op_type = 'secret.rotate' and j.params ->> 'secret' = ?
                  and j.state in ('SUCCEEDED', 'FAILED', 'CANCELLED', 'ROLLED_BACK', 'SUBMIT_FAILED')
                  and (not ? or j.state = 'SUCCEEDED')
                order by coalesce(j.finished_at, j.updated_at) desc limit 1""", kind, succeededOnly);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> r = rows.getFirst();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("state", r.get("state"));
        out.put("finishedAt", instant(r.get("finished_at")));
        out.put("errorCode", r.get("error_code"));
        out.put("requestedByName", r.get("display_name"));
        return out;
    }

    /** The open request/job of a secret (pending approval, submitting, queued or running), or null. */
    private Map<String, Object> openJob(String kind) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select j.id, j.state, j.requested_at, j.expires_at, u.display_name
                from ops_job j left join user_account u on u.id = j.requested_by
                where j.op_type = 'secret.rotate' and j.params ->> 'secret' = ?
                  and j.state in ('PENDING_APPROVAL', 'SUBMITTING', 'QUEUED', 'RUNNING')
                order by j.requested_at desc limit 1""", kind);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> r = rows.getFirst();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("state", r.get("state"));
        out.put("requestedAt", instant(r.get("requested_at")));
        out.put("expiresAt", instant(r.get("expires_at")));
        out.put("requestedByName", r.get("display_name"));
        return out;
    }

    /** POST secrets/{db|agent}/rotate: MFA, written reason, one rotation of a secret at a time. */
    Map<String, Object> rotate(String kind, String reason) {
        if (!"db".equals(kind) && !"agent".equals(kind)) {
            throw new DomainException.Invalid("invalid_secret", "Rotated here: db, agent (the KEK through approvals)");
        }
        UltraPrincipal me = CurrentUser.require();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "Rotating a secret needs an MFA-verified session");
        }
        String r = OpsRules.reason(reason, true);
        ops.requireAgent();
        if (openJob(kind) != null) {
            throw new DomainException.Conflict("secret_rotation_running", "A rotation of this secret is already open");
        }
        return ops.submitNew("secret.rotate", Map.of("secret", kind), r, "ops.secret.rotate");
    }

    /** POST approvals {type: secret.rotate, params: {secret: kek}}: MFA, typed confirmation, no other open KEK rotation. */
    Map<String, Object> requestKek(Map<String, Object> params, String reason, String confirmation) {
        OpsRules.fourEyesParams("secret.rotate", params);
        UltraPrincipal me = CurrentUser.require();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "A KEK rotation needs an MFA-verified session");
        }
        OpsRules.reason(reason, true);
        String shortName = institution.current().map(InstitutionInfo.Institution::shortName).orElse(null);
        if (!OpsRules.kekConfirmed(confirmation, shortName)) {
            throw new DomainException.Invalid("confirmation_mismatch", "Type the confirmation exactly: ANAHTARI YENİLE"
                    + (shortName == null || shortName.isBlank() ? "" : " " + shortName.strip()));
        }
        ops.requireAgent();
        if (openJob("kek") != null) {
            throw new DomainException.Conflict("secret_rotation_running", "A KEK rotation is already waiting or running");
        }
        return ops.requestApproval("secret.rotate", Map.of("secret", "kek"), reason, confirmation);
    }

    // ================================================================== KEK rotation driver

    /**
     * Scheduled (one replica): drives a KEK rotation the agent is running — re-seal + report when the new KEK is
     * staged, confirm when it was promoted. Never throws.
     */
    void drive() {
        if (!agent.configured()) {
            return;
        }
        masterKey.reload();
        if (masterKey.nextKid() == null && !kekJobOpen()) {
            return;
        }
        JsonNode rot;
        try {
            rot = agent.get("/v1/secrets", Map.of()).path("kek").path("rotation");
        } catch (AgentException e) {
            log.warn("KEK rotation: agent status unavailable ({})", e.apiCode());
            return;
        }
        String jobId = OpsService.text(rot, "jobId");
        String phase = OpsService.text(rot, "phase");
        String newKid = OpsService.text(rot, "newId");
        if (jobId == null || phase == null || newKid == null || reported.containsKey(jobId + ":" + phase)) {
            return;
        }
        switch (phase) {
            case "generated" -> {
                if (!newKid.equals(masterKey.nextKid())) {
                    log.info("KEK rotation {}: waiting for the new KEK {} to appear (next: {})", jobId, newKid, masterKey.nextKid());
                    return;
                }
                Map<String, Object> body = report(jobId, "resealed", newKid);
                try {
                    Map<String, Map<String, Long>> counts = resealAll();
                    Map<String, Object> ledger = rekeyParticipants(counts);
                    body.put("counts", counts);
                    body.put("ledger", ledger);
                    log.info("KEK rotation {}: re-sealed under {}: {}", jobId, newKid, counts);
                } catch (RuntimeException e) {
                    log.error("KEK rotation {}: re-sealing failed: {}", jobId, e.toString());
                    body.put("error", limit(e.getClass().getSimpleName() + ": " + e.getMessage(), 900));
                }
                send(jobId, "resealed", body);
            }
            case "promoted" -> {
                if (!newKid.equals(masterKey.currentKid()) || masterKey.nextKid() != null) {
                    log.info("KEK rotation {}: waiting for the promoted KEK {} (current {})", jobId, newKid, masterKey.currentKid());
                    return;
                }
                Map<String, Object> body = report(jobId, "retired", newKid);
                try {
                    Map<String, Map<String, Long>> counts = resealAll(); // values written by a replica that was late
                    rekeyParticipants(counts);
                    body.put("counts", counts);
                    Map<String, Long> remaining = new LinkedHashMap<>();
                    for (Map<String, Object> v : valueCounts()) {
                        remaining.put((String) v.get("purpose"), ((Number) v.get("other")).longValue());
                    }
                    body.put("remaining", remaining);
                } catch (RuntimeException e) {
                    body.put("error", limit(e.getClass().getSimpleName() + ": " + e.getMessage(), 900));
                }
                send(jobId, "retired", body);
            }
            default -> {
            }
        }
    }

    private Map<String, Object> report(String jobId, String phase, String kid) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobId", jobId);
        body.put("phase", phase);
        body.put("kid", kid);
        return body;
    }

    private void send(String jobId, String phase, Map<String, Object> body) {
        try {
            agent.postQuery("/v1/secrets/kek/report", body, Duration.ofSeconds(20));
            reported.put(jobId + ":" + phase, true);
        } catch (AgentException e) {
            if ("kek_phase_mismatch".equals(e.apiCode()) || "not_found".equals(e.apiCode())) {
                reported.put(jobId + ":" + phase, true); // the agent moved on (or gave up): nothing to report
            }
            log.warn("KEK rotation {}: report {} not accepted ({})", jobId, phase, e.apiCode());
        }
    }

    private boolean kekJobOpen() {
        Long n = jdbc.queryForObject("""
                select count(*) from ops_job where op_type = 'secret.rotate' and params ->> 'secret' = 'kek'
                  and state in ('SUBMITTING', 'QUEUED', 'RUNNING')""", Long.class);
        return n != null && n > 0;
    }

    /**
     * Scheduled (one replica, hourly): outside a rotation, values under another KEK than the current one (a restored
     * pre-rotation backup, legacy values without key id) are re-sealed, and the ledger is re-chained if needed.
     */
    void sweep() {
        masterKey.reload();
        if (masterKey.nextKid() != null) {
            return; // a rotation is staged: the driver does it
        }
        long other = 0;
        for (Map<String, Object> v : valueCounts()) {
            other += ((Number) v.get("other")).longValue();
        }
        Map<String, Map<String, Long>> counts = new LinkedHashMap<>();
        if (other > 0) {
            counts = resealAll();
            log.info("KEK sweep: values under another KEK re-sealed under {}: {}", masterKey.sealingKid(), counts);
        }
        try {
            Map<String, Object> l = rekeyParticipants(counts);
            if (Boolean.TRUE.equals(l.get("rechained"))) {
                log.info("KEK sweep: erasure ledger re-chained under {}", masterKey.sealingKid());
            }
        } catch (RuntimeException e) {
            log.warn("KEK sweep: erasure ledger not re-chained ({})", e.getMessage());
        }
    }

    // ================================================================== re-sealing

    /** Re-seals every sealed value not under the sealing KEK; counts per purpose. Idempotent, resumable. */
    Map<String, Map<String, Long>> resealAll() {
        Map<String, Map<String, Long>> counts = new LinkedHashMap<>();
        for (SealedColumn c : columns) {
            resealColumn(c, counts);
            if (c.shreddedWhere() != null) {
                Long n = jdbc.queryForObject("select count(*) from " + c.table() + " where " + c.shreddedWhere(), Long.class);
                for (String p : constantPurposes(c)) {
                    bucket(counts, p).merge("shredded", n == null ? 0 : n, Long::sum);
                }
            }
        }
        return counts;
    }

    private void resealColumn(SealedColumn c, Map<String, Map<String, Long>> counts) {
        for (String p : constantPurposes(c)) {
            bucket(counts, p);
        }
        String base = "select " + c.idColumn() + " as id, " + c.purposeSql() + " as purpose, " + c.column() + " as v from "
                + c.table() + " where " + c.column() + " is not null";
        Object last = null;
        long unreadable = 0;
        String unreadableWhy = null;
        while (true) {
            List<Map<String, Object>> rows = last == null
                    ? jdbc.queryForList(base + " order by " + c.idColumn() + " limit " + BATCH)
                    : jdbc.queryForList(base + " and " + c.idColumn() + " > ? order by " + c.idColumn() + " limit " + BATCH, last);
            for (Map<String, Object> r : rows) {
                String purpose = (String) r.get("purpose");
                byte[] v = (byte[]) r.get("v");
                Map<String, Long> b = bucket(counts, purpose);
                try {
                    byte[] n = masterKey.reseal(v, purpose);
                    if (n == null) {
                        b.merge("current", 1L, Long::sum);
                        continue;
                    }
                    int updated = jdbc.update("update " + c.table() + " set " + c.column() + " = ? where " + c.idColumn()
                            + " = ? and " + c.column() + " = ?", n, r.get("id"), v);
                    b.merge(updated == 1 ? "resealed" : "current", 1L, Long::sum); // changed meanwhile: written under the sealing key
                } catch (IllegalStateException e) {
                    b.merge("unreadable", 1L, Long::sum);
                    unreadable++;
                    unreadableWhy = e instanceof MasterKey.KeyUnavailableException ? e.getMessage() : "decryption failed";
                }
            }
            if (rows.size() < BATCH) {
                break;
            }
            last = rows.getLast().get("id");
        }
        if (unreadable > 0) {
            log.warn("KEK re-seal: {} value(s) of {}.{} cannot be opened with any key (last: {})", unreadable, c.table(),
                    c.column(), unreadableWhy);
        }
    }

    private Map<String, Object> rekeyParticipants(Map<String, Map<String, Long>> counts) {
        Map<String, Object> ledger = new LinkedHashMap<>();
        for (KekParticipant p : participants) {
            Map<String, Object> r = p.rekey();
            long entries = r.get("entries") instanceof Number n ? n.longValue() : 0;
            boolean rechained = Boolean.TRUE.equals(r.get("rechained"));
            Map<String, Long> b = bucket(counts, p.name());
            b.merge(rechained ? "resealed" : "current", entries, Long::sum);
            if ("erasure-ledger".equals(p.name())) {
                ledger.putAll(r);
            }
        }
        return ledger;
    }

    private static Map<String, Long> bucket(Map<String, Map<String, Long>> counts, String purpose) {
        return counts.computeIfAbsent(purpose, k -> {
            Map<String, Long> m = new LinkedHashMap<>();
            m.put("resealed", 0L);
            m.put("current", 0L);
            m.put("shredded", 0L);
            m.put("unreadable", 0L);
            return m;
        });
    }

    /** Sealed values per purpose: total, under the sealing KEK, under another KEK (or legacy), shredded. */
    List<Map<String, Object>> valueCounts() {
        byte[] header = MasterKey.headerOf(masterKey.sealingKid());
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (SealedColumn c : columns) {
            for (String p : constantPurposes(c)) {
                out.computeIfAbsent(p, SecretOpsService::emptyCount);
            }
            String sql = "select " + c.purposeSql() + " as purpose, count(" + c.column() + ") as total, count(*) filter (where substring("
                    + c.column() + " from 1 for 7) = ?) as current, "
                    + (c.shreddedWhere() == null ? "0" : "count(*) filter (where " + c.shreddedWhere() + ")") + " as shredded from "
                    + c.table() + " group by 1";
            for (Map<String, Object> r : jdbc.queryForList(sql, (Object) header)) {
                Map<String, Object> m = out.computeIfAbsent((String) r.get("purpose"), SecretOpsService::emptyCount);
                long total = ((Number) r.get("total")).longValue();
                long current = ((Number) r.get("current")).longValue();
                m.merge("total", total, (a, b) -> ((Number) a).longValue() + ((Number) b).longValue());
                m.merge("current", current, (a, b) -> ((Number) a).longValue() + ((Number) b).longValue());
                m.merge("other", total - current, (a, b) -> ((Number) a).longValue() + ((Number) b).longValue());
                m.merge("shredded", ((Number) r.get("shredded")).longValue(), (a, b) -> ((Number) a).longValue() + ((Number) b).longValue());
            }
        }
        return new ArrayList<>(out.values());
    }

    private static Map<String, Object> emptyCount(String purpose) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("purpose", purpose);
        m.put("total", 0L);
        m.put("current", 0L);
        m.put("other", 0L);
        m.put("shredded", 0L);
        return m;
    }

    /** Purposes known without reading the table: a constant {@code 'purpose'} expression. */
    private static List<String> constantPurposes(SealedColumn c) {
        String p = c.purposeSql().strip();
        if (p.matches("^'[a-z0-9-]+'$")) {
            return List.of(p.substring(1, p.length() - 1));
        }
        return List.of();
    }

    private static Instant instant(Object v) {
        if (v instanceof Timestamp t) {
            return t.toInstant();
        }
        if (v instanceof java.time.OffsetDateTime o) {
            return o.toInstant();
        }
        return v instanceof Instant i ? i : null;
    }

    private static String limit(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
