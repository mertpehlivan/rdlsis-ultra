package net.rdlultra.setup;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T1 (setup installs the region catalogue, idempotent, reported and audited) and the request budgets of the security
 * review (L1 forgot-password / token endpoints without killing valid tokens, L10 setup token guessing, public search,
 * L4 atomic counters with expiry). Own context: fresh installation, low budgets.
 */
@IntegrationTest
@TestPropertySource(properties = {"test.context=setup-catalogue", "app.setup.install-catalog=true",
        "app.security.token-budget-per-ip=3", "app.security.setup-attempts-per-ip=4", "app.publicsite.searches-per-minute=3",
        "app.public.internal-token=test-internal-token"})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SetupCatalogueAndRateLimitTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StringRedisTemplate redis;

    static String enrolmentToken;

    @Test
    @Order(1)
    @SuppressWarnings("unchecked")
    void setupInstallsTheRegionCatalogue() throws Exception {
        String body = mvc.perform(post("/api/v1/setup/complete").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(SetupAndAuthFlowTest.SETUP_BODY.formatted(TestClient.SETUP_TOKEN)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Map<String, Object> result = net.rdlultra.shared.json.Json.read(body, Map.class);
        Map<String, Object> catalogue = (Map<String, Object>) result.get("catalogue");
        assertThat(catalogue.get("region")).isEqualTo("TR");
        assertThat((Integer) catalogue.get("installed")).isGreaterThan(20);
        assertThat((List<?>) catalogue.get("failed")).isEmpty();
        assertThat(catalogue.get("error")).isNull();
        enrolmentToken = (String) result.get("adminMfaEnrolmentToken");
        assertThat(enrolmentToken).isNotBlank();
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'setup.catalogue_install'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from record_type", Integer.class)).isGreaterThan(20);
    }

    @Test
    @Order(2)
    @SuppressWarnings("unchecked")
    void firstAdminEnrolsWithTheSetupTokenAndCatalogueUpdatesStayInsertOnly() throws Exception {
        TestClient admin = new TestClient(mvc).login(TestClient.ADMIN_EMAIL, TestClient.ADMIN_PASSWORD);
        admin.enableMfaWithToken(enrolmentToken);
        admin.get("/api/v1/admin/users").andExpect(status().isOk());
        Map<String, Object> again = json(admin.post("/api/v1/admin/forms/catalog/install?region=TR", Map.of())
                .andExpect(status().isOk()));
        assertThat((List<?>) again.get("installed")).isEmpty();
        assertThat((Map<String, Object>) again.get("failures")).isEmpty();
        assertThat((List<?>) again.get("skipped")).isNotEmpty();
    }

    @Test
    @Order(3)
    void setupTokenGuessingIsThrottled() throws Exception {
        // budget 4 per client: the completion above used one
        for (int i = 0; i < 3; i++) {
            new TestClient(mvc).post("/api/v1/setup/verify-token", Map.of("token", "guess-" + i)).andExpect(status().isOk());
        }
        new TestClient(mvc).post("/api/v1/setup/verify-token", Map.of("token", "guess-x")).andExpect(status().isTooManyRequests());
    }

    @Test
    @Order(4)
    void publicSearchHasACheapBudgetWithAnExpiringCounter() throws Exception {
        for (int i = 0; i < 3; i++) {
            new TestClient(mvc).get("/api/v1/public/researchers?q=ali" + i).andExpect(status().isOk());
        }
        // a 429 says when to retry: Retry-After header + retryAfterSeconds (seconds until the 1-minute window resets)
        var limited = new TestClient(mvc).get("/api/v1/public/researchers?q=ali").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_requests")).andReturn().getResponse();
        long retryAfter = Long.parseLong(limited.getHeader("Retry-After"));
        assertThat(retryAfter).isBetween(1L, 60L);
        assertThat(((Number) net.rdlultra.shared.json.Json.read(limited.getContentAsString(), Map.class)
                .get("retryAfterSeconds")).longValue()).isEqualTo(retryAfter);
        new TestClient(mvc).get("/api/v1/public/researchers").andExpect(status().isOk()); // browsing is not counted
        Long ttl = redis.getExpire("rdlultra:rl:public-search:127.0.0.1");
        assertThat(ttl).isNotNull().isPositive(); // L4: INCR and EXPIRE are one atomic step
    }

    @Test
    @Order(5)
    void publicSearchBudgetCountsTheHintedClientOnlyForTheTrustedWebServer() throws Exception {
        // the remote address (127.0.0.1) is exhausted by the test above; the portal's server-side calls carry the
        // visitor's address + the shared secret, and each visitor gets their own budget
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/v1/public/researchers?q=veli" + i).header("X-Ultra-Client-IP", "203.0.113.7")
                    .header("X-Ultra-Internal", "test-internal-token")).andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/public/search?q=veli").header("X-Ultra-Client-IP", "203.0.113.7")
                        .header("X-Ultra-Internal", "test-internal-token")).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        mvc.perform(get("/api/v1/public/researchers?q=veli").header("X-Ultra-Client-IP", "2001:db8::42")
                .header("X-Ultra-Internal", "test-internal-token")).andExpect(status().isOk());
        assertThat(redis.getExpire("rdlultra:rl:public-search:203.0.113.7")).isPositive();
        // without the secret (or with a wrong one) the hint is ignored: the remote address counts — still exhausted
        mvc.perform(get("/api/v1/public/researchers?q=veli").header("X-Ultra-Client-IP", "198.51.100.1"))
                .andExpect(status().isTooManyRequests());
        mvc.perform(get("/api/v1/public/researchers?q=veli").header("X-Ultra-Client-IP", "198.51.100.1")
                .header("X-Ultra-Internal", "test-internal-tokenX")).andExpect(status().isTooManyRequests());
        // a malformed hint from the trusted caller falls back to the remote address
        mvc.perform(get("/api/v1/public/researchers?q=veli").header("X-Ultra-Client-IP", "evil.example, 1.2.3.4")
                .header("X-Ultra-Internal", "test-internal-token")).andExpect(status().isTooManyRequests());
        assertThat(redis.hasKey("rdlultra:rl:public-search:198.51.100.1")).isFalse();
    }

    @Test
    @Order(6)
    void forgotPasswordIsBudgetedWithoutKillingEarlierLinks() throws Exception {
        TestClient anon = new TestClient(mvc);
        anon.post("/api/v1/auth/password/forgot", Map.of("email", TestClient.ADMIN_EMAIL)).andExpect(status().isAccepted());
        String first = latestResetToken();
        anon.post("/api/v1/auth/password/forgot", Map.of("email", TestClient.ADMIN_EMAIL)).andExpect(status().isAccepted());
        anon.post("/api/v1/auth/password/forgot", Map.of("email", TestClient.ADMIN_EMAIL)).andExpect(status().isAccepted());
        anon.post("/api/v1/auth/password/forgot", Map.of("email", TestClient.ADMIN_EMAIL)).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After")).andExpect(jsonPath("$.retryAfterSeconds").isNumber());
        // the first link still works although newer ones were requested
        anon.post("/api/v1/auth/password/reset", Map.of("token", first, "password", "Baska-Parola-2026!"))
                .andExpect(status().isNoContent());
        // the reset ended every session and spent the other links
        assertThat(jdbc.queryForObject("select count(*) from user_token t join user_account u on u.id = t.user_id "
                + "where lower(u.email) = lower(?) and t.purpose = 'PASSWORD_RESET' and t.used_at is null", Integer.class,
                TestClient.ADMIN_EMAIL)).isZero();
    }

    private String latestResetToken() {
        String text = jdbc.queryForObject("select body_text from email_message where to_address = ? and "
                + "template_code = 'identity.password_reset' order by created_at desc limit 1", String.class, TestClient.ADMIN_EMAIL);
        Matcher m = Pattern.compile("/auth/reset/([A-Za-z0-9_-]+)").matcher(text);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }
}
