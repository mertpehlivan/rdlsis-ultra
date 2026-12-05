package net.rdlultra.ops.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.ops.OpsEvents;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.RateLimiter;
import net.rdlultra.shared.security.UltraPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Update panel (kurulum-yonetimi.md §6, O5): the agent's verified release view ({@code GET /v1/updates}), the
 * institution's channel / maintenance window / patch auto-update, updates now or scheduled into the window, and the
 * four-eyes manual rollback request. The agent verifies signatures and digests and re-checks every precondition;
 * the API only decides who may start what and when. Jobs go through {@link OpsService} like every other operation.
 */
@Service
class UpdateOpsService {

    private static final Logger log = LoggerFactory.getLogger(UpdateOpsService.class);
    /** Daily check (kurulum-yonetimi §6.1); a failed check is retried sooner. */
    static final Duration CHECK_INTERVAL = Duration.ofHours(24);
    static final Duration CHECK_RETRY = Duration.ofHours(1);
    /** The agent fetches manifests through the egress network (curl, 100 s at most). */
    static final Duration CHECK_TIMEOUT = Duration.ofSeconds(110);
    /** A scheduled update that cannot start this close to the window's end waits for nothing: MISSED. */
    static final Duration LATEST_START = Duration.ofMinutes(20);

    private final OpsService ops;
    private final UpdateStore store;
    private final AgentClient agent;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final RateLimiter rateLimiter;
    private final InstitutionInfo institution;
    private final Clock clock;
    private final boolean mfaRequired;
    private final int actionsPerMinute;

    UpdateOpsService(OpsService ops, UpdateStore store, AgentClient agent, AuditLog audit,
                     ApplicationEventPublisher events, TransactionTemplate tx, RateLimiter rateLimiter,
                     InstitutionInfo institution, Clock clock,
                     @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired,
                     @Value("${app.ops.actions-per-minute:30}") int actionsPerMinute) {
        this.ops = ops;
        this.store = store;
        this.agent = agent;
        this.audit = audit;
        this.events = events;
        this.tx = tx;
        this.rateLimiter = rateLimiter;
        this.institution = institution;
        this.clock = clock;
        this.mfaRequired = mfaRequired;
        this.actionsPerMinute = actionsPerMinute;
    }

    // ================================================================== views

    /** GET updates: agent view (cached manifests, live pre-checks), settings, next window, schedule, history. */
    Map<String, Object> overview() {
        UpdateStore.Settings st = store.settings();
        Map<String, Object> m = base();
        JsonNode view = null;
        if (agent.configured()) {
            try {
                view = agent.get("/v1/updates", Map.of("channel", st.channel()));
            } catch (AgentException e) {
                m.put("agentError", e.apiCode());
            }
        }
        m.put("agent", view);
        m.put("settings", settings(st));
        m.put("scheduled", store.pending().orElse(null));
        m.put("schedules", store.schedules(10));
        m.put("history", store.history(20));
        m.put("updateOpen", store.updateOpen());
        return m;
    }

    /** Overview card "Bekleyen güncelleme" (status): the API's record of the last daily check and the schedule. */
    Map<String, Object> summary() {
        UpdateStore.Settings st = store.settings();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("channel", st.channel());
        m.put("autoUpdate", st.autoUpdate());
        m.put("lastCheckAt", st.lastCheckAt());
        m.put("lastCheckError", st.lastCheckError());
        m.put("latestVersion", st.latestVersion());
        m.put("latestEligible", st.latestEligible());
        m.put("scheduled", store.pending().orElse(null));
        m.put("updateOpen", store.updateOpen());
        return m;
    }

    private Map<String, Object> settings(UpdateStore.Settings st) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("channel", st.channel());
        m.put("autoUpdate", st.autoUpdate());
        m.put("windowDay", st.windowDay());
        m.put("windowStart", st.windowStart().toString());
        m.put("windowMinutes", st.windowMinutes());
        m.put("timeZone", st.timeZone());
        UpdateRules.Window w = window(st);
        m.put("nextWindow", w == null ? null : Map.of("start", w.start(), "end", w.end()));
        m.put("inWindow", w != null && w.contains(clock.instant()));
        m.put("lastCheckAt", st.lastCheckAt());
        m.put("lastCheckError", st.lastCheckError());
        m.put("latestVersion", st.latestVersion());
        m.put("latestEligible", st.latestEligible());
        m.put("updatedAt", st.updatedAt());
        m.put("updatedByName", st.updatedByName());
        return m;
    }

    private UpdateRules.Window window(UpdateStore.Settings st) {
        try {
            return UpdateRules.next(clock.instant(), st.windowDay(), st.windowStart(), st.windowMinutes(), ZoneId.of(st.timeZone()));
        } catch (RuntimeException e) {
            log.warn("update window not computable: {}", e.toString());
            return null;
        }
    }

    // ================================================================== check

    /** POST updates/check: the agent fetches and verifies the channel's manifest now (audited, rate limited). */
    Map<String, Object> checkNow() {
        UltraPrincipal me = actor();
        ops.requireAgent();
        UpdateStore.Settings st = store.settings();
        JsonNode view = agent.get("/v1/updates", Map.of("refresh", "1", "channel", st.channel()), CHECK_TIMEOUT, 0);
        recordCheck(view);
        audit.record(AuditEntry.of("ops.update.check", "OpsUpdateSettings", "1")
                .withChanges(mapOf("channel", st.channel(), "by", me.userId().toString(),
                        "latest", OpsService.text(view.path("latest"), "version"),
                        "error", OpsService.text(view.path("checkError"), "code"))));
        return overview();
    }

    /** Stores the outcome of a check; announces an installable release once per version. */
    private void recordCheck(JsonNode view) {
        JsonNode latest = view.path("latest");
        String version = latest.isObject() ? OpsService.text(latest, "version") : null;
        Boolean eligible = latest.isObject() ? latest.path("eligible").asBoolean(false) : null;
        String error = OpsService.text(view.path("checkError"), "code");
        boolean patch = latest.path("patch").asBoolean(false);
        // in a transaction: module listeners receive the event after commit
        tx.executeWithoutResult(s -> {
            store.saveCheck(clock.instant(), error, version, eligible);
            if (version != null && Boolean.TRUE.equals(eligible) && store.claimNotified(version)) {
                events.publishEvent(new OpsEvents.UpdateAvailable(version, patch));
            }
        });
    }

    /**
     * An update or rollback changed the installed version: the overview card's "latest" is re-evaluated against it
     * from the agent's verified cache (no download; the daily check is not counted).
     */
    @ApplicationModuleListener
    public void onJobFinished(OpsEvents.JobFinished e) {
        if (e.operation() == null || !e.operation().startsWith("update.") || !agent.configured()) {
            return;
        }
        try {
            JsonNode latest = agent.get("/v1/updates", Map.of("channel", store.settings().channel())).path("latest");
            store.saveLatest(latest.isObject() ? OpsService.text(latest, "version") : null,
                    latest.isObject() ? latest.path("eligible").asBoolean(false) : null);
        } catch (AgentException ex) {
            log.debug("latest release not re-evaluated after {}: {}", e.operation(), ex.apiCode());
        }
    }

    // ================================================================== run now / schedule

    record RunInput(String version, String reason) {
    }

    /** POST updates/run: start update.run now (MFA, reason; a release the agent lists as eligible, pre-checks green). */
    Map<String, Object> runNow(RunInput in) {
        UltraPrincipal me = actor();
        requireMfa(me);
        String version = UpdateRules.version(in == null ? null : in.version());
        String reason = OpsRules.reason(in == null ? null : in.reason(), true);
        ops.requireAgent();
        if (store.updateOpen()) {
            throw new DomainException.Conflict("update_in_progress", "An update or rollback is already waiting or running");
        }
        if (store.pending().isPresent()) {
            throw new DomainException.Conflict("update_scheduled",
                    "An update is scheduled for the maintenance window; cancel it before updating now");
        }
        JsonNode view = agent.get("/v1/updates", Map.of("channel", store.settings().channel()));
        requireEligible(view, version);
        List<String> failed = failedChecks(view);
        if (!failed.isEmpty()) {
            throw new DomainException.Conflict("prechecks_failed", "Pre-checks failed: " + String.join(", ", failed));
        }
        return ops.submitNew("update.run", Map.of("version", version), reason, "ops.update.run");
    }

    /** POST updates/schedule: run update.run in the next maintenance window (cancellable until it starts). */
    Map<String, Object> schedule(RunInput in) {
        UltraPrincipal me = actor();
        requireMfa(me);
        String version = UpdateRules.version(in == null ? null : in.version());
        String reason = OpsRules.reason(in == null ? null : in.reason(), true);
        ops.requireAgent();
        if (store.pending().isPresent()) {
            throw new DomainException.Conflict("update_scheduled", "An update is already scheduled; cancel it first");
        }
        UpdateStore.Settings st = store.settings();
        requireEligible(agent.get("/v1/updates", Map.of("channel", st.channel())), version);
        UpdateRules.Window w = window(st);
        if (w == null) {
            throw new DomainException.Invalid("invalid_window", "The maintenance window settings are not valid");
        }
        if (!w.end().minus(LATEST_START).isAfter(clock.instant())) {
            // the current window is about to close: use the next one
            w = UpdateRules.next(w.end(), st.windowDay(), st.windowStart(), st.windowMinutes(), ZoneId.of(st.timeZone()));
        }
        UUID id = Ids.newId();
        Instant now = clock.instant();
        UpdateRules.Window win = w;
        try {
            tx.executeWithoutResult(s -> {
                store.insertSchedule(id, version, win.start(), win.end(), reason, me.userId(), now);
                audit.record(AuditEntry.of("ops.update.scheduled", "OpsUpdateSchedule", id).withChanges(mapOf(
                        "version", version, "windowStart", win.start().toString(), "windowEnd", win.end().toString(),
                        "timeZone", st.timeZone())).withReason(reason));
            });
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new DomainException.Conflict("update_scheduled", "An update is already scheduled; cancel it first");
        }
        return store.schedule(id).orElseThrow();
    }

    /** POST updates/schedule/{id}/cancel: only while it waits for the window. */
    Map<String, Object> cancelSchedule(UUID id, String reason) {
        UltraPrincipal me = actor();
        String r = OpsRules.reason(reason, true);
        Map<String, Object> cur = store.schedule(id).orElseThrow(() -> new DomainException.NotFound("OpsUpdateSchedule", id));
        boolean ok = Boolean.TRUE.equals(tx.execute(s -> {
            if (!store.cancel(id, me.userId(), r, clock.instant())) {
                return false;
            }
            audit.record(AuditEntry.of("ops.update.schedule_cancelled", "OpsUpdateSchedule", id)
                    .withChanges(Map.of("version", cur.get("version"))).withReason(r));
            return true;
        }));
        if (!ok) {
            throw new DomainException.Conflict("schedule_not_pending",
                    "The scheduled update has already started or ended; cancel the running job in the job centre instead");
        }
        return store.schedule(id).orElseThrow();
    }

    private static void requireEligible(JsonNode view, String version) {
        JsonNode rel = null;
        for (JsonNode r : view.path("available")) {
            if (version.equals(OpsService.text(r, "version"))) {
                rel = r;
            }
        }
        if (rel == null) {
            throw new DomainException.Invalid("update_not_available",
                    "Release " + version + " is not among the verified releases the agent offers (check for updates first)");
        }
        if (!rel.path("eligible").asBoolean(false)) {
            String why = OpsService.text(rel, "ineligibleReason");
            throw new DomainException.Invalid("update_not_eligible",
                    "Release " + version + " cannot be installed on this version (" + (why == null ? "not eligible" : why) + ")");
        }
    }

    private static List<String> failedChecks(JsonNode view) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : view.path("checks")) {
            if (!c.path("ok").asBoolean(false)) {
                out.add(String.valueOf(OpsService.text(c, "name")));
            }
        }
        return out;
    }

    // ================================================================== settings

    record SettingsInput(String channel, Boolean autoUpdate, Integer windowDay, String windowStart, Integer windowMinutes,
                         String timeZone, String reason) {
    }

    /** PUT updates/settings: channel, patch auto-update (default off) and the maintenance window (MFA, reason, audit). */
    Map<String, Object> updateSettings(SettingsInput in) {
        UltraPrincipal me = actor();
        requireMfa(me);
        if (in == null) {
            throw new DomainException.Invalid("invalid_params", "Settings are required");
        }
        UpdateStore.Settings cur = store.settings();
        String channel = in.channel() == null ? cur.channel() : UpdateRules.channel(in.channel());
        boolean auto = in.autoUpdate() == null ? cur.autoUpdate() : in.autoUpdate();
        int day = in.windowDay() == null ? cur.windowDay() : UpdateRules.day(in.windowDay());
        LocalTime start = in.windowStart() == null ? cur.windowStart() : UpdateRules.startTime(in.windowStart());
        int minutes = in.windowMinutes() == null ? cur.windowMinutes() : UpdateRules.minutes(in.windowMinutes());
        String tz = in.timeZone() == null ? cur.timeZone() : UpdateRules.zone(in.timeZone()).getId();
        if (channel.equals(cur.channel()) && auto == cur.autoUpdate() && day == cur.windowDay()
                && start.equals(cur.windowStart()) && minutes == cur.windowMinutes() && tz.equals(cur.timeZone())) {
            return settings(cur);
        }
        String r = OpsRules.reason(in.reason(), true);
        Map<String, Object> changes = new LinkedHashMap<>();
        diff(changes, "channel", cur.channel(), channel);
        diff(changes, "autoUpdate", cur.autoUpdate(), auto);
        diff(changes, "windowDay", cur.windowDay(), day);
        diff(changes, "windowStart", cur.windowStart().toString(), start.toString());
        diff(changes, "windowMinutes", cur.windowMinutes(), minutes);
        diff(changes, "timeZone", cur.timeZone(), tz);
        tx.executeWithoutResult(s -> {
            store.saveSettings(channel, auto, day, start, minutes, tz, me.userId(), clock.instant());
            if (!channel.equals(cur.channel())) {
                store.saveCheck(null, null, null, null); // the other channel has not been checked yet
            }
            audit.record(AuditEntry.of(auto && !cur.autoUpdate() ? "ops.update.auto_enabled" : "ops.update.settings",
                    "OpsUpdateSettings", "1").withChanges(changes).withReason(r));
        });
        return settings(store.settings());
    }

    private static void diff(Map<String, Object> m, String k, Object a, Object b) {
        if (!a.equals(b)) {
            m.put(k, List.of(a, b));
        }
    }

    // ================================================================== manual rollback (four-eyes)

    /**
     * update.rollback request (K30): MFA, the typed confirmation "GERİ AL &lt;institution short name&gt;", a reason,
     * and a rollback the agent currently offers (last successful update within 7 days). The version it offers is
     * recorded in the request so the approver sees exactly what is rolled back to; the agent re-checks on approval.
     */
    Map<String, Object> requestRollback(Map<String, Object> params, String reason, String confirmation) {
        UltraPrincipal me = actor();
        requireMfa(me);
        Map<String, Object> p = new LinkedHashMap<>(OpsRules.fourEyesParams("update.rollback", params));
        OpsRules.reason(reason, true);
        String shortName = institution.current().map(InstitutionInfo.Institution::shortName).orElse(null);
        if (!OpsRules.rollbackConfirmed(confirmation, shortName)) {
            throw new DomainException.Invalid("confirmation_mismatch",
                    "Type the confirmation exactly: GERİ AL" + (shortName == null || shortName.isBlank() ? "" : " " + shortName.strip()));
        }
        ops.requireAgent();
        if (store.updateOpen()) {
            throw new DomainException.Conflict("update_in_progress", "An update or rollback is already waiting or running");
        }
        JsonNode offer = agent.get("/v1/updates", Map.of("channel", store.settings().channel())).path("rollback");
        String to = OpsService.text(offer, "toVersion");
        if (!offer.path("available").asBoolean(false) || to == null) {
            throw new DomainException.Invalid("rollback_not_available",
                    "No rollback is offered (only the last successful update, for 7 days)");
        }
        if (p.get("toVersion") != null && !to.equals(p.get("toVersion"))) {
            throw new DomainException.Invalid("rollback_not_available", "The agent offers a rollback to " + to + " only");
        }
        p.put("toVersion", to);
        return ops.requestApproval("update.rollback", p, reason, confirmation);
    }

    // ================================================================== scheduler

    /**
     * Scheduler tick (one replica): daily check, scheduled updates whose window opened, and — when enabled — the
     * automatic patch update inside the window. Never throws for agent problems.
     */
    void scheduledJobs() {
        if (!agent.configured()) {
            return;
        }
        Instant now = clock.instant();
        UpdateStore.Settings st = store.settings();
        if (st.lastCheckAt() == null
                || !st.lastCheckAt().plus(st.lastCheckError() == null ? CHECK_INTERVAL : CHECK_RETRY).isAfter(now)) {
            try {
                recordCheck(agent.get("/v1/updates", Map.of("refresh", "1", "channel", st.channel()), CHECK_TIMEOUT, 0));
            } catch (AgentException e) {
                log.debug("update check: agent problem {}", e.apiCode());
                store.saveCheck(now, e.apiCode(), st.latestVersion(), st.latestEligible());
            }
        }
        Optional<Map<String, Object>> pending = store.pending();
        if (pending.isPresent()) {
            startScheduled(pending.get(), now);
            return;
        }
        if (st.autoUpdate()) {
            autoUpdate(st, now);
        }
    }

    private void startScheduled(Map<String, Object> s, Instant now) {
        UUID id = (UUID) s.get("id");
        Instant start = (Instant) s.get("windowStart");
        Instant end = (Instant) s.get("windowEnd");
        if (now.isBefore(start)) {
            return;
        }
        if (!now.isBefore(end.minus(LATEST_START))) {
            tx.executeWithoutResult(t -> {
                if (store.close(id, "MISSED", null, now)) {
                    audit.record(AuditEntry.of("ops.update.schedule_missed", "OpsUpdateSchedule", id)
                            .withChanges(Map.of("version", s.get("version"))));
                }
            });
            return;
        }
        if (store.updateOpen()) {
            return; // another update/rollback is in progress: wait inside the window
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("version", s.get("version"));
        params.put("window", Map.of("start", start.toString(), "end", end.toString()));
        UUID job = ops.submitScheduled("update.run", params, "scheduled in the maintenance window: " + s.get("reason"),
                "ops.update.run", (UUID) s.get("requestedBy"));
        store.close(id, "STARTED", job, clock.instant());
    }

    /** Automatic patch update (opt-in): the newest eligible x.y.Z release, inside the window, once per version. */
    private void autoUpdate(UpdateStore.Settings st, Instant now) {
        UpdateRules.Window w;
        try {
            w = UpdateRules.current(now, st.windowDay(), st.windowStart(), st.windowMinutes(), ZoneId.of(st.timeZone()));
        } catch (RuntimeException e) {
            return;
        }
        if (w == null || !now.isBefore(w.end().minus(LATEST_START)) || store.updateOpen()) {
            return;
        }
        JsonNode view;
        try {
            view = agent.get("/v1/updates", Map.of("channel", st.channel()));
        } catch (AgentException e) {
            return;
        }
        String best = null;
        for (JsonNode r : view.path("available")) {
            String v = OpsService.text(r, "version");
            if (UpdateRules.valid(v) && r.path("patch").asBoolean(false) && r.path("eligible").asBoolean(false)
                    && (best == null || UpdateRules.compare(v, best) > 0)) {
                best = v;
            }
        }
        if (best == null || store.autoAttempted(best) || !failedChecks(view).isEmpty()) {
            return; // a failed automatic attempt is never retried automatically; pre-checks are retried next tick
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("version", best);
        params.put("window", Map.of("start", w.start().toString(), "end", w.end().toString()));
        params.put("patchOnly", true);
        ops.submitSystem("update.run", params, "automatic patch update in the maintenance window", "ops.update.auto");
    }

    // ================================================================== helpers

    private Map<String, Object> base() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        if (!agent.configured()) {
            m.put("agentConfigProblem", agent.configurationProblem());
        }
        m.put("agentError", null);
        return m;
    }

    private UltraPrincipal actor() {
        UltraPrincipal me = CurrentUser.require();
        rateLimiter.hit("ops-action", me.userId().toString(), actionsPerMinute, Duration.ofMinutes(1));
        return me;
    }

    private void requireMfa(UltraPrincipal me) {
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "This action needs an MFA-verified session");
        }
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
