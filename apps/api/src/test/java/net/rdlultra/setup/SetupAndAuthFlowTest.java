package net.rdlultra.setup;

import jakarta.servlet.http.Cookie;
import net.rdlultra.IntegrationTest;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A1 acceptance: one-time setup, login, deny-by-default, privileged permissions require MFA.
 */
@IntegrationTest
@org.springframework.test.context.TestPropertySource(properties = "test.context=fresh-installation")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SetupAndAuthFlowTest {

    static final String SETUP_BODY = """
            {"token":"%s",
             "institution":{"name":{"tr":"Örnek Üniversitesi","en":"Example University","az":"Nümunə Universiteti"},
               "shortName":"ÖÜ","countryCode":"TR","regionProfile":"TR","defaultLocale":"tr",
               "requiredLocales":["tr","en"],"fallbackChain":["tr","en","az"],"primaryColor":"#1f3a5f"},
             "admin":{"email":"admin@example.edu","displayName":"Sistem Yöneticisi","password":"Gizli-Parola-2026!"}}
            """;

    @Autowired
    MockMvc mvc;

    @Test
    @Order(1)
    void setupRejectsWrongTokenThenCompletesOnce() throws Exception {
        mvc.perform(get("/api/v1/setup/status")).andExpect(jsonPath("$.completed").value(false));

        mvc.perform(post("/api/v1/setup/complete").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(SETUP_BODY.formatted("wrong")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("setup_token_invalid"));

        mvc.perform(post("/api/v1/setup/complete").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(SETUP_BODY.formatted("test-setup-token")))
                .andExpect(status().isOk())
                // M5: the first administrator receives a one-time MFA enrolment token in the setup result
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.adminMfaEnrolmentToken").isNotEmpty());

        mvc.perform(post("/api/v1/setup/complete").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(SETUP_BODY.formatted("test-setup-token")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("setup_completed"));

        mvc.perform(get("/api/v1/public/config"))
                .andExpect(jsonPath("$.setupCompleted").value(true))
                .andExpect(jsonPath("$.institution.name.az").value("Nümunə Universiteti"));
    }

    @Test
    @Order(2)
    void protectedEndpointsDenyAnonymous() throws Exception {
        mvc.perform(get("/api/v1/admin/users")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me")).andExpect(jsonPath("$.authenticated").value(false));
    }

    @Test
    @Order(3)
    void wrongPasswordIsRejected() throws Exception {
        mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin@example.edu\",\"password\":\"nope-nope-nope\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
    }

    @Test
    @Order(4)
    void adminWithoutMfaIsLoggedInButPrivilegedActionsAreDenied() throws Exception {
        MvcResult login = mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"Admin@Example.edu\",\"password\":\"Gizli-Parola-2026!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHENTICATED"))
                .andReturn();
        // Spring Session (Redis) carries the session in the ULTRA_SESSION cookie
        Cookie session = login.getResponse().getCookie("ULTRA_SESSION");
        org.assertj.core.api.Assertions.assertThat(session).isNotNull();
        org.assertj.core.api.Assertions.assertThat(session.isHttpOnly()).isTrue();

        mvc.perform(get("/api/v1/auth/me").cookie(session))
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.mfaSetupRequired").value(true));

        // privileged permission without an MFA-verified session → 403 (deny-by-default)
        mvc.perform(get("/api/v1/admin/users").cookie(session)).andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/auth/logout").cookie(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(jsonPath("$.authenticated").value(false));
    }

    @Test
    @Order(5)
    void unsafeRequestWithoutCsrfIsRejected() throws Exception {
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .cookie(new Cookie("x", "y"))
                        .content("{\"email\":\"admin@example.edu\",\"password\":\"Gizli-Parola-2026!\"}"))
                .andExpect(status().isForbidden());
    }
}
