package net.rdlultra.notification.internal;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.ingestion.IngestionEvents;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F8 notification centre: producers from domain events, preferences, read state, digests. */
@IntegrationTest
class NotificationFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ApplicationEventPublisher events;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    NotificationService notifications;
    @Autowired
    DigestJobs digests;

    @Test
    @SuppressWarnings("unchecked")
    void eventsPreferencesAndDigests() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Mimarlık Fakültesi " + n);
        String p = (String) Fixtures.person(admin, "Pınar", "Bildirim" + n, unit, "core:professor", Map.of()).get("id");
        String q = (String) Fixtures.person(admin, "Kaan", "Yazar" + n, unit, "core:professor", Map.of()).get("id");
        String email = "pinar." + n + "@example.edu";
        TestClient user = Fixtures.account(mvc, jdbc, admin, p, email);
        UUID userId = jdbc.queryForObject("select id from user_account where email = ?", UUID.class, email);
        UUID person = UUID.fromString(p);

        // harvest finished (event from ingestion) → in-app notification, once per request
        UUID request = UUID.randomUUID();
        publish(new IngestionEvents.HarvestCompleted(person, request, true, 2, 1));
        publish(new IngestionEvents.HarvestCompleted(person, request, true, 2, 1));
        Fixtures.await("harvest notification", () -> count(userId, "HARVEST_FINISHED") == 1);
        publish(new IngestionEvents.HarvestCompleted(person, UUID.randomUUID(), false, 0, 0));
        Fixtures.await("harvest failure notification", () -> count(userId, "HARVEST_FAILED") == 1);

        // inbox: one live notification carrying the current count; resolved when the inbox empties
        UUID cand = UUID.randomUUID();
        jdbc.update("""
                insert into ingestion_candidate (id, person_id, maw_publication_id, status, payload, created_at)
                values (?, ?, ?, 'PENDING', '{}'::jsonb, ?)""", cand, person, Math.abs(n.hashCode()), Timestamp.from(Instant.now()));
        publish(new IngestionEvents.InboxChanged(person));
        Fixtures.await("inbox notification", () -> jdbc.queryForObject("""
                select count(*) from notification where user_id = ? and type = 'INBOX_PENDING' and read_at is null
                and payload ->> 'count' = '1'""", Integer.class, userId) == 1);
        jdbc.update("update ingestion_candidate set status = 'REJECTED' where id = ?", cand);
        publish(new IngestionEvents.InboxChanged(person));
        Fixtures.await("inbox notification resolved", () -> jdbc.queryForObject(
                "select count(*) from notification where user_id = ? and type = 'INBOX_PENDING' and read_at is null",
                Integer.class, userId) == 0);

        // co-author confirmation requested: Q adds P as an (unconfirmed) co-author
        String type = "inst:notifarticle_" + n;
        admin.post("/api/v1/admin/forms/types", Map.of("code", type, "coreKind", "PUBLICATION",
                "type", Map.of("groupCode", "test", "sortOrder", 1, "name", Map.of("tr", "Makale", "en", "Article", "az", "Məqalə"))))
                .andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/" + type + "/publish", Map.of()).andExpect(status().isOk());
        Map<String, Object> work = json(admin.post("/api/v1/people/" + q + "/publications", Map.of("recordTypeCode", type,
                "data", Map.of("title", Map.of("lang", "tr", "tr", "Ortak çalışma " + n), "publication_type", "core:article",
                        "year", 2025, "contributors", List.of(Map.of("name", "Yazar, Kaan", "personId", q),
                                Map.of("name", "Bildirim, Pınar", "personId", p))))).andExpect(status().isCreated()));
        Fixtures.await("co-author confirmation", () -> count(userId, "COAUTHOR_CONFIRMATION") == 1);

        // API: list with texts, unread count, mark read, read all
        Map<String, Object> list = json(user.get("/api/v1/me/notifications?locale=tr").andExpect(status().isOk()));
        List<Map<String, Object>> items = (List<Map<String, Object>>) list.get("items");
        assertThat(items).extracting(i -> i.get("type")).contains("HARVEST_FINISHED", "HARVEST_FAILED", "COAUTHOR_CONFIRMATION");
        assertThat(items).filteredOn(i -> "COAUTHOR_CONFIRMATION".equals(i.get("type"))).singleElement()
                .satisfies(i -> assertThat(i.get("text")).asString().contains("Ortak çalışma " + n))
                .satisfies(i -> assertThat((Map<String, Object>) i.get("payload")).containsEntry("publicId", work.get("publicId")));
        long unread = ((Number) json(user.get("/api/v1/me/notifications/unread-count")).get("unread")).longValue();
        assertThat(unread).isEqualTo(3);
        Object failedId = items.stream().filter(i -> "HARVEST_FAILED".equals(i.get("type"))).findFirst().orElseThrow().get("id");
        user.post("/api/v1/me/notifications/" + failedId + "/read", Map.of()).andExpect(status().isNoContent());
        assertThat(((Number) json(user.get("/api/v1/me/notifications/unread-count")).get("unread")).longValue()).isEqualTo(2);
        TestClient stranger = new TestClient(mvc);
        stranger.get("/api/v1/me/notifications").andExpect(status().isUnauthorized());
        admin.post("/api/v1/me/notifications/" + failedId + "/read", Map.of()).andExpect(status().isNotFound());

        // preferences: in-app off → nothing stored; e-mail on → immediate (non-essential) mail
        Map<String, Object> types = new HashMap<>();
        types.put("HARVEST_FINISHED", Map.of("inApp", false, "email", false));
        types.put("HARVEST_FAILED", Map.of("inApp", true, "email", true));
        Map<String, Object> prefs = json(user.put("/api/v1/me/notification-preferences", Map.of("types", types, "digest", "DAILY"))
                .andExpect(status().isOk()));
        assertThat(prefs).containsEntry("digest", "DAILY").containsEntry("statsDigest", "MONTHLY");
        user.put("/api/v1/me/notification-preferences", Map.of("digest", "HOURLY")).andExpect(status().isUnprocessableContent());
        notifications.notifyUser(userId, NotificationType.HARVEST_FINISHED, Map.of("count", 1, "pending", 0), "/me/publications",
                "harvest:" + UUID.randomUUID(), NotificationService.Mode.ONCE);
        assertThat(count(userId, "HARVEST_FINISHED")).isEqualTo(1);
        notifications.notifyUser(userId, NotificationType.HARVEST_FAILED, Map.of(), "/me/publications",
                "harvest:" + UUID.randomUUID(), NotificationService.Mode.ONCE);
        assertThat(count(userId, "HARVEST_FAILED")).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from email_message where to_address = ? and template_code = 'notification.event'",
                Integer.class, email)).isEqualTo(1);

        // daily digest: unread, not yet e-mailed items; then nothing left to send
        LocalDate tuesday = LocalDate.of(2026, 11, 3);
        assertThat(digests.runDigests(tuesday)).isGreaterThanOrEqualTo(1);
        String digest = jdbc.queryForObject("""
                select body_text from email_message where to_address = ? and template_code = 'notification.digest'
                order by created_at desc limit 1""", String.class, email);
        assertThat(digest).contains("Ortak çalışma " + n).contains("/email/unsubscribe/");
        int before = digestMails(email);
        digests.runDigests(tuesday);
        assertThat(digestMails(email)).isEqualTo(before);

        // read all
        user.post("/api/v1/me/notifications/read-all", Map.of()).andExpect(status().isOk());
        assertThat(((Number) json(user.get("/api/v1/me/notifications/unread-count")).get("unread")).longValue()).isZero();

        // monthly statistics bulletin: computed with the recipient's own grants; once per month
        digests.runStatsDigests(LocalDate.now(java.time.ZoneOffset.UTC));
        String bulletin = jdbc.queryForObject("""
                select body_text from email_message where to_address = ? and template_code = 'notification.stats_digest'
                order by created_at desc limit 1""", String.class, TestClient.ADMIN_EMAIL);
        assertThat(bulletin).contains("• ").contains(String.valueOf(LocalDate.now(java.time.ZoneOffset.UTC).getYear() - 1));
        int bulletins = jdbc.queryForObject("select count(*) from email_message where template_code = 'notification.stats_digest' "
                + "and to_address = ?", Integer.class, TestClient.ADMIN_EMAIL);
        digests.runStatsDigests(LocalDate.now(java.time.ZoneOffset.UTC));
        assertThat(jdbc.queryForObject("select count(*) from email_message where template_code = 'notification.stats_digest' "
                + "and to_address = ?", Integer.class, TestClient.ADMIN_EMAIL)).isEqualTo(bulletins);
        assertThat(jdbc.queryForObject("select count(*) from email_message where template_code = 'notification.stats_digest' "
                + "and to_address = ?", Integer.class, email)).as("a researcher without stats.view gets no bulletin").isZero();
    }

    private void publish(Object event) {
        tx.executeWithoutResult(s -> events.publishEvent(event));
    }

    private int count(UUID userId, String type) {
        Integer c = jdbc.queryForObject("select count(*) from notification where user_id = ? and type = ? and in_app",
                Integer.class, userId, type);
        return c == null ? 0 : c;
    }

    private int digestMails(String email) {
        Integer c = jdbc.queryForObject("select count(*) from email_message where to_address = ? and template_code = 'notification.digest'",
                Integer.class, email);
        return c == null ? 0 : c;
    }
}
