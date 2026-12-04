package net.rdlultra.communication.internal;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F8 bulk e-mail: audience counts, test-to-self, throttled hand-off to the outbox, unsubscribe vs service mail. */
@IntegrationTest
class BulkEmailFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    CampaignService campaigns;
    @Autowired
    EmailPreferences preferences;

    @Test
    @SuppressWarnings("unchecked")
    void audienceThrottlingAndUnsubscribe() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String root = Fixtures.rootUnit(admin);
        String faculty = Fixtures.unit(admin, "core:faculty", root, "İletişim Fakültesi " + n);
        String dept = Fixtures.unit(admin, "core:department", faculty, "Gazetecilik " + n);
        String elsewhere = Fixtures.unit(admin, "core:faculty", root, "Tıp Fakültesi " + n);
        String a = person(admin, "Ali", "Aksoy", dept, "core:professor", n);
        String b = person(admin, "Banu", "Bulut", dept, "tr:specialist", n);
        String c = person(admin, "Cem", "Ceylan", faculty, "core:professor", n);
        String d = person(admin, "Derya", "Demir", dept, "core:lecturer", n);
        person(admin, "Emre", "Ersoy", elsewhere, "core:professor", n);
        admin.post("/api/v1/admin/people/" + c + "/status", Map.of("status", "LEFT", "reason", "emekli")).andExpect(status().isOk());
        admin.post("/api/v1/admin/people/" + a + "/identifiers", Map.of("scheme", "orcid", "value", orcid(n)))
                .andExpect(status().isOk());

        // audience preview: subtree, position, status, ORCID, account
        assertThat(count(admin, audience(faculty, null, null, null, null))).isEqualTo(3);
        assertThat(count(admin, audience(faculty, List.of("tr:specialist"), null, null, null))).isEqualTo(1);
        assertThat(count(admin, audience(faculty, null, List.of("ACTIVE", "LEFT"), null, null))).isEqualTo(4);
        assertThat(count(admin, audience(faculty, null, null, true, null))).isEqualTo(1);
        assertThat(count(admin, audience(faculty, null, null, null, false))).isEqualTo(3);
        Map<String, Object> preview = json(admin.post("/api/v1/admin/communication/audiences/preview",
                audience(faculty, null, null, null, null)));
        assertThat((List<Map<String, Object>>) preview.get("sample")).extracting(m -> m.get("email"))
                .contains(mail("aksoy", n), mail("bulut", n), mail("demir", n));
        assertThat(count(admin, Map.of("unitIds", List.of(elsewhere), "academicTitles", List.of("core:professor")))).isZero();

        // campaign: 4 recipients (incl. LEFT), 2 per minute
        Map<String, Object> campaign = json(admin.post("/api/v1/admin/communication/campaigns", Map.of(
                "name", "Bahar duyurusu " + n,
                "subject", Map.of("tr", "Duyuru: {{institution}}", "en", "Announcement"),
                "bodyText", Map.of("tr", "Sayın {{name}},\n\nYeni dönem başlıyor.", "en", "Dear {{name}},\n\nA new term begins."),
                "audience", audience(faculty, null, List.of("ACTIVE", "LEFT"), null, null),
                "ratePerMinute", 2)).andExpect(status().isCreated()));
        String id = (String) campaign.get("id");
        assertThat(campaign).containsEntry("status", "DRAFT").containsEntry("effectiveRatePerMinute", 2);
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'campaign.create' and entity_id = ? "
                + "and changes::text like ?", Integer.class, id, "%" + faculty + "%")).as("audit holds the audience").isEqualTo(1);

        admin.post("/api/v1/admin/communication/campaigns/" + id + "/test", Map.of()).andExpect(status().isAccepted());
        assertThat(jdbc.queryForObject("select subject from email_message where to_address = ? and template_code = 'campaign.test' "
                + "order by created_at desc limit 1", String.class, TestClient.ADMIN_EMAIL)).startsWith("[TEST]");

        // Bulut unsubscribes from announcements via the signed link (no login)
        String token = preferences.token(mail("bulut", n), "announcements");
        new TestClient(mvc).post("/api/v1/public/email/unsubscribe", Map.of("token", token.substring(0, token.length() - 2) + "xx"))
                .andExpect(jsonPath("$.code").value("invalid_unsubscribe_token"));
        assertThat(json(new TestClient(mvc).get("/api/v1/public/email/unsubscribe/" + token)).get("email")).isEqualTo("b***@example.edu");
        new TestClient(mvc).post("/api/v1/public/email/unsubscribe", Map.of("token", token)).andExpect(status().isNoContent());

        admin.post("/api/v1/admin/communication/campaigns/" + id + "/schedule", Map.of()).andExpect(status().isOk());
        UUID cid = UUID.fromString(id);
        campaigns.dispatchTick(); // start: snapshot 4 recipients; Aksoy queued, Bulut skipped (order by family name)
        Map<String, Object> m1 = metrics(admin, id);
        assertThat(m1).containsEntry("total", 4).containsEntry("skipped", 1).containsEntry("pending", 2);
        assertThat(handedOver(m1)).isEqualTo(1);
        campaigns.dispatchTick(); // one slot left in this minute: Ceylan
        campaigns.dispatchTick(); // rate exhausted: nothing
        Map<String, Object> m = metrics(admin, id);
        assertThat(m).containsEntry("pending", 1);
        assertThat(handedOver(m)).isEqualTo(2);
        assertThat(json(admin.get("/api/v1/admin/communication/campaigns/" + id)).get("status")).isEqualTo("SENDING");
        assertThat(jdbc.queryForList("select to_address from email_message where campaign_id = ? order by to_address", String.class, cid))
                .containsExactly(mail("aksoy", n), mail("ceylan", n));
        String body = jdbc.queryForObject("select body_text from email_message where campaign_id = ? and to_address = ?",
                String.class, cid, mail("aksoy", n));
        assertThat(body).contains("Sayın Ali Aksoy").contains("/email/unsubscribe/");
        assertThat(jdbc.queryForObject("select list_unsubscribe from email_message where campaign_id = ? limit 1", String.class, cid))
                .startsWith("<http");

        // a minute later the last recipient goes out and the campaign completes
        jdbc.update("update email_campaign_recipient set queued_at = ? where campaign_id = ? and queued_at is not null",
                Timestamp.from(Instant.now().minusSeconds(120)), cid);
        campaigns.dispatchTick();
        Map<String, Object> done = metrics(admin, id);
        // the campaign list carries the delivery counts too
        Map<String, Object> listed = ((List<Map<String, Object>>) json(admin.get("/api/v1/admin/communication/campaigns?size=100"))
                .get("items")).stream().filter(x -> id.equals(x.get("id"))).findFirst().orElseThrow();
        assertThat((Map<String, Object>) listed.get("metrics")).containsKeys("sent", "failed", "queued", "total");
        assertThat(done).containsEntry("pending", 0);
        assertThat(handedOver(done)).isEqualTo(3);
        assertThat(json(admin.get("/api/v1/admin/communication/campaigns/" + id)).get("status")).isEqualTo("SENT");
        admin.put("/api/v1/admin/communication/campaigns/" + id, Map.of("version", 99, "campaign", Map.of("name", "x",
                "subject", Map.of("tr", "x"), "bodyText", Map.of("tr", "x"), "audience", Map.of()))).andExpect(status().isConflict());

        // service mail is never blocked by the unsubscribe
        admin.post("/api/v1/admin/people/" + b + "/invite", Map.of("email", mail("bulut", n))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from email_message where to_address = ? and template_code = 'identity.invitation'",
                Integer.class, mail("bulut", n))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from email_message where to_address = ? and campaign_id is not null",
                Integer.class, mail("bulut", n))).isZero();

        // own preferences; communication.manage is not for researchers
        TestClient researcher = Fixtures.account(mvc, jdbc, admin, d, mail("demir", n));
        Map<String, Object> prefs = json(researcher.get("/api/v1/me/email-preferences"));
        assertThat((Map<String, Object>) prefs.get("subscribed")).containsEntry("announcements", true);
        prefs = json(researcher.put("/api/v1/me/email-preferences", Map.of("subscribed", Map.of("digest", false))));
        assertThat((Map<String, Object>) prefs.get("subscribed")).containsEntry("digest", false).containsEntry("announcements", true);
        researcher.post("/api/v1/admin/communication/audiences/preview", Map.of()).andExpect(status().isForbidden());
    }

    /** queued in the outbox, or already delivered/failed by the outbox dispatcher (SMTP may or may not be up). */
    private static long handedOver(Map<String, Object> m) {
        return ((Number) m.get("queued")).longValue() + ((Number) m.get("sent")).longValue() + ((Number) m.get("failed")).longValue();
    }

    private static String mail(String family, String n) {
        return family + "." + n + "@example.edu";
    }

    private String person(TestClient admin, String given, String family, String unit, String position, String n) throws Exception {
        return (String) Fixtures.person(admin, given, family, unit, position,
                Map.of("email", mail(family.toLowerCase(), n))).get("id");
    }

    private static Map<String, Object> audience(String unit, List<String> positions, List<String> statuses, Boolean orcid,
                                                Boolean account) {
        Map<String, Object> m = new HashMap<>();
        m.put("unitIds", List.of(unit));
        m.put("staffPositions", positions);
        m.put("personStatuses", statuses);
        m.put("hasOrcid", orcid);
        m.put("hasAccount", account);
        return m;
    }

    private long count(TestClient admin, Map<String, Object> audience) throws Exception {
        return ((Number) json(admin.post("/api/v1/admin/communication/audiences/preview", audience).andExpect(status().isOk()))
                .get("count")).longValue();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> metrics(TestClient admin, String id) throws Exception {
        return (Map<String, Object>) json(admin.get("/api/v1/admin/communication/campaigns/" + id)).get("metrics");
    }

    /** A checksum-valid ORCID unique to this run. */
    private static String orcid(String n) {
        long base = Math.abs((long) n.hashCode()) % 1_000_000_000_000_000L;
        String digits = String.format("%015d", base);
        int total = 0;
        for (char ch : digits.toCharArray()) {
            total = (total + (ch - '0')) * 2;
        }
        int r = (12 - total % 11) % 11;
        String check = r == 10 ? "X" : String.valueOf(r);
        String all = digits + check;
        return all.substring(0, 4) + "-" + all.substring(4, 8) + "-" + all.substring(8, 12) + "-" + all.substring(12);
    }
}
