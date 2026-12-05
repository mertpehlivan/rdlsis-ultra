package net.rdlultra.people;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Researcher profile photo: owner upload, type checks, access rules, public serving, removal, erasure. */
@IntegrationTest
class PersonPhotoTest {

    /** Smallest valid PNG (1×1, transparent). */
    private static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    private ResultActions upload(TestClient c, String personId, byte[] body) throws Exception {
        var req = post("/api/v1/people/" + personId + "/photo").with(csrf())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(body);
        return mvc.perform(c == null ? req : req.cookie(c.session()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void ownerUploadsPublicServesRemoveAndErase() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Foto Fakültesi " + n);
        Map<String, Object> person = Fixtures.person(admin, "Deniz", "Fotoğraflı" + n, unit, "core:professor",
                Map.of("publicProfile", true));
        String id = (String) person.get("id");
        String slug = (String) person.get("slug");
        String otherId = (String) Fixtures.person(admin, "Ece", "Başkası" + n, unit, "core:professor", Map.of()).get("id");
        TestClient owner = Fixtures.account(mvc, jdbc, admin, id, "deniz" + n + "@example.edu");

        // refused: SVG / other types, empty, too large, someone else's CV, anonymous
        upload(owner, id, "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("photo_unsupported_type"));
        upload(owner, id, new byte[0]).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("photo_empty"));
        byte[] big = new byte[1024 * 1024 + 10];
        System.arraycopy(PNG, 0, big, 0, PNG.length);
        upload(owner, id, big).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("photo_too_large"));
        upload(owner, otherId, PNG).andExpect(status().isForbidden());
        upload(null, id, PNG).andExpect(status().isUnauthorized());

        // owner upload: CV view carries the version, panel and public URLs serve the bytes
        Map<String, Object> uploaded = json(upload(owner, id, PNG).andExpect(status().isOk()));
        String version = (String) uploaded.get("version");
        assertThat(version).hasSize(12);
        assertThat(json(owner.get("/api/v1/people/" + id + "/cv"))).containsEntry("photoVersion", version);
        var panel = mvc.perform(get("/api/v1/people/" + id + "/photo").cookie(owner.session())).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png")).andReturn().getResponse();
        assertThat(panel.getContentAsByteArray()).isEqualTo(PNG);
        assertThat(panel.getHeader("Cache-Control")).contains("private");

        TestClient anon = new TestClient(mvc);
        Map<String, Object> profile = json(anon.get("/api/v1/public/researchers/" + slug).andExpect(status().isOk()));
        String url = (String) profile.get("photoUrl");
        assertThat(url).isEqualTo("/api/v1/public/researchers/" + slug + "/photo?v=" + version);
        Map<String, Object> list = json(anon.get("/api/v1/public/researchers?q=" + "fotografli" + n.toLowerCase()));
        assertThat((List<Map<String, Object>>) list.get("items")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("photoUrl", url).containsEntry("hasPhoto", true));
        var pub = mvc.perform(get(url)).andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff")).andReturn().getResponse();
        assertThat(pub.getContentAsByteArray()).isEqualTo(PNG);
        assertThat(pub.getHeader("Cache-Control")).contains("max-age");
        mvc.perform(get(url).header("If-None-Match", pub.getHeader("ETag"))).andExpect(status().isNotModified());
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'person.photo.update' and entity_id = ?",
                Long.class, id)).isEqualTo(1L);

        // hidden profile: no public photo
        owner.put("/api/v1/people/" + id + "/visibility", Map.of("publicProfile", false)).andExpect(status().isOk());
        mvc.perform(get(url)).andExpect(status().isNotFound());
        owner.put("/api/v1/people/" + id + "/visibility", Map.of("publicProfile", true)).andExpect(status().isOk());

        // removal
        mvc.perform(delete("/api/v1/people/" + id + "/photo").with(csrf()).cookie(owner.session())).andExpect(status().isNoContent());
        assertThat(json(owner.get("/api/v1/people/" + id + "/cv")).get("photoVersion")).isNull();
        mvc.perform(get(url)).andExpect(status().isNotFound());
        assertThat(json(anon.get("/api/v1/public/researchers/" + slug)).get("photoUrl")).isNull();

        // erasure removes the stored bytes
        upload(admin, otherId, PNG).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from person_photo where person_id = ?::uuid", Long.class, otherId)).isEqualTo(1L);
        admin.post("/api/v1/admin/people/" + otherId + "/erase", Map.of("reason", "test erasure " + n)).andExpect(status().is2xxSuccessful());
        assertThat(jdbc.queryForObject("select count(*) from person_photo where person_id = ?::uuid", Long.class, otherId)).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void colleagueAvatarFollowsPickerVisibility() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String root = Fixtures.rootUnit(admin);
        String unit = Fixtures.unit(admin, "core:faculty", root, "Avatar Fakültesi " + n);
        String elsewhere = Fixtures.unit(admin, "core:faculty", root, "Uzak Fakülte " + n);
        String me = (String) Fixtures.person(admin, "Gül", "Yazar" + n, unit, "core:professor", Map.of()).get("id");
        String colleague = (String) Fixtures.person(admin, "Can", "Meslektaş" + n, unit, "core:professor", Map.of()).get("id");
        String stranger = (String) Fixtures.person(admin, "Nur", "Yabancı" + n, elsewhere, "core:professor", Map.of()).get("id");
        upload(admin, colleague, PNG).andExpect(status().isOk());
        upload(admin, stranger, PNG).andExpect(status().isOk());
        TestClient author = Fixtures.account(mvc, jdbc, admin, me, "gul" + n + "@example.edu");

        // same unit: avatar served with a short private cache; the picker carries the version
        var res = mvc.perform(get("/api/v1/people/" + colleague + "/avatar").cookie(author.session()))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(res.getContentAsByteArray()).isEqualTo(PNG);
        assertThat(res.getHeader("Cache-Control")).contains("private").contains("max-age");
        List<Map<String, Object>> hits = net.rdlultra.shared.json.Json.read(author.get("/api/v1/people/lookup?q=meslektas" + n.toLowerCase())
                .andReturn().getResponse().getContentAsString(), List.class);
        assertThat(hits).singleElement().satisfies(h -> assertThat((String) h.get("photoVersion")).hasSize(12));

        // other unit without a public profile: not visible; anonymous: refused; no photo: 404
        mvc.perform(get("/api/v1/people/" + stranger + "/avatar").cookie(author.session())).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/people/" + colleague + "/avatar")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/people/" + me + "/avatar").cookie(author.session())).andExpect(status().isNotFound());
    }
}
