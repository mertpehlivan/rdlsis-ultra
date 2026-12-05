package net.rdlultra;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.TestClient.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Regression tests for the API findings of docs/analiz/guvenlik-incelemesi-2026-11-05.md (H1, M1–M7, L2, L12, L13, U1).
 * Each test builds its own people/units (unique suffixes) in the shared test database.
 */
@IntegrationTest
class SecurityReviewFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    TestClient admin;
    String n;
    String faculty;

    @BeforeEach
    void setUp() throws Exception {
        admin = TestClient.admin(mvc);
        n = Fixtures.uniq();
        faculty = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Güvenlik Fakültesi " + n);
    }

    private String person(String given, String family) throws Exception {
        return (String) Fixtures.person(admin, given, family, faculty, "core:associate_professor", Map.of()).get("id");
    }

    private TestClient account(String personId, String email) throws Exception {
        return Fixtures.account(mvc, jdbc, admin, personId, email);
    }

    private UUID userId(String email) {
        return jdbc.queryForObject("select id from user_account where lower(email) = lower(?)", UUID.class, email);
    }

    private String publicationType() throws Exception {
        String code = "inst:sec_article_" + n;
        admin.post("/api/v1/admin/forms/types", Map.of("code", code, "coreKind", "PUBLICATION",
                "type", Map.of("groupCode", "test", "sortOrder", 1, "name", Map.of("tr", "Makale", "en", "Article", "az", "Məqalə"))))
                .andExpect(status().isCreated());
        admin.post("/api/v1/admin/forms/" + code + "/publish", Map.of()).andExpect(status().isOk());
        return code;
    }

    private static Map<String, Object> article(String doi, List<Map<String, Object>> contributors) {
        return Map.of("title", Map.of("lang", "en", "en", "Security review work " + doi), "publication_type", "core:article",
                "year", 2025, "doi", doi, "contributors", contributors);
    }

    // ------------------------------------------------------------------ H1 + M1

    @Test
    @SuppressWarnings("unchecked")
    void claimsNeedANameOrOrcidMatchOtherwiseAContributorApproves() throws Exception {
        String type = publicationType();
        String ayla = person("Ayla", "Ersoy" + n);
        String bora = person("Bora", "Tan" + n);
        String cem = person("Cem", "Uz" + n);
        String deniz = person("Deniz", "Yel" + n);
        TestClient aylaC = account(ayla, "ayla." + n + "@example.edu");
        TestClient boraC = account(bora, "bora." + n + "@example.edu");
        TestClient cemC = account(cem, "cem." + n + "@example.edu");
        TestClient denizC = account(deniz, "deniz." + n + "@example.edu");

        String doi = "10.5555/sec." + n;
        Map<String, Object> work = json(aylaC.post("/api/v1/people/" + ayla + "/publications", Map.of("recordTypeCode", type,
                "data", article(doi, List.of(Map.of("name", "Ersoy" + n + ", Ayla", "personId", ayla),
                        Map.of("name", "Tan" + n + ", Bora"), Map.of("name", "Someone Else")))))
                .andExpect(status().isCreated()));
        String pubId = (String) work.get("id");

        // M1: a person not linked to the work cannot read it through their own list
        denizC.get("/api/v1/people/" + deniz + "/publications/" + pubId).andExpect(status().isNotFound());
        aylaC.get("/api/v1/people/" + ayla + "/publications/" + pubId).andExpect(status().isOk());

        // H1: name variant match → linked at once; no match → pending join request
        boraC.post("/api/v1/people/" + bora + "/publications/" + pubId + "/claim", Map.of("position", 2))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLAIMED"))
                .andExpect(jsonPath("$.matchedBy").value("name"));
        Map<String, Object> pending = json(cemC.post("/api/v1/people/" + cem + "/publications/" + pubId + "/claim",
                Map.of("position", 3)).andExpect(status().isAccepted()));
        assertThat(pending.get("status")).isEqualTo("PENDING");
        String requestId = (String) pending.get("requestId");
        assertThat(jdbc.queryForObject("select person_id from publication_contributor where publication_id = ? and position = 3",
                UUID.class, UUID.fromString(pubId))).isNull();

        // the requester cannot approve their own request; a confirmed contributor can (and is notified)
        cemC.post("/api/v1/publications/join-requests/" + requestId + "/decision", Map.of("approve", true))
                .andExpect(status().isForbidden());
        String incoming = aylaC.get("/api/v1/people/" + ayla + "/publications/join-requests").andReturn().getResponse().getContentAsString();
        assertThat(incoming).contains(requestId);
        Fixtures.await("contributor notified", () -> jdbc.queryForObject("""
                select count(*) from notification n join user_account u on u.id = n.user_id
                where u.person_id = ? and n.type = 'JOIN_REQUEST'""", Integer.class, UUID.fromString(ayla)) > 0);
        aylaC.post("/api/v1/publications/join-requests/" + requestId + "/decision", Map.of("approve", true))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select person_id from publication_contributor where publication_id = ? and position = 3",
                UUID.class, UUID.fromString(pubId))).isEqualTo(UUID.fromString(cem));

        // PRIVATE work: no claims, and a duplicate DOI does not disclose its ids (the client offers "ask to join")
        aylaC.put("/api/v1/people/" + ayla + "/publications/" + pubId + "/visibility", Map.of("visibility", "PRIVATE"))
                .andExpect(status().isOk());
        Map<String, Object> dup = json(denizC.post("/api/v1/people/" + deniz + "/publications", Map.of("recordTypeCode", type,
                "data", article(doi, List.of(Map.of("name", "Yel" + n + ", Deniz", "personId", deniz))))).andExpect(status().isConflict()));
        assertThat(dup.get("code")).isEqualTo("duplicate_publication");
        assertThat(dup.get("existingId")).isNull();
        assertThat(dup.get("existingPublicId")).isNull();
        assertThat(dup.get("readable")).isEqualTo(false);
        denizC.post("/api/v1/people/" + deniz + "/publications/" + pubId + "/claim", Map.of("position", 3))
                .andExpect(status().isNotFound());
        denizC.post("/api/v1/people/" + deniz + "/publications/join-requests", Map.of("scheme", "doi", "value", doi))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PENDING"));
        // a contributor still sees the ids
        Map<String, Object> own = json(boraC.post("/api/v1/people/" + bora + "/publications", Map.of("recordTypeCode", type,
                "data", article(doi, List.of(Map.of("name", "Tan" + n + ", Bora", "personId", bora))))).andExpect(status().isConflict()));
        assertThat(own.get("existingId")).isEqualTo(pubId);

        // every claim is audited
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_event where entity_id = ? and action in
                ('publication.claim', 'publication.claim_requested', 'publication.join_approved', 'publication.join_requested')""",
                Integer.class, pubId)).isEqualTo(4);
    }

    // ------------------------------------------------------------------ M2

    @Test
    void scopedRoleManagersCannotEscalate() throws Exception {
        String dept = Fixtures.unit(admin, "core:department", faculty, "Bölüm " + n);
        admin.post("/api/v1/admin/access/roles", Map.of("code", "SEC_SCOPED_" + n.toUpperCase(),
                "name", Map.of("tr", "Kapsamlı yönetici", "en", "Scoped manager"),
                "permissions", List.of("access.roles.manage", "people.manage"))).andExpect(status().isCreated());
        admin.post("/api/v1/admin/access/roles", Map.of("code", "SEC_PEOPLE_" + n.toUpperCase(),
                "name", Map.of("tr", "Personel", "en", "People"), "permissions", List.of("people.manage")))
                .andExpect(status().isCreated());
        String mgr = person("Mert", "Yönetici" + n);
        String other = person("Okan", "Diğer" + n);
        String mgrEmail = "mgr." + n + "@example.edu";
        String otherEmail = "other." + n + "@example.edu";
        TestClient mgrC = account(mgr, mgrEmail);
        account(other, otherEmail);
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", userId(mgrEmail).toString(),
                "roleCode", "SEC_SCOPED_" + n.toUpperCase(), "scopeUnitId", faculty,
                "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "test")).andExpect(status().isCreated());
        mgrC.enableMfa();

        // more rights than the grantor holds on the scope → refused; institution-wide scope → refused
        Map<String, Object> grant = new HashMap<>(Map.of("userId", userId(otherEmail).toString(), "roleCode", "SISTEM_YONETICISI",
                "scopeUnitId", dept, "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "escalation"));
        mgrC.post("/api/v1/admin/access/assignments", grant).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role_grant_exceeds_own_rights"));
        grant.put("roleCode", "SEC_PEOPLE_" + n.toUpperCase());
        grant.remove("scopeUnitId");
        mgrC.post("/api/v1/admin/access/assignments", grant).andExpect(status().isForbidden());
        // within scope and within own rights → allowed
        grant.put("scopeUnitId", dept);
        mgrC.post("/api/v1/admin/access/assignments", grant).andExpect(status().isCreated());
        // institution-wide endpoints stay closed to a scoped grant
        mgrC.get("/api/v1/admin/users").andExpect(status().isForbidden());
        mgrC.post("/api/v1/admin/access/roles", Map.of("code", "SEC_X_" + n.toUpperCase(), "name", Map.of("tr", "X", "en", "X"),
                "permissions", List.of("people.manage"))).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ M3

    @Test
    @SuppressWarnings("unchecked")
    void childIdsAreBoundToThePersonInThePath() throws Exception {
        String a = person("Arda", "Bir" + n);
        String b = person("Berk", "İki" + n);
        Map<String, Object> bDetail = json(admin.get("/api/v1/admin/people/" + b));
        String bAffiliation = (String) ((List<Map<String, Object>>) bDetail.get("affiliations")).getFirst().get("id");
        admin.post("/api/v1/admin/people/" + a + "/affiliations/" + bAffiliation + "/end", Map.of("lastDay", LocalDate.now(java.time.ZoneOffset.UTC).toString()))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select end_date from affiliation where id = ?", LocalDate.class, UUID.fromString(bAffiliation)))
                .isNull();
    }

    // ------------------------------------------------------------------ M4 + M5

    @Test
    void sessionsEndOnPasswordChangeDisableAndMfaReset() throws Exception {
        String p = person("Selin", "Oturum" + n);
        String email = "session." + n + "@example.edu";
        TestClient first = account(p, email);
        TestClient second = new TestClient(mvc).login(email, "Akademik-Parola-99");
        first.post("/api/v1/auth/password/change", Map.of("currentPassword", "Akademik-Parola-99", "newPassword", "Yeni-Parola-2026!"))
                .andExpect(status().isNoContent());
        first.get("/api/v1/auth/me").andExpect(jsonPath("$.authenticated").value(true));
        second.get("/api/v1/auth/me").andExpect(jsonPath("$.authenticated").value(false));

        // MFA enrolment re-authenticates (wrong password refused) and notifies the user
        first.post("/api/v1/auth/mfa/setup", Map.of("password", "wrong-password")).andExpect(jsonPath("$.code").value("password_incorrect"));
        first.enableMfaWithPassword("Yeni-Parola-2026!");
        assertThat(jdbc.queryForObject("select count(*) from email_message where to_address = ? and template_code = 'identity.mfa_enabled'",
                Integer.class, email)).isEqualTo(1);

        // administrator MFA reset: sessions end, the user is told
        UUID uid = userId(email);
        admin.post("/api/v1/admin/users/" + uid + "/reset-mfa", Map.of("reason", "lost phone")).andExpect(status().isOk());
        first.get("/api/v1/auth/me").andExpect(jsonPath("$.authenticated").value(false));
        assertThat(jdbc.queryForObject("select count(*) from email_message where to_address = ? and template_code = 'identity.mfa_reset'",
                Integer.class, email)).isEqualTo(1);

        // disabling the account ends its sessions at once
        TestClient third = new TestClient(mvc).login(email, "Yeni-Parola-2026!");
        third.get("/api/v1/auth/me").andExpect(jsonPath("$.authenticated").value(true));
        Map<String, Object> view = json(admin.get("/api/v1/admin/users?q=" + email));
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) view.get("items")).getFirst();
        admin.put("/api/v1/admin/users/" + uid, Map.of("displayName", "Selin", "locale", "tr", "status", "DISABLED",
                "version", row.get("version"))).andExpect(status().isOk());
        third.get("/api/v1/auth/me").andExpect(jsonPath("$.authenticated").value(false));
        third.get("/api/v1/me/publications").andExpect(status().isUnauthorized());
    }

    @Test
    void privilegedMfaEnrolmentNeedsAnEnrolmentToken() throws Exception {
        String p = person("Pelin", "Yetkili" + n);
        String email = "priv." + n + "@example.edu";
        TestClient c = account(p, email);
        admin.post("/api/v1/admin/access/assignments", Map.of("userId", userId(email).toString(), "roleCode", "SISTEM_YONETICISI",
                "validFrom", LocalDate.now(java.time.ZoneOffset.UTC).toString(), "reason", "test")).andExpect(status().isCreated());
        // a stolen password alone cannot bind an authenticator to a privileged account
        c.post("/api/v1/auth/mfa/setup", Map.of("password", "Akademik-Parola-99")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("mfa_enrolment_token_required"));
        c.post("/api/v1/auth/mfa/setup", Map.of("password", "Akademik-Parola-99", "enrolmentToken", "guess"))
                .andExpect(jsonPath("$.code").value("mfa_enrolment_token_invalid"));
        // administrator-issued token (shown once) works
        String token = (String) json(admin.post("/api/v1/admin/users/" + userId(email) + "/mfa-enrolment-token", Map.of())
                .andExpect(status().isOk())).get("token");
        c.post("/api/v1/auth/mfa/setup", Map.of("password", "Akademik-Parola-99", "enrolmentToken", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.secret").isNotEmpty());
    }

    // ------------------------------------------------------------------ L2

    @Test
    void totpCodesCannotBeReplayed() throws Exception {
        String p = person("Rıza", "Tekrar" + n);
        String email = "replay." + n + "@example.edu";
        TestClient c = account(p, email);
        String secret = c.enableMfa();
        TestClient.nextTotpStep();
        String code = TestClient.totp(secret);
        TestClient login1 = new TestClient(mvc).login(email, "Akademik-Parola-99");
        login1.post("/api/v1/auth/mfa/verify", Map.of("code", code)).andExpect(jsonPath("$.status").value("AUTHENTICATED"));
        TestClient login2 = new TestClient(mvc).login(email, "Akademik-Parola-99");
        login2.post("/api/v1/auth/mfa/verify", Map.of("code", code)).andExpect(jsonPath("$.code").value("mfa_invalid"));
    }

    // ------------------------------------------------------------------ M6

    @Test
    void erasureDisablesTheAccountAndPurgesRedirects() throws Exception {
        String p = person("Eda", "Silinecek" + n);
        String email = "erase." + n + "@example.edu";
        account(p, email);
        Map<String, Object> detail = json(admin.get("/api/v1/admin/people/" + p));
        String oldSlug = (String) detail.get("slug");
        admin.put("/api/v1/admin/people/" + p, Map.of("version", detail.get("version"), "person",
                Map.of("givenName", "Eda", "familyName", "Yeniad" + n))).andExpect(status().isOk());
        Fixtures.await("slug redirect recorded", () -> jdbc.queryForObject(
                "select count(*) from url_redirect where from_path = ?", Integer.class, "/researchers/" + oldSlug) == 1);

        admin.post("/api/v1/admin/people/" + p + "/erase", Map.of("reason", "Talep: Eda Yeniad dilekçesi")).andExpect(status().isOk());
        Map<String, Object> user = jdbc.queryForMap("select status, email, deleted_at from user_account where person_id = ?",
                UUID.fromString(p));
        assertThat(user.get("status")).isEqualTo("DISABLED");
        assertThat((String) user.get("email")).doesNotContain("erase.");
        assertThat(user.get("deleted_at")).isNotNull();
        new TestClient(mvc).post("/api/v1/auth/login", Map.of("email", email, "password", "Akademik-Parola-99"))
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
        Fixtures.await("redirects to the erased profile purged", () -> jdbc.queryForObject(
                "select count(*) from url_redirect where from_path = ?", Integer.class, "/researchers/" + oldSlug) == 0);
        // the free-text reason is not stored in plain text
        assertThat(jdbc.queryForObject("select count(*) from audit_event where reason like '%dilekçesi%' or changes::text like '%dilekçesi%'",
                Integer.class)).isZero();
    }

    // ------------------------------------------------------------------ M7

    @Test
    @SuppressWarnings("unchecked")
    void privacyDefaultsAndRestrictedLookup() throws Exception {
        String otherFaculty = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Başka Fakülte " + n);
        String hidden = (String) Fixtures.person(admin, "Gizem", "Gizli" + n, otherFaculty, "core:professor", Map.of()).get("id");
        String shown = (String) Fixtures.person(admin, "Açık", "Profil" + n, otherFaculty, "core:professor",
                Map.of("publicProfile", true)).get("id");
        Map<String, Object> hiddenDetail = json(admin.get("/api/v1/admin/people/" + hidden));
        assertThat(hiddenDetail.get("publicProfile")).isEqualTo(false);
        new TestClient(mvc).get("/api/v1/public/researchers/" + hiddenDetail.get("slug")).andExpect(status().isNotFound());

        String me = person("Kaan", "Arayan" + n);
        String colleague = person("Lale", "Meslektaş" + n);
        TestClient meC = account(me, "lookup." + n + "@example.edu");
        String found = meC.get("/api/v1/people/lookup?q=" + n).andReturn().getResponse().getContentAsString();
        assertThat(found).contains(shown).contains(colleague).doesNotContain(hidden);
        // LIKE wildcards are literal
        assertThat(meC.get("/api/v1/people/lookup?q=%25%25").andReturn().getResponse().getContentAsString()).isEqualTo("[]");
        assertThat(json(admin.get("/api/v1/admin/people/" + shown)).get("visibility")).isNotNull();
        assertThat((Map<String, Object>) json(meC.get("/api/v1/me/cv")).get("visibility")).containsEntry("publicProfile", false);
    }

    // ------------------------------------------------------------------ L12, L13

    @Test
    void auditReadsAreAuditedAndOaiAnnouncesOnlyFormerlyPublicDeletions() throws Exception {
        admin.get("/api/v1/admin/audit?action=user.create").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'audit.read' and changes::text like '%user.create%'",
                Integer.class)).isPositive();

        String type = publicationType();
        String p = person("Oya", "Hasat" + n);
        String pub = (String) json(admin.post("/api/v1/people/" + p + "/publications", Map.of("recordTypeCode", type,
                "data", article("10.5555/oai-pub." + n, List.of(Map.of("name", "Hasat" + n + ", Oya", "personId", p))))))
                .get("publicId");
        Map<String, Object> privateWork = json(admin.post("/api/v1/people/" + p + "/publications", Map.of("recordTypeCode", type,
                "data", article("10.5555/oai-priv." + n, List.of(Map.of("name", "Hasat" + n + ", Oya", "personId", p))))));
        jdbc.update("update publication set visibility = 'PRIVATE', oai_exposed = false where id = ?",
                UUID.fromString((String) privateWork.get("id")));
        admin.delete("/api/v1/people/" + p + "/publications/" + privateWork.get("id")).andExpect(status().isNoContent());
        String pubId = jdbc.queryForObject("select id::text from publication where public_id = ?", String.class, pub);
        admin.delete("/api/v1/people/" + p + "/publications/" + pubId).andExpect(status().isNoContent());

        String xml = new TestClient(mvc).get("/api/v1/public/oai?verb=ListIdentifiers&metadataPrefix=oai_dc")
                .andReturn().getResponse().getContentAsString();
        assertThat(xml).doesNotContain((String) privateWork.get("publicId"));
        String getRecord = new TestClient(mvc).get("/api/v1/public/oai?verb=GetRecord&metadataPrefix=oai_dc&identifier="
                + oaiId(xml, pub)).andReturn().getResponse().getContentAsString();
        assertThat(getRecord).contains("status=\"deleted\"");
        String hiddenRecord = new TestClient(mvc).get("/api/v1/public/oai?verb=GetRecord&metadataPrefix=oai_dc&identifier="
                + oaiId(xml, (String) privateWork.get("publicId"))).andReturn().getResponse().getContentAsString();
        assertThat(hiddenRecord).contains("idDoesNotExist");
    }

    private static String oaiId(String anyXml, String publicId) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<identifier>(oai:[^:]+):publication/").matcher(anyXml);
        String prefix = m.find() ? m.group(1) : "oai:localhost";
        return prefix + ":publication/" + publicId;
    }

    // ------------------------------------------------------------------ U1

    @Test
    void duplicateUnitsAreRejected() throws Exception {
        String a = Fixtures.unit(admin, "core:department", faculty, "Kimya Bölümü");
        Map<String, Object> body = new HashMap<>();
        body.put("unitType", "core:department");
        body.put("parentId", faculty);
        body.put("unit", Map.of("name", Map.of("tr", "KİMYA  bölümü", "en", "Chemistry", "az", "Kimya"), "sortOrder", 0));
        admin.post("/api/v1/org/units", body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("duplicate_unit")).andExpect(jsonPath("$.existingId").value(a));
        String b = Fixtures.unit(admin, "core:department", faculty, "Fizik Bölümü");
        Map<String, Object> bView = json(admin.get("/api/v1/org/units/" + b));
        admin.put("/api/v1/org/units/" + b, Map.of("version", bView.get("version"), "unit",
                Map.of("name", Map.of("tr", "Kimya Bölümü", "en", "Chem", "az", "Kim"), "sortOrder", 0)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.existingId").value(a));
        // moving a same-named unit under the same parent is rejected too
        String elsewhere = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Diğer Fakülte " + n);
        String twin = Fixtures.unit(admin, "core:department", elsewhere, "Kimya Bölümü");
        admin.post("/api/v1/org/units/" + twin + "/move", Map.of("newParentId", faculty, "reason", "test"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("duplicate_unit"));
        // the database index backs the rule
        assertThat(jdbc.queryForObject("select count(*) from pg_indexes where indexname = 'ux_org_unit_parent_name'", Integer.class))
                .isEqualTo(1);
    }
}
