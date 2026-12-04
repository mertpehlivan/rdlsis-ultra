package net.rdlultra.support;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F8 support: ticket lifecycle for signed-in users and the protected anonymous contact form. */
@IntegrationTest
class SupportFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void ticketLifecycle() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Hukuk Fakültesi " + n);
        String personId = (String) Fixtures.person(admin, "Selim", "Destek" + n, unit, "core:professor", Map.of()).get("id");
        String email = "selim." + n + "@example.edu";
        TestClient user = Fixtures.account(mvc, jdbc, admin, personId, email);

        user.post("/api/v1/support/tickets", Map.of("categoryCode", "core:nope", "subject", "x", "body", "y"))
                .andExpect(jsonPath("$.code").value("unknown_reference"));
        Map<String, Object> t = json(user.post("/api/v1/support/tickets", Map.of("categoryCode", "core:publications",
                "subject", "Eserim görünmüyor " + n, "body", "2024 makalem profilimde yok.")).andExpect(status().isCreated()));
        String id = (String) t.get("id");
        assertThat(t).containsEntry("status", "OPEN").containsEntry("priority", "NORMAL");
        assertThat(mailCount(email, "support.ticket_received")).isEqualTo(1);

        // the requester cannot use the desk; staff see the ticket with its SLA
        user.get("/api/v1/admin/support/tickets").andExpect(status().isForbidden());
        Map<String, Object> desk = json(admin.get("/api/v1/admin/support/tickets?q=" + t.get("reference")));
        Map<String, Object> row = ((List<Map<String, Object>>) desk.get("items")).getFirst();
        assertThat(row).containsEntry("id", id).containsEntry("overdue", false);
        Instant created = instant(row.get("createdAt"));
        assertThat(instant(row.get("slaDueAt"))).isAfterOrEqualTo(created.plusSeconds(72 * 3600 - 5));

        // internal note stays internal; a public reply mails the requester and waits for them
        admin.post("/api/v1/admin/support/tickets/" + id + "/messages", Map.of("body", "Gizli not: MAW kaydı kontrol edilecek",
                "internal", true)).andExpect(status().isOk());
        Map<String, Object> afterReply = json(admin.post("/api/v1/admin/support/tickets/" + id + "/messages",
                Map.of("body", "Eser bir sonraki eşitlemede gelecektir.")).andExpect(status().isOk()));
        assertThat(afterReply).containsEntry("status", "WAITING_USER");
        assertThat((List<?>) afterReply.get("messages")).hasSize(2);
        assertThat(mailCount(email, "support.reply")).isEqualTo(1);
        Map<String, Object> mine = json(user.get("/api/v1/support/tickets/" + id));
        assertThat((List<Map<String, Object>>) mine.get("messages")).singleElement()
                .satisfies(m -> assertThat(m.get("body")).asString().startsWith("Eser bir sonraki"));
        assertThat(Json.write(mine)).doesNotContain("Gizli not");
        Fixtures.await("in-app notification for the reply", () -> jdbc.queryForObject("""
                select count(*) from notification n join user_account u on u.id = n.user_id
                where u.email = ? and n.type = 'SUPPORT_REPLY'""", Integer.class, email) == 1);

        // requester answers → reopened; assignment → in progress; staff resolve; priority recomputes SLA
        assertThat(json(user.post("/api/v1/support/tickets/" + id + "/messages", Map.of("body", "Teşekkürler")))
                .get("status")).isEqualTo("OPEN");
        String adminId = jdbc.queryForObject("select id::text from user_account where email = ?", String.class, TestClient.ADMIN_EMAIL);
        assertThat(json(admin.post("/api/v1/admin/support/tickets/" + id + "/assign", Map.of("assigneeUserId", adminId)))
                .get("status")).isEqualTo("IN_PROGRESS");
        Map<String, Object> notStaff = new HashMap<>();
        notStaff.put("assigneeUserId", jdbc.queryForObject("select id::text from user_account where email = ?", String.class, email));
        admin.post("/api/v1/admin/support/tickets/" + id + "/assign", notStaff)
                .andExpect(jsonPath("$.code").value("assignee_not_support_staff"));
        Map<String, Object> urgent = json(admin.post("/api/v1/admin/support/tickets/" + id + "/priority", Map.of("priority", "URGENT")));
        assertThat(instant(urgent.get("slaDueAt"))).isBefore(created.plusSeconds(5 * 3600));
        assertThat(json(admin.post("/api/v1/admin/support/tickets/" + id + "/status", Map.of("status", "RESOLVED", "note", "çözüldü")))
                .get("status")).isEqualTo("RESOLVED");
        admin.post("/api/v1/admin/support/tickets/" + id + "/status", Map.of("status", "WAITING_USER"))
                .andExpect(jsonPath("$.code").value("invalid_status_transition"));
        assertThat(json(user.post("/api/v1/support/tickets/" + id + "/close", Map.of())).get("status")).isEqualTo("CLOSED");
        user.post("/api/v1/support/tickets/" + id + "/messages", Map.of("body", "bir şey daha")).andExpect(status().isConflict());

        // other users never see the ticket
        String otherPerson = (String) Fixtures.person(admin, "Nur", "Başka" + n, unit, "core:professor", Map.of()).get("id");
        TestClient other = Fixtures.account(mvc, jdbc, admin, otherPerson, "nur." + n + "@example.edu");
        other.get("/api/v1/support/tickets/" + id).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from audit_event where entity_type = 'SupportTicket' and entity_id = ?",
                Integer.class, id)).isGreaterThanOrEqualTo(7);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anonymousContactFormProtections() throws Exception {
        TestClient.ensureSetup(mvc);
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String ip = "10.77." + (Math.abs(n.hashCode()) % 200) + ".";
        String email = "ziyaretci." + n + "@example.org";

        // honeypot: same answer, nothing stored, nothing sent
        String tokenA = token();
        submit(ip + "1", form(tokenA, email, "Spam " + n, "http://spam.example")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("verification_sent"));
        assertThat(jdbc.queryForObject("select count(*) from support_ticket where requester_email = ?", Integer.class, email)).isZero();

        // too fast (< 3 s after the token was issued)
        submit(ip + "1", form(token(), email, "Hızlı " + n, null)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("form_submitted_too_fast"));
        // forged / garbage token
        submit(ip + "1", form("123.abc.def", email, "Sahte " + n, null)).andExpect(jsonPath("$.code").value("invalid_form_token"));

        String valid = token();
        String reuse = token();
        String r1 = token();
        String r2 = token();
        String r3 = token();
        Thread.sleep(3_200);
        String subject = "Profilimde hata var " + n;
        submit(ip + "2", form(valid, email, subject, null)).andExpect(status().isAccepted());
        // single use
        submit(ip + "2", form(valid, email, subject, null)).andExpect(jsonPath("$.code").value("form_token_used"));

        // stored but invisible to staff until verified; the verification mail carries no submitted content
        Map<String, Object> stored = jdbc.queryForMap("select id, verified_at from support_ticket where requester_email = ?", email);
        assertThat(stored.get("verified_at")).isNull();
        assertThat(json(admin.get("/api/v1/admin/support/tickets?q=" + email)).get("total")).isEqualTo(0);
        admin.get("/api/v1/admin/support/tickets/" + stored.get("id")).andExpect(status().isNotFound());
        Map<String, Object> verifyMail = jdbc.queryForMap("""
                select subject, body_text, body_html from email_message where to_address = ? and template_code = 'support.contact_verify'""",
                email);
        assertThat(verifyMail.values().toString()).doesNotContain(subject).doesNotContain("Ziyaretçi");
        assertThat(jdbc.queryForObject("select count(*) from email_message where to_address = ?", Integer.class, email)).isEqualTo(1);

        // verification → visible to staff, tracking link mailed
        String verifyToken = match((String) verifyMail.get("body_text"), "/contact/verify/([A-Za-z0-9_-]+)");
        Map<String, Object> verified = json(anon("/api/v1/public/contact/verify", Map.of("token", verifyToken), ip + "3")
                .andExpect(status().isOk()));
        assertThat(verified.get("reference")).isNotNull();
        anon("/api/v1/public/contact/verify", Map.of("token", verifyToken), ip + "3")
                .andExpect(jsonPath("$.code").value("invalid_verification_token"));
        assertThat(json(admin.get("/api/v1/admin/support/tickets?q=" + email)).get("total")).isEqualTo(1);
        String received = jdbc.queryForObject("select body_text from email_message where to_address = ? and template_code = 'support.ticket_received'",
                String.class, email);
        String tracking = match(received, "/support/track/([A-Za-z0-9_-]+)");
        Map<String, Object> view = json(mvc.perform(get("/api/v1/public/contact/tickets/" + tracking)).andExpect(status().isOk()));
        assertThat(view).containsEntry("subject", subject).containsEntry("requesterEmail", null);
        anon("/api/v1/public/contact/tickets/" + tracking + "/messages", Map.of("body", "Ek bilgi"), ip + "3").andExpect(status().isOk());
        // staff reply reaches the verified address with the (same) tracking link
        admin.post("/api/v1/admin/support/tickets/" + stored.get("id") + "/messages", Map.of("body", "İnceliyoruz."))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select body_text from email_message where to_address = ? and template_code = 'support.reply'",
                String.class, email)).contains("/support/track/" + tracking);

        // per-address limit (3 per hour): the verified submission counted once, two more pass, the next is refused
        submit(ip + "4", form(r1, email, "İkinci " + n, null)).andExpect(status().isAccepted());
        submit(ip + "5", form(r2, email, "Üçüncü " + n, null)).andExpect(status().isAccepted());
        submit(ip + "6", form(r3, email, "Dördüncü " + n, null)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_requests"))
                .andExpect(jsonPath("$.retryAfterSeconds").isNumber())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("Retry-After"));
        // per-IP limit (5 per hour): every attempt counts, honeypot hits included
        String busy = ip + "9";
        for (int i = 0; i < 5; i++) {
            submit(busy, form(reuse, "x" + i + n + "@example.org", "Deneme", "bot")).andExpect(status().isAccepted());
        }
        submit(busy, form(reuse, "y" + n + "@example.org", "Deneme", null)).andExpect(status().isTooManyRequests());
    }

    private String token() throws Exception {
        return (String) json(mvc.perform(get("/api/v1/public/contact/token")).andExpect(status().isOk())).get("token");
    }

    private static Map<String, Object> form(String token, String email, String subject, String honeypot) {
        Map<String, Object> m = new HashMap<>();
        m.put("token", token);
        m.put("website", honeypot);
        m.put("name", "Ziyaretçi");
        m.put("email", email);
        m.put("categoryCode", "core:profile");
        m.put("subject", subject);
        m.put("body", "Merhaba, bir sorum var.");
        m.put("locale", "tr");
        return m;
    }

    private ResultActions submit(String ip, Map<String, Object> body) throws Exception {
        return anon("/api/v1/public/contact", body, ip);
    }

    private ResultActions anon(String url, Object body, String ip) throws Exception {
        return mvc.perform(post(url).with(csrf()).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }).contentType(MediaType.APPLICATION_JSON).content(Json.write(body)));
    }

    private int mailCount(String to, String template) {
        Integer c = jdbc.queryForObject("select count(*) from email_message where to_address = ? and template_code = ?",
                Integer.class, to, template);
        return c == null ? 0 : c;
    }

    private static String match(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as(regex + " in " + text).isTrue();
        return m.group(1);
    }

    /** JDBC read models may serialise timestamps as ISO strings or epoch milliseconds. */
    private static Instant instant(Object o) {
        return o instanceof Number num ? Instant.ofEpochMilli(num.longValue()) : Instant.parse(String.valueOf(o));
    }
}
