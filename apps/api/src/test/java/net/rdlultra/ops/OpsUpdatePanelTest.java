package net.rdlultra.ops;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.lang.reflect.Method;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O5 update panel API against a signature-verifying fake agent: the agent's verified release view, settings (channel,
 * window, patch auto-update), the daily check and its once-per-version notification, update now (eligibility and
 * pre-checks), scheduling into the maintenance window (cancel, start as a system job, missed window), the automatic
 * patch update, the four-eyes manual rollback, and notifications of every operator about update outcomes.
 */
@IntegrationTest
class OpsUpdatePanelTest {

    static final FakeAgent AGENT;

    static {
        try {
            AGENT = new FakeAgent();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void agent(DynamicPropertyRegistry r) {
        r.add("app.ops.agent.base-url", AGENT::baseUrl);
        r.add("app.ops.agent.hmac-key", () -> FakeAgent.KEY_B64);
        r.add("app.ops.actions-per-minute", () -> "1000");
        r.add("app.ops.backup-schedule-initial-delay", () -> "PT1H");
        r.add("app.ops.update-schedule-initial-delay", () -> "PT1H"); // driven explicitly below
        r.add("app.ops.mirror-interval", () -> "PT1H");
    }

    @AfterAll
    static void stop() {
        AGENT.server.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ApplicationContext ctx;

    static final String OPS = "/api/v1/admin/ops";
    private static TestClient secondAdmin;

    @BeforeEach
    void reset() {
        AGENT.updates = FakeAgent.defaultUpdates();
        AGENT.updatesProblem = null;
        // every test starts without an open update or a waiting schedule
        jdbc.update("update ops_job set state = 'SUCCEEDED', notified_at = now() where op_type like 'update.%' "
                + "and state in ('PENDING_APPROVAL', 'SUBMITTING', 'QUEUED', 'RUNNING')");
        jdbc.update("update ops_update_schedule set state = 'CANCELLED' where state = 'SCHEDULED'");
        jdbc.update("update ops_update_settings set auto_update = false, channel = 'stable', window_day = 7, "
                + "window_start = '03:00', window_minutes = 120, time_zone = 'Europe/Istanbul'");
    }

    int audits(String action) {
        Integer n = jdbc.queryForObject("select count(*) from audit_event where action = ?", Integer.class, action);
        return n == null ? 0 : n;
    }

    UUID userId(String email) {
        return jdbc.queryForObject("select id from user_account where lower(email) = lower(?) and deleted_at is null",
                UUID.class, email);
    }

    int notifications(UUID user, String type, String key) {
        Integer n = jdbc.queryForObject("select count(*) from notification where user_id = ? and type = ? and dedupe_key = ?",
                Integer.class, user, type, key);
        return n == null ? 0 : n;
    }

    void runScheduler() throws Exception {
        Object bean = ctx.getBean(Class.forName("net.rdlultra.ops.internal.UpdateScheduler"));
        Method m = bean.getClass().getMethod("run");
        m.setAccessible(true);
        m.invoke(bean);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> lastSubmission() {
        return Json.read(AGENT.calls("POST", "/v1/jobs").getLast().body(), Map.class);
    }

    String rollbackPhrase() {
        List<String> names = jdbc.queryForList("select short_name from institution_settings where short_name is not null", String.class);
        return names.isEmpty() || names.getFirst().isBlank() ? "GERİ AL" : "GERİ AL " + names.getFirst().strip();
    }

    synchronized TestClient secondAdmin(TestClient admin) throws Exception {
        if (secondAdmin != null) {
            return secondAdmin;
        }
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Bilgi İşlem " + n);
        String person = (String) Fixtures.person(admin, "Güncelleme", "Onaylayan" + n, unit, "core:professor", Map.of()).get("id");
        String email = "upd2." + n + "@example.edu";
        TestClient c = Fixtures.account(mvc, jdbc, admin, person, email);
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", userId(email).toString(), "roleCode", "SISTEM_YONETICISI",
                "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "second operator")).andExpect(status().isCreated());
        String token = (String) json(admin.post("/api/v1/admin/users/" + userId(email) + "/mfa-enrolment-token", Map.of())
                .andExpect(status().isOk())).get("token");
        c.enableMfaWithToken(token);
        secondAdmin = c;
        return c;
    }

    // ------------------------------------------------------------------ view, settings, check

    @Test
    @SuppressWarnings("unchecked")
    void overviewSettingsAndDailyCheck() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        Map<String, Object> v = json(admin.get(OPS + "/updates").andExpect(status().isOk()));
        assertThat(v).containsEntry("agentConfigured", true).containsEntry("agentError", null);
        assertThat((Map<String, Object>) ((Map<String, Object>) v.get("agent")).get("latest")).containsEntry("version", "0.2.1");
        Map<String, Object> st = (Map<String, Object>) v.get("settings");
        assertThat(st).containsEntry("channel", "stable").containsEntry("autoUpdate", false).containsEntry("windowDay", 7)
                .containsEntry("windowStart", "03:00").containsEntry("windowMinutes", 120)
                .containsEntry("timeZone", "Europe/Istanbul");
        Instant next = Instant.parse((String) ((Map<String, Object>) st.get("nextWindow")).get("start"));
        ZonedDateTime local = next.atZone(ZoneId.of("Europe/Istanbul"));
        assertThat(local.getDayOfWeek().getValue()).isEqualTo(7);
        assertThat(local.getHour()).isEqualTo(3);
        assertThat(AGENT.calls("GET", "/v1/updates").getLast().query()).isEqualTo("channel=stable");

        // settings: reason, typed values, audit; auto-update has its own audit action
        admin.put(OPS + "/updates/settings", Map.of("windowDay", 6)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.put(OPS + "/updates/settings", Map.of("timeZone", "+03:00", "reason", "saat dilimi"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid_time_zone"));
        admin.put(OPS + "/updates/settings", Map.of("windowMinutes", 10, "reason", "kısa pencere"))
                .andExpect(jsonPath("$.code").value("invalid_window"));
        admin.put(OPS + "/updates/settings", Map.of("channel", "beta", "reason", "kanal"))
                .andExpect(jsonPath("$.code").value("invalid_channel"));
        int before = audits("ops.update.settings");
        admin.put(OPS + "/updates/settings", Map.of("windowDay", 6, "windowStart", "23:30", "timeZone", "Asia/Baku",
                        "reason", "Cumartesi gecesi bakım"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.windowDay").value(6))
                .andExpect(jsonPath("$.windowStart").value("23:30")).andExpect(jsonPath("$.timeZone").value("Asia/Baku"));
        assertThat(audits("ops.update.settings")).isEqualTo(before + 1);
        int autoBefore = audits("ops.update.auto_enabled");
        admin.put(OPS + "/updates/settings", Map.of("autoUpdate", true, "reason", "Yama sürümleri otomatik"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.autoUpdate").value(true));
        assertThat(audits("ops.update.auto_enabled")).isEqualTo(autoBefore + 1);

        // check now: the agent fetches (refresh=1); an installable release is announced once per version
        jdbc.update("update ops_update_settings set notified_version = null");
        admin.post(OPS + "/updates/check", Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.latestVersion").value("0.2.1"))
                .andExpect(jsonPath("$.settings.latestEligible").value(true));
        assertThat(AGENT.calls("GET", "/v1/updates")).anySatisfy(c -> assertThat(c.query()).contains("refresh=1")
                .contains("channel=stable"));
        Fixtures.await("update available notification", () -> notifications(adminId, "OPS_UPDATE_AVAILABLE", "ops-update:0.2.1") == 1);
        admin.post(OPS + "/updates/check", Map.of()).andExpect(status().isOk());
        assertThat(audits("ops.update.check")).isGreaterThanOrEqualTo(2);
        assertThat(jdbc.queryForObject("select link from notification where user_id = ? and dedupe_key = ?", String.class,
                adminId, "ops-update:0.2.1")).isEqualTo("/panel/admin/system/updates");

        // overview card
        admin.get(OPS + "/status").andExpect(status().isOk()).andExpect(jsonPath("$.update.latestVersion").value("0.2.1"))
                .andExpect(jsonPath("$.update.scheduled").doesNotExist());

        // the scheduler's daily check: due when the last one is older than 24 h; agent problems are recorded
        jdbc.update("update ops_update_settings set auto_update = false, last_check_at = now() - interval '25 hours'");
        AGENT.updatesProblem = "unreachable";
        runScheduler();
        assertThat(jdbc.queryForObject("select last_check_error from ops_update_settings", String.class)).isEqualTo("unreachable");
        admin.get(OPS + "/updates").andExpect(status().isOk()).andExpect(jsonPath("$.agentError").value("unreachable"));
        AGENT.updatesProblem = null;
        jdbc.update("update ops_update_settings set last_check_at = now() - interval '2 hours'");
        int calls = AGENT.calls("GET", "/v1/updates").size();
        runScheduler(); // a failed check is retried after an hour
        assertThat(AGENT.calls("GET", "/v1/updates").size()).isGreaterThan(calls);
        assertThat(jdbc.queryForObject("select last_check_error from ops_update_settings", String.class)).isNull();
    }

    // ------------------------------------------------------------------ update now

    @Test
    @SuppressWarnings("unchecked")
    void updateNowChecksEligibilityAndNotifiesEveryOperator() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        UUID secondId = UUID.fromString((String) json(second.get("/api/v1/auth/me")).get("id"));

        admin.post(OPS + "/updates/run", Map.of("version", "0.2.1")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.post(OPS + "/updates/run", Map.of("version", "0.2", "reason", "güncelleme"))
                .andExpect(jsonPath("$.code").value("invalid_version"));
        admin.post(OPS + "/updates/run", Map.of("version", "0.3.0", "reason", "güncelleme"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("update_not_available"));
        AGENT.updates = FakeAgent.updatesView(List.of(FakeAgent.release("0.2.1", true, true), FakeAgent.release("0.4.0", false, false)),
                Map.of("available", false), true);
        admin.post(OPS + "/updates/run", Map.of("version", "0.4.0", "reason", "güncelleme"))
                .andExpect(jsonPath("$.code").value("update_not_eligible"));
        AGENT.updates = FakeAgent.updatesView(List.of(FakeAgent.release("0.2.1", true, true)), Map.of("available", false), false);
        admin.post(OPS + "/updates/run", Map.of("version", "0.2.1", "reason", "güncelleme"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("prechecks_failed"));
        AGENT.updates = FakeAgent.defaultUpdates();

        Map<String, Object> job = json(admin.post(OPS + "/updates/run", Map.of("version", "0.2.1", "reason", "Güvenlik yaması"))
                .andExpect(status().isAccepted()));
        assertThat(job).containsEntry("type", "update.run").containsEntry("state", "RUNNING");
        Map<String, Object> sent = lastSubmission();
        assertThat(sent).containsEntry("type", "update.run").containsEntry("params", Map.of("version", "0.2.1"))
                .containsEntry("requestedBy", "user:" + adminId).containsEntry("reason", "Güvenlik yaması");
        assertThat(audits("ops.update.run")).isGreaterThanOrEqualTo(1);
        admin.post(OPS + "/updates/run", Map.of("version", "0.2.1", "reason", "ikinci kez"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("update_in_progress"));

        // the health gate fails, the agent rolls back on its own: every operator is told, the diag bundle is on the job
        String id = (String) job.get("id");
        AGENT.jobs.get((String) job.get("agentJobId")).put("artifact", Map.of("name", "diag.zip", "size", 8, "sha256", "0".repeat(64)));
        AGENT.finish((String) job.get("agentJobId"), "ROLLED_BACK", "rolled_back");
        admin.get(OPS + "/jobs/" + id).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("ROLLED_BACK"));
        Fixtures.await("requester told", () -> notifications(adminId, "OPS_JOB_FAILED", "ops-job:" + id) == 1);
        Fixtures.await("other operator told", () -> notifications(secondId, "OPS_JOB_FAILED", "ops-job:" + id) == 1);

        Map<String, Object> v = json(admin.get(OPS + "/updates").andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) v.get("history")).anySatisfy(h -> assertThat(h).containsEntry("id", id)
                .containsEntry("state", "ROLLED_BACK").containsEntry("errorCode", "rolled_back").containsEntry("hasArtifact", true)
                .containsEntry("params", Map.of("version", "0.2.1")));

        // after an update job the overview card's "latest" follows the installed version (agent cache, no download)
        jdbc.update("update ops_update_settings set latest_version = '0.2.1', latest_eligible = true");
        AGENT.updates = FakeAgent.updatesView(List.of(), Map.of("available", false), true);
        Map<String, Object> next = json(admin.post(OPS + "/updates/run", Map.of("version", "0.2.1", "reason", "yeniden"))
                .andExpect(status().isUnprocessableContent()));
        assertThat(next).containsEntry("code", "update_not_available");
        AGENT.updates = FakeAgent.updatesView(List.of(FakeAgent.release("0.2.1", true, true)), Map.of("available", false), true);
        Map<String, Object> again = json(admin.post(OPS + "/updates/run", Map.of("version", "0.2.1", "reason", "yeniden"))
                .andExpect(status().isAccepted()));
        AGENT.updates = FakeAgent.updatesView(List.of(), Map.of("available", false), true);
        AGENT.finish((String) again.get("agentJobId"), "SUCCEEDED", null);
        admin.get(OPS + "/jobs/" + again.get("id")).andExpect(jsonPath("$.state").value("SUCCEEDED"));
        Fixtures.await("latest re-evaluated", () -> jdbc.queryForObject(
                "select latest_version is null from ops_update_settings where id = 1", Boolean.class));
    }

    // ------------------------------------------------------------------ maintenance window

    @Test
    @SuppressWarnings("unchecked")
    void scheduleInWindowCancelStartAndMiss() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        admin.post(OPS + "/updates/schedule", Map.of("version", "0.2.1")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason_required"));
        Map<String, Object> s = json(admin.post(OPS + "/updates/schedule", Map.of("version", "0.2.1", "reason", "Pazar bakımında"))
                .andExpect(status().isCreated()));
        assertThat(s).containsEntry("state", "SCHEDULED").containsEntry("version", "0.2.1");
        ZonedDateTime start = Instant.parse((String) s.get("windowStart")).atZone(ZoneId.of("Europe/Istanbul"));
        assertThat(start.getDayOfWeek().getValue()).isEqualTo(7);
        assertThat(start.getHour()).isEqualTo(3);
        assertThat(audits("ops.update.scheduled")).isGreaterThanOrEqualTo(1);
        admin.post(OPS + "/updates/schedule", Map.of("version", "0.2.1", "reason", "ikinci"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("update_scheduled"));
        admin.post(OPS + "/updates/run", Map.of("version", "0.2.1", "reason", "hemen"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("update_scheduled"));
        admin.get(OPS + "/status").andExpect(jsonPath("$.update.scheduled.version").value("0.2.1"));

        // cancellable until it starts
        String id = (String) s.get("id");
        admin.post(OPS + "/updates/schedule/" + id + "/cancel", Map.of()).andExpect(status().isUnprocessableContent());
        admin.post(OPS + "/updates/schedule/" + id + "/cancel", Map.of("reason", "Sınav haftası"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("Sınav haftası"));
        admin.post(OPS + "/updates/schedule/" + id + "/cancel", Map.of("reason", "tekrar"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("schedule_not_pending"));

        // the window opens: the scheduler starts it as a system job on behalf of the administrator who scheduled it
        String id2 = (String) json(admin.post(OPS + "/updates/schedule", Map.of("version", "0.2.1", "reason", "Pencerede kur"))
                .andExpect(status().isCreated())).get("id");
        jdbc.update("update ops_update_schedule set window_start = now() + interval '1 day', window_end = now() + interval '26 hours' "
                + "where id = ?", UUID.fromString(id2));
        int before = AGENT.calls("POST", "/v1/jobs").size();
        runScheduler(); // window not open yet
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before);
        Instant ws = Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
        Instant we = ws.plus(2, ChronoUnit.HOURS);
        jdbc.update("update ops_update_schedule set window_start = ?, window_end = ? where id = ?", Timestamp.from(ws),
                Timestamp.from(we), UUID.fromString(id2));
        runScheduler();
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        Map<String, Object> sent = lastSubmission();
        assertThat(sent).containsEntry("type", "update.run").containsEntry("requestedBy", "user:" + adminId)
                .containsEntry("params", Map.of("version", "0.2.1", "window", Map.of("start", ws.toString(), "end", we.toString())));
        String jobId = AGENT.calls("POST", "/v1/jobs").getLast().headers().get("Idempotency-Key");
        assertThat(jdbc.queryForMap("select state, job_id from ops_update_schedule where id = ?", UUID.fromString(id2)))
                .containsEntry("state", "STARTED").containsEntry("job_id", UUID.fromString(jobId));
        assertThat(jdbc.queryForMap("select origin, requested_by from ops_job where id = ?", UUID.fromString(jobId)))
                .containsEntry("origin", "schedule").containsEntry("requested_by", adminId);
        admin.post(OPS + "/updates/schedule/" + id2 + "/cancel", Map.of("reason", "geç kaldım"))
                .andExpect(status().isConflict());
        runScheduler(); // started once only
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        AGENT.finish(jdbc.queryForObject("select agent_job_id from ops_job where id = ?", String.class, UUID.fromString(jobId)),
                "SUCCEEDED", null);
        admin.get(OPS + "/jobs/" + jobId).andExpect(jsonPath("$.state").value("SUCCEEDED"));

        // a window that passed without a start is MISSED (nothing is run outside the window)
        String id3 = (String) json(admin.post(OPS + "/updates/schedule", Map.of("version", "0.2.1", "reason", "kaçacak pencere"))
                .andExpect(status().isCreated())).get("id");
        jdbc.update("update ops_update_schedule set window_start = now() - interval '3 hours', window_end = now() - interval '1 hour' "
                + "where id = ?", UUID.fromString(id3));
        runScheduler();
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        assertThat(jdbc.queryForObject("select state from ops_update_schedule where id = ?", String.class, UUID.fromString(id3)))
                .isEqualTo("MISSED");
        assertThat(audits("ops.update.schedule_missed")).isGreaterThanOrEqualTo(1);
        Map<String, Object> v = json(admin.get(OPS + "/updates"));
        assertThat((List<Map<String, Object>>) v.get("schedules")).extracting(x -> x.get("state"))
                .contains("MISSED", "STARTED", "CANCELLED");
    }

    @Test
    void automaticPatchUpdateRunsOnlyInsideTheWindowOncePerVersion() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        jdbc.update("update ops_update_settings set last_check_at = now()");
        admin.put(OPS + "/updates/settings", Map.of("autoUpdate", true, "reason", "Yama sürümleri otomatik")).andExpect(status().isOk());
        int before = AGENT.calls("POST", "/v1/jobs").size();
        // the default window (Sunday 03:00 Istanbul) is not open now unless it happens to be; move it around "now"
        ZonedDateTime from = ZonedDateTime.now(ZoneId.of("Europe/Istanbul")).minusMinutes(30).truncatedTo(ChronoUnit.MINUTES);
        admin.put(OPS + "/updates/settings", Map.of("windowDay", from.getDayOfWeek().getValue(),
                "windowStart", from.toLocalTime().toString(), "windowMinutes", 120, "reason", "Pencere şimdi")).andExpect(status().isOk());
        // a minor release is never installed automatically
        AGENT.updates = FakeAgent.updatesView(List.of(FakeAgent.release("0.3.0", true, false)), Map.of("available", false), true);
        runScheduler();
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before);
        // the newest eligible patch release is
        AGENT.updates = FakeAgent.updatesView(List.of(FakeAgent.release("0.2.1", true, true), FakeAgent.release("0.2.3", true, true),
                FakeAgent.release("0.3.0", true, false)), Map.of("available", false), true);
        runScheduler();
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        Map<String, Object> sent = lastSubmission();
        assertThat(sent).containsEntry("type", "update.run").containsEntry("requestedBy", "system:schedule");
        @SuppressWarnings("unchecked") Map<String, Object> params = (Map<String, Object>) sent.get("params");
        assertThat(params).containsEntry("version", "0.2.3").containsEntry("patchOnly", true).containsKey("window");
        runScheduler(); // one at a time
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        String jobId = AGENT.calls("POST", "/v1/jobs").getLast().headers().get("Idempotency-Key");
        AGENT.finish(jdbc.queryForObject("select agent_job_id from ops_job where id = ?", String.class, UUID.fromString(jobId)),
                "ROLLED_BACK", "rolled_back");
        admin.get(OPS + "/jobs/" + jobId).andExpect(jsonPath("$.state").value("ROLLED_BACK"));
        runScheduler(); // a failed automatic attempt is not retried automatically
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
        // outside the window nothing runs
        admin.put(OPS + "/updates/settings", Map.of("windowDay", from.plusDays(3).getDayOfWeek().getValue(), "reason", "Pencere başka gün"))
                .andExpect(status().isOk());
        AGENT.updates = FakeAgent.updatesView(List.of(FakeAgent.release("0.2.4", true, true)), Map.of("available", false), true);
        runScheduler();
        assertThat(AGENT.calls("POST", "/v1/jobs")).hasSize(before + 1);
    }

    // ------------------------------------------------------------------ manual rollback (K30)

    @Test
    @SuppressWarnings("unchecked")
    void manualRollbackNeedsConfirmationOfferAndSecondAdministrator() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        TestClient second = secondAdmin(admin);
        UUID adminId = userId(TestClient.ADMIN_EMAIL);
        UUID secondId = UUID.fromString((String) json(second.get("/api/v1/auth/me")).get("id"));
        String phrase = rollbackPhrase();

        admin.post(OPS + "/approvals", Map.of("type", "update.rollback", "reason", "0.2.1 hatalı", "confirmation", phrase))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("rollback_not_available"));
        AGENT.updates = FakeAgent.updatesView(List.of(), Map.of("available", true, "toVersion", "0.2.0", "fromJob",
                "j-20261204T120000Z-00000001", "until", "2026-12-11T12:00:00Z", "mode", "images"), true);
        admin.post(OPS + "/approvals", Map.of("type", "update.rollback", "reason", "0.2.1 hatalı", "confirmation", "GERİ YÜKLE"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("confirmation_mismatch"));
        admin.post(OPS + "/approvals", Map.of("type", "update.rollback", "confirmation", phrase))
                .andExpect(jsonPath("$.code").value("reason_required"));
        admin.post(OPS + "/approvals", Map.of("type", "update.rollback", "params", Map.of("toVersion", "0.1.0"),
                "reason", "0.2.1 hatalı", "confirmation", phrase)).andExpect(jsonPath("$.code").value("rollback_not_available"));

        Map<String, Object> req = json(admin.post(OPS + "/approvals", Map.of("type", "update.rollback",
                "reason", "0.2.1 sonrası giriş sorunları", "confirmation", phrase)).andExpect(status().isCreated()));
        String id = (String) req.get("id");
        assertThat(req).containsEntry("state", "PENDING_APPROVAL").containsEntry("fourEyes", true)
                .containsEntry("params", Map.of("toVersion", "0.2.0"));
        Fixtures.await("approval request", () -> notifications(secondId, "OPS_APPROVAL_REQUESTED", "ops-approval:" + id) == 1);
        // a second request while one waits is refused
        admin.post(OPS + "/approvals", Map.of("type", "update.rollback", "reason", "tekrar", "confirmation", phrase))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("update_in_progress"));
        admin.post(OPS + "/approvals/" + id + "/decision", Map.of("decision", "APPROVE")).andExpect(status().isForbidden());
        Map<String, Object> decided = json(second.post(OPS + "/approvals/" + id + "/decision",
                Map.of("decision", "APPROVE", "note", "Giriş hatası doğrulandı")).andExpect(status().isOk()));
        assertThat(decided).containsEntry("state", "RUNNING").containsEntry("approvalMode", "four-eyes");
        Map<String, Object> sent = lastSubmission();
        assertThat(sent).containsEntry("type", "update.rollback").containsEntry("approvalMode", "four-eyes")
                .containsEntry("approvedBy", "user:" + secondId).containsEntry("params", Map.of("toVersion", "0.2.0"));
        AGENT.finish((String) decided.get("agentJobId"), "SUCCEEDED", null);
        admin.get(OPS + "/jobs/" + id).andExpect(jsonPath("$.state").value("SUCCEEDED"));
        Fixtures.await("requester told", () -> notifications(adminId, "OPS_JOB_DONE", "ops-job:" + id) == 1);
        Fixtures.await("approver told", () -> notifications(secondId, "OPS_JOB_DONE", "ops-job:" + id) == 1);

        // a data rollback puts the pre-update database back, which never recorded this request: the job is adopted
        // from the agent so that its outcome and four-eyes trail stay visible
        jdbc.update("delete from ops_job where id = ?", UUID.fromString(id));
        Object mirror = ctx.getBean(Class.forName("net.rdlultra.ops.internal.OpsMirror"));
        mirror.getClass().getMethod("sync").invoke(mirror);
        admin.get(OPS + "/jobs/" + id).andExpect(status().isOk()).andExpect(jsonPath("$.origin").value("adopted"))
                .andExpect(jsonPath("$.type").value("update.rollback")).andExpect(jsonPath("$.state").value("SUCCEEDED"));
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'ops.update.rollback.adopted' and entity_id = ?",
                Integer.class, id)).isEqualTo(1);
    }
}
