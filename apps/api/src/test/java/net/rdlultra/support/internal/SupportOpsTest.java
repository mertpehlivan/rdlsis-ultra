package net.rdlultra.support.internal;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Support operations: new tickets notify the support staff (support.manage) through their notification
 * preferences, KVKK erasure scrubs the person's tickets, messages and notifications, and the hourly
 * housekeeping job deletes unverified submissions after 48 h and closes resolved tickets after 14 days.
 */
@IntegrationTest
class SupportOpsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    SupportService support;

    @Test
    void newTicketsNotifySupportStaffAndErasureScrubsTheRequester() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Destek Fakültesi " + n);
        String personId = (String) Fixtures.person(admin, "Kevser", "Silinecek" + n, unit, "core:professor", Map.of()).get("id");
        String email = "kevser." + n + "@example.edu";
        TestClient user = Fixtures.account(mvc, jdbc, admin, personId, email);
        Map<String, Object> t = json(user.post("/api/v1/support/tickets", Map.of("categoryCode", "core:privacy",
                "subject", "Kişisel verilerim " + n, "body", "Lütfen verilerimi silin, TC 12345678901.")).andExpect(status().isCreated()));
        String id = (String) t.get("id");
        String adminId = jdbc.queryForObject("select id::text from user_account where email = ?", String.class, TestClient.ADMIN_EMAIL);

        // colleague directory for assignment (support.manage only) and the assignee name on ticket views
        String staff = admin.get("/api/v1/admin/support/staff").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(staff).contains(adminId).contains("displayName");
        user.get("/api/v1/admin/support/staff").andExpect(status().isForbidden());
        Map<String, Object> assigned = json(admin.post("/api/v1/admin/support/tickets/" + id + "/assign", Map.of("assigneeUserId", adminId)));
        assertThat(assigned.get("assigneeName")).isNotNull();
        assertThat(admin.get("/api/v1/admin/support/tickets?q=" + t.get("reference")).andReturn().getResponse().getContentAsString())
                .contains("assigneeName");
        // staff-only notification types are not offered to other users
        assertThat(user.get("/api/v1/me/notification-preferences").andReturn().getResponse().getContentAsString())
                .doesNotContain("SUPPORT_ASSIGNED").doesNotContain("SUPPORT_NEW_TICKET").contains("SUPPORT_REPLY");
        assertThat(admin.get("/api/v1/me/notification-preferences").andReturn().getResponse().getContentAsString())
                .contains("SUPPORT_NEW_TICKET");
        user.put("/api/v1/me/notification-preferences", Map.of("types", Map.of("SUPPORT_ASSIGNED", Map.of("inApp", false, "email", false))))
                .andExpect(status().is4xxClientError());

        // the installation admin holds support.manage → in-app notification (and e-mail by default for this type)
        Fixtures.await("support staff notified of the new ticket", () -> jdbc.queryForObject(
                "select count(*) from notification where user_id = ?::uuid and type = 'SUPPORT_NEW_TICKET' and payload->>'ticketId' = ?",
                Integer.class, adminId, id) == 1);
        // links point at the web routes (locale prefix added for e-mails)
        assertThat(jdbc.queryForObject("select link from notification where user_id = ?::uuid and type = 'SUPPORT_NEW_TICKET' "
                + "and payload->>'ticketId' = ?", String.class, adminId, id)).isEqualTo("/panel/admin/support/" + id);
        user.post("/api/v1/support/tickets/" + id + "/messages", Map.of("body", "Ek bilgi: e-postam " + email)).andExpect(status().isOk());
        admin.post("/api/v1/admin/support/tickets/" + id + "/messages", Map.of("body", "Talebiniz alındı.")).andExpect(status().isOk());
        Fixtures.await("requester notified of the reply", () -> jdbc.queryForObject(
                "select count(*) from notification n join user_account u on u.id = n.user_id where u.email = ?", Integer.class, email) > 0);

        admin.post("/api/v1/admin/people/" + personId + "/erase", Map.of("reason", "KVKK başvurusu")).andExpect(status().isOk());
        Fixtures.await("ticket scrubbed", () -> SupportErasure.REDACTED_EMAIL.equals(jdbc.queryForObject(
                "select requester_email from support_ticket where id = ?::uuid", String.class, id)));
        Map<String, Object> row = jdbc.queryForMap("select * from support_ticket where id = ?::uuid", id);
        assertThat(row.get("requester_name")).isNull();
        assertThat(row.get("subject")).isEqualTo(SupportErasure.REDACTED);
        assertThat(row.get("body")).isEqualTo(SupportErasure.REDACTED);
        assertThat(row.get("requester_person_id")).isNull();
        assertThat(row.get("reference")).isEqualTo(t.get("reference"));
        assertThat(jdbc.queryForList("select body from support_message where ticket_id = ?::uuid and author_kind = 'REQUESTER'",
                String.class, id)).containsOnly(SupportErasure.REDACTED);
        assertThat(jdbc.queryForList("select body from support_message where ticket_id = ?::uuid and author_kind = 'STAFF'",
                String.class, id)).containsOnly("Talebiniz alındı.");
        Fixtures.await("notifications of the erased person removed", () -> jdbc.queryForObject(
                "select count(*) from notification n join user_account u on u.id = n.user_id where u.email = ?", Integer.class, email) == 0);
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'support.erase' and entity_id = ?",
                Integer.class, personId)).isEqualTo(1);
    }

    @Test
    void publicContactCategoriesAreActiveAndLocalised() throws Exception {
        String az = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/v1/public/contact/categories?locale=az")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(az).contains("core:privacy").contains("Texniki problem");
        assertThat(az).doesNotContain("\"active\"");
    }

    @Test
    void hourlyHousekeepingDeletesUnverifiedAndClosesStaleResolvedTickets() {
        Instant now = Instant.now();
        UUID unverified = ticket("unverified", null, "OPEN", now.minus(Duration.ofHours(49)), null);
        UUID fresh = ticket("fresh", null, "OPEN", now.minus(Duration.ofHours(2)), null);
        UUID resolvedOld = ticket("resolved-old", now.minus(Duration.ofDays(20)), "RESOLVED", now.minus(Duration.ofDays(20)),
                now.minus(Duration.ofDays(15)));
        UUID resolvedNew = ticket("resolved-new", now.minus(Duration.ofDays(5)), "RESOLVED", now.minus(Duration.ofDays(5)),
                now.minus(Duration.ofDays(2)));
        jdbc.update("insert into support_message (id, ticket_id, created_at, author_kind, body) values (?, ?, now(), 'REQUESTER', 'x')",
                UUID.randomUUID(), unverified);

        support.housekeeping();

        assertThat(jdbc.queryForObject("select count(*) from support_ticket where id = ?", Integer.class, unverified)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from support_message where ticket_id = ?", Integer.class, unverified)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from support_ticket where id = ?", Integer.class, fresh)).isOne();
        assertThat(jdbc.queryForObject("select status from support_ticket where id = ?", String.class, resolvedOld)).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("select status from support_ticket where id = ?", String.class, resolvedNew)).isEqualTo("RESOLVED");
    }

    private UUID ticket(String ref, Instant verified, String status, Instant created, Instant resolved) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into support_ticket (id, created_at, updated_at, reference, channel, requester_email, locale, category_code, subject, body,
                  status, priority, sla_due_at, verified_at, resolved_at)
                values (?, ?, ?, ?, 'CONTACT_FORM', 'someone@example.org', 'tr', 'core:other', 's', 'b', ?, 'NORMAL', ?, ?, ?)""",
                id, Timestamp.from(created), Timestamp.from(created), (ref + UUID.randomUUID()).substring(0, 16).toUpperCase(), status,
                Timestamp.from(created.plus(Duration.ofDays(3))), verified == null ? null : Timestamp.from(verified),
                resolved == null ? null : Timestamp.from(resolved));
        return id;
    }
}
