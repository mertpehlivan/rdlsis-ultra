package net.rdlultra.ops.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.ErasureLedger;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Backup panel (kurulum-yonetimi.md §7, O4): restore drills and their quarterly schedule, the offsite target
 * (credentials sealed with the KEK, never shown back), one-time download links, and the system jobs the scheduler
 * starts (drill, nightly offsite copy). Jobs go through {@link OpsService} like every other operation.
 */
@Service
class BackupOpsService {

    private static final Logger log = LoggerFactory.getLogger(BackupOpsService.class);
    /** A one-time download link is valid this long (kurulum-yonetimi §7). */
    static final Duration LINK_TTL = Duration.ofMinutes(15);
    static final String LINK_PREFIX = "ops:dl:";
    static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    /** A scheduled offsite copy that failed is retried after this long. */
    static final Duration OFFSITE_RETRY = Duration.ofHours(6);
    /** A scheduled drill that failed is retried after this long (not every scheduler tick). */
    static final Duration DRILL_RETRY = Duration.ofDays(1);

    private final OpsService ops;
    private final BackupStore store;
    private final AgentClient agent;
    private final AuditLog audit;
    private final MasterKey masterKey;
    private final StringRedisTemplate redis;
    private final TransactionTemplate tx;
    private final RateLimiter rateLimiter;
    private final ErasureLedger ledger;
    private final Clock clock;
    private final boolean mfaRequired;
    private final boolean allowHttpOffsite;
    private final int retentionDays;
    private final ConfigStore config;
    private final SecureRandom random = new SecureRandom();

    BackupOpsService(OpsService ops, BackupStore store, AgentClient agent, AuditLog audit, MasterKey masterKey,
                     StringRedisTemplate redis, TransactionTemplate tx, RateLimiter rateLimiter, ErasureLedger ledger,
                     Clock clock, @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired,
                     @Value("${app.ops.offsite-allow-http:false}") boolean allowHttpOffsite,
                     @Value("${app.ops.backup-retention-days:35}") int retentionDays, ConfigStore config) {
        this.ops = ops;
        this.store = store;
        this.agent = agent;
        this.audit = audit;
        this.masterKey = masterKey;
        this.redis = redis;
        this.tx = tx;
        this.rateLimiter = rateLimiter;
        this.ledger = ledger;
        this.clock = clock;
        this.mfaRequired = mfaRequired;
        this.allowHttpOffsite = allowHttpOffsite;
        this.retentionDays = retentionDays;
        this.config = config;
    }

    // ================================================================== backup list extras

    /** Members added to GET backups: offsite status per backup, drill schedule, erasure ledger, retention. */
    Map<String, Object> extras() {
        BackupStore.Settings st = store.settings();
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> off = new LinkedHashMap<>();
        off.put("configured", st.offsiteConfigJson() != null && st.offsiteSecret() != null);
        off.put("enabled", st.offsiteEnabled());
        off.put("kind", st.offsiteKind());
        off.put("lastTest", store.lastTest(st.offsiteConfigJson()));
        off.put("copies", store.offsiteCopies(st.offsiteConfigJson()));
        m.put("offsite", off);
        m.put("drills", drillSchedule(st));
        ErasureLedger.Status ls = ledger.status();
        Map<String, Object> el = new LinkedHashMap<>();
        el.put("available", ls.available());
        el.put("entries", ls.entries());
        el.put("erasures", ls.erasures());
        el.put("verified", ls.verified());
        el.put("lastEntryAt", ls.lastEntryAt());
        el.put("problem", ls.problem());
        el.put("reapplied", ls.reapplied());
        el.put("lastReplayAt", ls.lastReplayAt());
        m.put("erasureLedger", el);
        // local retention: infrastructure setting (ops_setting backup.retentionDays, O3); env only before the first read
        m.put("retentionDays", config.activeRetentionDays().orElse(retentionDays));
        return m;
    }

    // ================================================================== drills

    private Map<String, Object> drillSchedule(BackupStore.Settings st) {
        Map<String, Object> last = store.lastDrill();
        Instant lastAt = last == null ? null : BackupStore.instant(last.get("requested_at"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", st.drillEnabled());
        m.put("intervalDays", st.drillIntervalDays());
        m.put("updatedAt", st.updatedAt());
        m.put("lastAt", lastAt);
        m.put("lastPassed", last == null || !OpsStore.TERMINAL.contains(String.valueOf(last.get("state"))) ? null
                : "SUCCEEDED".equals(last.get("state")));
        m.put("nextDueAt", !st.drillEnabled() ? null
                : lastAt == null ? clock.instant() : lastAt.plus(Duration.ofDays(st.drillIntervalDays())));
        return m;
    }

    Map<String, Object> drills() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schedule", drillSchedule(store.settings()));
        m.put("items", store.drills(50));
        return m;
    }

    Map<String, Object> updateDrillSchedule(Boolean enabled, Integer intervalDays, String reason) {
        UltraPrincipal me = actor();
        BackupStore.Settings cur = store.settings();
        boolean en = enabled == null ? cur.drillEnabled() : enabled;
        int days = intervalDays == null ? cur.drillIntervalDays() : intervalDays;
        if (days < 30 || days > 366) {
            throw new DomainException.Invalid("invalid_interval", "The drill interval must be 30–366 days");
        }
        if (en == cur.drillEnabled() && days == cur.drillIntervalDays()) {
            return drillSchedule(cur);
        }
        String r = OpsRules.reason(reason, true);
        tx.executeWithoutResult(s -> {
            store.saveDrill(en, days, me.userId(), clock.instant());
            audit.record(AuditEntry.of(en ? "ops.backup.drill_schedule" : "ops.backup.drill_schedule_disabled",
                    "OpsBackupSettings", "1").withChanges(Map.of("enabled", List.of(cur.drillEnabled(), en),
                    "intervalDays", List.of(cur.drillIntervalDays(), days))).withReason(r));
        });
        return drillSchedule(store.settings());
    }

    // ================================================================== offsite

    @SuppressWarnings("unchecked")
    Map<String, Object> offsite() {
        BackupStore.Settings st = store.settings();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("configured", st.offsiteConfigJson() != null && st.offsiteSecret() != null);
        m.put("enabled", st.offsiteEnabled());
        m.put("kind", st.offsiteKind());
        Map<String, Object> cfg = st.offsiteConfigJson() == null ? Map.of() : Json.read(st.offsiteConfigJson(), Map.class);
        Map<String, Object> s3 = new LinkedHashMap<>();
        Map<String, Object> sftp = new LinkedHashMap<>();
        if ("s3".equals(st.offsiteKind())) {
            for (String k : List.of("endpoint", "region", "bucket", "prefix", "pathStyle")) {
                s3.put(k, cfg.get(k));
            }
        } else if ("sftp".equals(st.offsiteKind())) {
            for (String k : List.of("host", "port", "username", "path", "hostKey")) {
                sftp.put(k, cfg.get(k));
            }
        }
        m.put("s3", s3.isEmpty() ? null : s3);
        m.put("sftp", sftp.isEmpty() ? null : sftp);
        m.put("retentionDays", st.offsiteRetentionDays());
        Map<String, Object> set = new LinkedHashMap<>();
        Map<String, Object> secrets = st.offsiteSecret() == null ? Map.of()
                : Json.read(masterKey.openString(st.offsiteSecret(), OpsService.OFFSITE_SECRET_PURPOSE), Map.class);
        for (String k : List.of("accessKeyId", "secretAccessKey", "password", "privateKey")) {
            set.put(k, secrets.containsKey(k)); // only whether a value is stored: never the value
        }
        m.put("secretsSet", set);
        m.put("updatedAt", st.updatedAt());
        m.put("updatedByName", st.updatedByName());
        m.put("lastTest", store.lastTest(st.offsiteConfigJson()));
        return m;
    }

    record OffsiteInput(Boolean enabled, String kind, OffsiteConfig.S3 s3, OffsiteConfig.Sftp sftp, Integer retentionDays,
                        OffsiteConfig.Secrets secrets, String reason) {
    }

    /**
     * Saves the target. Credentials are optional when the kind is unchanged (the stored ones are kept); new ones
     * replace the stored set. Audited without any credential value (only which members changed).
     */
    Map<String, Object> updateOffsite(OffsiteInput in) {
        UltraPrincipal me = actor();
        requireMfa(me);
        if (in == null) {
            throw new DomainException.Invalid("invalid_params", "Body required");
        }
        saveOffsite(in, me.userId(), OpsRules.reason(in.reason(), true));
        return offsite();
    }

    /**
     * Stores the target (validated as in the panel) for {@code userId} (null = the setup wizard, before any account
     * exists). Credentials: absent with the same kind = the stored ones are kept.
     */
    @SuppressWarnings("unchecked")
    void saveOffsite(OffsiteInput in, UUID userId, String r) {
        Map<String, Object> target = OffsiteConfig.target(in.kind(), in.s3(), in.sftp(), allowHttpOffsite);
        String kind = (String) target.get("kind");
        int retention = in.retentionDays() == null ? 90 : in.retentionDays();
        if (retention < 0 || retention > 3650) {
            throw new DomainException.Invalid("invalid_retention", "retentionDays must be 0–3650 (0 = keep everything)");
        }
        BackupStore.Settings cur = store.settings();
        OffsiteConfig.Secrets given = in.secrets() == null ? new OffsiteConfig.Secrets(null, null, null, null) : in.secrets();
        Map<String, String> secrets;
        boolean secretsChanged;
        if (given.empty() && kind.equals(cur.offsiteKind()) && cur.offsiteSecret() != null) {
            secrets = Json.read(masterKey.openString(cur.offsiteSecret(), OpsService.OFFSITE_SECRET_PURPOSE), Map.class);
            secretsChanged = false;
        } else {
            secrets = OffsiteConfig.secrets(kind, given);
            secretsChanged = true;
        }
        boolean enabled = in.enabled() == null || in.enabled();
        byte[] sealed = masterKey.sealString(Json.write(secrets), OpsService.OFFSITE_SECRET_PURPOSE);
        tx.executeWithoutResult(s -> {
            store.saveOffsite(enabled, kind, Json.write(target), sealed, retention, userId, clock.instant());
            Map<String, Object> changes = new LinkedHashMap<>();
            changes.put("enabled", enabled);
            changes.put("kind", kind);
            changes.put("target", describe(target));
            changes.put("retentionDays", retention);
            changes.put("credentialsReplaced", secretsChanged);
            changes.put("credentialFields", List.copyOf(secrets.keySet()));
            audit.record(AuditEntry.of("ops.backup.offsite_settings", "OpsBackupSettings", "1").withChanges(changes).withReason(r));
        });
    }

    /** Write-read test of the stored target as a setup-wizard job (origin setup). */
    UUID testOffsiteForSetup() {
        BackupStore.Settings st = requireOffsite(false);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("mode", "test");
        params.put("target", Json.read(st.offsiteConfigJson(), Map.class));
        return ops.submitAs("backup.offsite", params, "setup wizard: offsite write-read test", "ops.backup.offsite_test",
                null, "setup", true);
    }

    /** True when an offsite target with credentials is stored (setup wizard: "secretsSet"). */
    boolean offsiteStored() {
        BackupStore.Settings st = store.settings();
        return st.offsiteConfigJson() != null && st.offsiteSecret() != null;
    }

    /** Write-read test of the stored target (non-destructive job). */
    Map<String, Object> testOffsite(String reason) {
        BackupStore.Settings st = requireOffsite(false);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("mode", "test");
        params.put("target", Json.read(st.offsiteConfigJson(), Map.class));
        return ops.submitNew("backup.offsite", params, OpsRules.reason(reason, false), "ops.backup.offsite_test");
    }

    /** Copy one backup to the stored target now. */
    Map<String, Object> copyOffsite(String backupId, String reason) {
        String id = OpsRules.backupId(backupId);
        BackupStore.Settings st = requireOffsite(false);
        return ops.submitNew("backup.offsite", copyParams(st, id), OpsRules.reason(reason, false), "ops.backup.offsite_copy");
    }

    private static Map<String, Object> copyParams(BackupStore.Settings st, String id) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("mode", "copy");
        params.put("backup", id);
        params.put("target", Json.read(st.offsiteConfigJson(), Map.class));
        if (st.offsiteRetentionDays() > 0) {
            params.put("retentionDays", st.offsiteRetentionDays());
        }
        return params;
    }

    private BackupStore.Settings requireOffsite(boolean mustBeEnabled) {
        BackupStore.Settings st = store.settings();
        if (st.offsiteConfigJson() == null || st.offsiteSecret() == null) {
            throw new DomainException.Conflict("offsite_not_configured", "No offsite target is configured");
        }
        if (mustBeEnabled && !st.offsiteEnabled()) {
            throw new DomainException.Conflict("offsite_disabled", "Offsite copies are disabled");
        }
        return st;
    }

    private static String describe(Map<String, Object> t) {
        return "s3".equals(t.get("kind"))
                ? "s3 " + t.get("endpoint") + " " + t.get("bucket") + (t.get("prefix") == null ? "" : "/" + t.get("prefix"))
                : "sftp " + t.get("username") + "@" + t.get("host") + ":" + t.get("port") + " " + t.get("path");
    }

    // ================================================================== download links

    /**
     * Issues a single-use link valid for 15 minutes to the still-encrypted backup (a tar of exactly the files of its
     * manifest, streamed by the agent). Only the issuing operator can use it, in a session with the same rights.
     * The link lives in Valkey (hash of the token only), so a database restore cannot resurrect it.
     */
    Map<String, Object> downloadLink(String backupId, String reason) {
        UltraPrincipal me = actor();
        requireMfa(me);
        String r = OpsRules.reason(reason, true);
        String id = OpsRules.backupId(backupId);
        if ("latest".equals(id)) {
            throw new DomainException.Invalid("invalid_backup_id", "Download needs a backup id, not \"latest\"");
        }
        ops.requireAgent();
        JsonNode list = agent.get("/v1/backups", Map.of());
        boolean valid = false;
        for (JsonNode b : list.path("backups")) {
            valid |= id.equals(OpsService.text(b, "id")) && "valid".equals(OpsService.text(b, "status"));
        }
        if (!valid) {
            throw new DomainException.Invalid("backup_not_downloadable", "Only a backup the agent has verified as valid can be downloaded");
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant now = clock.instant();
        Instant expires = now.plus(LINK_TTL);
        redis.opsForValue().set(LINK_PREFIX + Hashing.sha256Hex(token),
                Json.write(Map.of("backup", id, "user", me.userId().toString(), "issuedAt", now.toString())), LINK_TTL);
        audit.record(AuditEntry.of("ops.backup.download_link", "Backup", id)
                .withChanges(Map.of("expiresAt", expires.toString())).withReason(r));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", "/api/v1/ops-download/" + token);
        m.put("expiresAt", expires);
        m.put("backup", id);
        return m;
    }

    /** Consumes a link (exactly once) for the current user; returns the backup id. */
    @SuppressWarnings("unchecked")
    String consumeLink(String token) {
        UltraPrincipal me = CurrentUser.require();
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw linkInvalid();
        }
        String key = LINK_PREFIX + Hashing.sha256Hex(token);
        String v = redis.opsForValue().get(key);
        if (v == null) {
            throw linkInvalid();
        }
        Map<String, Object> link = Json.read(v, Map.class);
        if (!me.userId().toString().equals(link.get("user"))) {
            audit.record(AuditEntry.of("ops.backup.download_refused", "Backup", String.valueOf(link.get("backup")))
                    .withChanges(Map.of("reason", "link issued to another user")));
            throw new DomainException.Forbidden("download_link_not_yours", "This download link was issued to another user");
        }
        if (redis.opsForValue().getAndDelete(key) == null) {
            throw linkInvalid(); // used concurrently
        }
        return String.valueOf(link.get("backup"));
    }

    void auditDownload(String backupId, long bytes, boolean complete) {
        audit.record(AuditEntry.of("ops.backup.download", "Backup", backupId)
                .withChanges(Map.of("bytes", bytes, "complete", complete)));
    }

    private static DomainException linkInvalid() {
        // 404 not_found: invalid, expired (15 min) or already used — deliberately indistinguishable
        return new DomainException.NotFound("Download link", "(invalid, expired or already used)");
    }

    // ================================================================== scheduler (system jobs)

    /**
     * Quarterly restore drill (configurable, can be switched off) and the offsite copy of the newest valid backup that
     * has no successful copy on the current target yet (nightly after the backup; failures retried every 6 h).
     */
    void scheduledJobs() {
        if (!agent.configured()) {
            return;
        }
        BackupStore.Settings st = store.settings();
        JsonNode list;
        try {
            list = agent.get("/v1/backups", Map.of());
        } catch (AgentException e) {
            log.debug("backup scheduler: agent not reachable ({})", e.apiCode());
            return;
        }
        String newestValid = null;
        for (JsonNode b : list.path("backups")) { // newest first
            if ("valid".equals(OpsService.text(b, "status"))) {
                newestValid = OpsService.text(b, "id");
                break;
            }
        }
        if (newestValid == null) {
            return;
        }
        Instant now = clock.instant();
        if (st.drillEnabled() && !store.open("backup.verify", "drill", "true")) {
            Map<String, Object> last = store.lastDrill();
            Instant lastAt = last == null ? null : BackupStore.instant(last.get("requested_at"));
            boolean failed = last != null && !"SUCCEEDED".equals(last.get("state"));
            Duration wait = failed ? DRILL_RETRY : Duration.ofDays(st.drillIntervalDays());
            if (lastAt == null || !lastAt.plus(wait).isAfter(now)) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("backup", newestValid);
                params.put("drill", true);
                ops.submitSystem("backup.verify", params, "scheduled restore drill (every " + st.drillIntervalDays() + " days)",
                        "ops.backup.drill");
            }
        }
        if (st.offsiteEnabled() && st.offsiteConfigJson() != null && st.offsiteSecret() != null
                && !store.open("backup.offsite", null, null)) {
            Map<String, Object> copy = store.offsiteCopies(st.offsiteConfigJson()).get(newestValid);
            Instant lastTry = copy == null ? null : (Instant) copy.get("requestedAt");
            boolean done = copy != null && "SUCCEEDED".equals(copy.get("state"));
            if (!done && (lastTry == null || !lastTry.plus(OFFSITE_RETRY).isAfter(now))) {
                ops.submitSystem("backup.offsite", copyParams(st, newestValid), "scheduled offsite copy", "ops.backup.offsite_copy");
            }
        }
    }

    // ================================================================== helpers

    private UltraPrincipal actor() {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), 30, Duration.ofMinutes(1));
        return me;
    }

    private void requireMfa(UltraPrincipal me) {
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "This action needs an MFA-verified session");
        }
    }

    static UUID uuid(Object o) {
        return o instanceof UUID u ? u : null;
    }
}
