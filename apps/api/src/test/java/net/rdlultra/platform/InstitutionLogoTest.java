package net.rdlultra.platform;

import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Institution logo: upload by type detection, public serving with caching and SVG sandbox, replace, remove. */
@IntegrationTest
class InstitutionLogoTest {

    /** Smallest valid PNG (1×1, transparent). */
    private static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=");
    private static final byte[] SVG = ("<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\">"
            + "<rect width=\"10\" height=\"10\" fill=\"#123456\"/></svg>").getBytes(StandardCharsets.UTF_8);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    private ResultActions upload(TestClient c, byte[] body) throws Exception {
        return mvc.perform(post("/api/v1/admin/institution/logo").with(csrf()).cookie(c.session())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(body));
    }

    @Test
    void uploadServeReplaceRemove() throws Exception {
        TestClient admin = TestClient.admin(mvc);

        // refused: wrong type (declared type is ignored), active SVG, external reference, empty, too large
        upload(admin, "GIF89a not a logo".getBytes(StandardCharsets.UTF_8)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("logo_unsupported_type"));
        upload(admin, "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("logo_svg_active_content"));
        upload(admin, "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect onload=\"x()\"/></svg>".getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("logo_svg_active_content"));
        upload(admin, "<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"https://evil.example/x.png\"/></svg>".getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("logo_svg_active_content"));
        upload(admin, new byte[0]).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("logo_empty"));
        byte[] big = new byte[512 * 1024 + 10];
        System.arraycopy(PNG, 0, big, 0, PNG.length);
        upload(admin, big).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("logo_too_large"));

        // unauthenticated upload refused
        mvc.perform(post("/api/v1/admin/institution/logo").with(csrf()).contentType(MediaType.APPLICATION_OCTET_STREAM).content(PNG))
                .andExpect(status().isUnauthorized());

        // PNG accepted: logoUrl versioned by content, public config shows it, served with immutable caching
        Map<String, Object> inst = json(upload(admin, PNG).andExpect(status().isOk()));
        String url = (String) inst.get("logoUrl");
        assertThat(url).startsWith("/api/v1/public/institution/logo?v=");
        Map<String, Object> cfg = json(mvc.perform(get("/api/v1/public/config")).andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        Map<String, Object> publicInst = (Map<String, Object>) cfg.get("institution");
        assertThat(publicInst).containsEntry("logoUrl", url);
        var served = mvc.perform(get(url)).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn().getResponse();
        assertThat(served.getContentAsByteArray()).isEqualTo(PNG);
        assertThat(served.getHeader("Cache-Control")).contains("immutable");
        String etag = served.getHeader("ETag");
        mvc.perform(get(url).header("If-None-Match", etag)).andExpect(status().isNotModified());

        // SVG replaces it: new version, sandboxed, the old logo row is deleted
        String svgUrl = (String) json(upload(admin, SVG).andExpect(status().isOk())).get("logoUrl");
        assertThat(svgUrl).isNotEqualTo(url);
        mvc.perform(get(svgUrl)).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/svg+xml"))
                .andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("sandbox")));
        assertThat(jdbc.queryForObject("select count(*) from institution_logo", Integer.class)).isEqualTo(1);

        // remove: no logo, public endpoint 404, audited
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/admin/institution/logo")
                .with(csrf()).cookie(admin.session())).andExpect(status().isOk()).andExpect(jsonPath("$.logoUrl").isEmpty());
        mvc.perform(get("/api/v1/public/institution/logo")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from institution_logo", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "select count(*) from audit_event where action in ('institution.logo.update', 'institution.logo.remove')",
                Integer.class)).isEqualTo(3);
    }
}
