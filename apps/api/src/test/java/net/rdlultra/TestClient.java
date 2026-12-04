package net.rdlultra;

import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import jakarta.servlet.http.Cookie;
import net.rdlultra.shared.json.Json;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.Map;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

/** Session-aware HTTP helper for integration tests (cookie session + CSRF + TOTP). */
public final class TestClient {

    public static final String SETUP_TOKEN = "test-setup-token";
    public static final String ADMIN_EMAIL = "admin@example.edu";
    public static final String ADMIN_PASSWORD = "Gizli-Parola-2026!";

    private final MockMvc mvc;
    private Cookie session;
    private String lastLoginStatus;
    private String password;
    /** MFA-verified admin session per context: TOTP codes are single-use (L2), so the admin logs in once. */
    private static final java.util.Map<MockMvc, Cookie> ADMIN_SESSIONS = new java.util.IdentityHashMap<>();
    /** Admin TOTP secret per Spring test context (one MockMvc per context; contexts have separate databases). */
    private static final java.util.Map<MockMvc, String> ADMIN_MFA_SECRETS = new java.util.IdentityHashMap<>();

    /** Logged-in, MFA-verified installation admin (MFA enrolled once per Spring context, secret shared). */
    public static synchronized TestClient admin(MockMvc mvc) throws Exception {
        ensureSetup(mvc);
        Cookie cached = ADMIN_SESSIONS.get(mvc);
        if (cached != null) {
            TestClient reuse = new TestClient(mvc);
            reuse.session = cached;
            reuse.password = ADMIN_PASSWORD;
            String me = reuse.get("/api/v1/auth/me").andReturn().getResponse().getContentAsString();
            if (me.contains("\"mfaVerified\":true")) {
                return reuse;
            }
            ADMIN_SESSIONS.remove(mvc);
        }
        TestClient c = new TestClient(mvc).login(ADMIN_EMAIL, ADMIN_PASSWORD);
        if ("MFA_REQUIRED".equals(c.lastLoginStatus)) {
            c.verifyMfa(ADMIN_MFA_SECRETS.get(mvc));
        } else {
            ADMIN_MFA_SECRETS.put(mvc, c.enableMfa());
        }
        ADMIN_SESSIONS.put(mvc, c.session);
        return c;
    }

    public Cookie session() {
        return session;
    }

    /** Waits until the next TOTP step so a fresh code is accepted (codes are single-use, L2). */
    public static void nextTotpStep() throws InterruptedException {
        long ms = 30_000 - (System.currentTimeMillis() % 30_000) + 200;
        Thread.sleep(ms);
    }

    public void verifyMfa(String secret) throws Exception {
        MvcResult r = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/mfa/verify").with(csrf())
                .with(req -> { if (session != null) { req.setCookies(session); } return req; })
                .contentType(MediaType.APPLICATION_JSON).content(Json.write(Map.of("code", totp(secret))))).andReturn();
        if (r.getResponse().getContentAsString().contains("mfa_invalid")) {
            nextTotpStep(); // the current step's code was already used (single-use codes, L2)
            r = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/mfa/verify").with(csrf())
                    .with(req -> { if (session != null) { req.setCookies(session); } return req; })
                    .contentType(MediaType.APPLICATION_JSON).content(Json.write(Map.of("code", totp(secret))))).andReturn();
        }
        Cookie renewed = r.getResponse().getCookie("ULTRA_SESSION");
        if (renewed != null) {
            session = renewed;
        }
    }

    public TestClient(MockMvc mvc) {
        this.mvc = mvc;
    }

    /** Idempotent installation setup used by tests that need an institution and an admin. */
    public static void ensureSetup(MockMvc mvc) throws Exception {
        String status = mvc.perform(MockMvcRequestBuilders.get("/api/v1/setup/status")).andReturn().getResponse().getContentAsString();
        if (status.contains("true")) {
            return;
        }
        mvc.perform(MockMvcRequestBuilders.post("/api/v1/setup/complete").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("""
                {"token":"%s","institution":{"name":{"tr":"Örnek Üniversitesi","en":"Example University","az":"Nümunə Universiteti"},
                 "countryCode":"TR","regionProfile":"TR","defaultLocale":"tr","requiredLocales":["tr","en"],
                 "fallbackChain":["tr","en","az"]},
                 "admin":{"email":"%s","displayName":"Sistem Yöneticisi","password":"%s"}}
                """.formatted(SETUP_TOKEN, ADMIN_EMAIL, ADMIN_PASSWORD)));
    }

    public TestClient login(String email, String password) throws Exception {
        MvcResult r = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(Json.write(Map.of("email", email, "password", password)))).andReturn();
        session = r.getResponse().getCookie("ULTRA_SESSION");
        this.password = password;
        String body = r.getResponse().getContentAsString();
        lastLoginStatus = body.contains("MFA_REQUIRED") ? "MFA_REQUIRED" : "AUTHENTICATED";
        if (session == null) {
            throw new IllegalStateException("Login failed for " + email + ": " + r.getResponse().getStatus() + " "
                    + r.getResponse().getContentAsString());
        }
        return this;
    }

    /** Enrols TOTP and upgrades the session to MFA-verified. Returns the secret for later logins. */
    public String enableMfa() throws Exception {
        String body = post("/api/v1/auth/mfa/setup", Map.of("password", password)).andReturn().getResponse().getContentAsString();
        if (body.contains("mfa_enrolment_token_required")) {
            // M5: privileged accounts need the one-time enrolment token e-mailed to them
            post("/api/v1/auth/mfa/enrolment-token", Map.of("password", password));
            String token = latestEnrolmentToken();
            body = post("/api/v1/auth/mfa/setup", Map.of("password", password, "enrolmentToken", token))
                    .andReturn().getResponse().getContentAsString();
        }
        String secret = (String) Json.read(body, Map.class).get("secret");
        if (secret == null) {
            throw new IllegalStateException("MFA setup failed: " + body);
        }
        MvcResult r = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/mfa/enable").with(csrf()).with(req -> { if (session != null) { req.setCookies(session); } return req; })
                .contentType(MediaType.APPLICATION_JSON)
                .content(Json.write(Map.of("code", totp(secret))))).andReturn();
        Cookie renewed = r.getResponse().getCookie("ULTRA_SESSION");
        if (renewed != null) {
            session = renewed;
        }
        return secret;
    }

    /** Enrols MFA with an enrolment token handed out by setup or an administrator (M5). */
    public String enableMfaWithToken(String enrolmentToken) throws Exception {
        String body = post("/api/v1/auth/mfa/setup", Map.of("password", password, "enrolmentToken", enrolmentToken))
                .andReturn().getResponse().getContentAsString();
        String secret = (String) Json.read(body, Map.class).get("secret");
        if (secret == null) {
            throw new IllegalStateException("MFA setup failed: " + body);
        }
        MvcResult r = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/mfa/enable").with(csrf())
                .with(req -> { if (session != null) { req.setCookies(session); } return req; })
                .contentType(MediaType.APPLICATION_JSON).content(Json.write(Map.of("code", totp(secret))))).andReturn();
        Cookie renewed = r.getResponse().getCookie("ULTRA_SESSION");
        if (renewed != null) {
            session = renewed;
        }
        return secret;
    }

    /** Enrols MFA after a password change (the client remembers the password it logged in with). */
    public String enableMfaWithPassword(String currentPassword) throws Exception {
        this.password = currentPassword;
        return enableMfa();
    }

    /** Reads the newest MFA enrolment link e-mailed to this client's account from the outbox. */
    private String latestEnrolmentToken() throws Exception {
        String me = get("/api/v1/auth/me").andReturn().getResponse().getContentAsString();
        String email = (String) Json.read(me, Map.class).get("email");
        org.springframework.jdbc.core.JdbcTemplate jdbc = mvc.getDispatcherServlet().getWebApplicationContext()
                .getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        String text = jdbc.queryForObject("select body_text from email_message where to_address = ? and template_code = "
                + "'identity.mfa_enrolment' order by created_at desc limit 1", String.class, email);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/panel/security/mfa/([A-Za-z0-9_-]+)").matcher(text);
        if (!m.find()) {
            throw new IllegalStateException("No enrolment link in " + text);
        }
        return m.group(1);
    }

    public static String totp(String secret) throws Exception {
        long counter = Math.floorDiv(System.currentTimeMillis() / 1000, 30);
        return new DefaultCodeGenerator(HashingAlgorithm.SHA1).generate(secret, counter);
    }

    public ResultActions get(String url) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url).with(req -> { if (session != null) { req.setCookies(session); } return req; }));
    }

    public ResultActions post(String url, Object body) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url).with(csrf())
                .with(req -> { if (session != null) { req.setCookies(session); } return req; }).contentType(MediaType.APPLICATION_JSON).content(Json.write(body)));
    }

    public ResultActions put(String url, Object body) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(url).with(csrf())
                .with(req -> { if (session != null) { req.setCookies(session); } return req; }).contentType(MediaType.APPLICATION_JSON).content(Json.write(body)));
    }

    public ResultActions delete(String url) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url).with(csrf())
                .with(req -> { if (session != null) { req.setCookies(session); } return req; }));
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> json(ResultActions r) throws Exception {
        return Json.read(r.andReturn().getResponse().getContentAsString(), Map.class);
    }
}
