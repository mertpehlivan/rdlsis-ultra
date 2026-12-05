package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Issues;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * users + researcher_profiles (+ pending_users) → person, user_account, person_identifier,
 * affiliation, degree, admin_appointment, role_assignment, metric_observation.
 *
 * <p>Person id = rdl-sis users.id; {@code maw_external_ref} = "rdl:" + users.id — byte for byte
 * what rdl-sis sent to MAW ({@code ExternalHarvestService.externalRef(UUID)} = "rdl:" + UUID.toString(),
 * lower-case hyphenated, the same text PostgreSQL prints for a uuid).
 */
final class PeoplePhase {

    static final String PHASE = "people";
    private static final Set<String> LEADERSHIP = Set.of("ROLE_RECTOR", "ROLE_VICE_RECTOR", "ROLE_DEAN", "ROLE_DEPT_HEAD");
    private static final Pattern BCRYPT = Pattern.compile("^\\$2[aby]?\\$\\d{2}\\$[./A-Za-z0-9]{53}$");

    private final Ctx ctx;
    private final UnitMatcher units;
    private final Map<UUID, String> unitTypes = new HashMap<>();
    private Set<String> slugs;
    private Set<String> publicIds;
    private final Set<String> emails = new HashSet<>();
    /** scheme|value(lower) → owner person id. */
    private final Map<String, UUID> identifierOwner = new HashMap<>();

    PeoplePhase(Ctx ctx) {
        this.ctx = ctx;
        this.units = new UnitMatcher(ctx);
    }

    void run() throws SQLException {
        ctx.issues.phase(PHASE);
        for (Map<String, Object> r : Db.rows(ctx.target, "select id, unit_type from org_unit")) {
            unitTypes.put(Db.uuid(r.get("id")), (String) r.get("unit_type"));
        }
        slugs = new HashSet<>(Db.rows(ctx.target, "select slug from person where deleted_at is null")
                .stream().map(m -> (String) m.get("slug")).toList());
        publicIds = new HashSet<>(Db.rows(ctx.target, "select public_id from person").stream().map(m -> (String) m.get("public_id")).toList());
        for (Map<String, Object> r : Db.rows(ctx.target, "select person_id, scheme, lower(value) as v from person_identifier where deleted_at is null")) {
            identifierOwner.put(r.get("scheme") + "|" + r.get("v"), Db.uuid(r.get("person_id")));
        }
        // the map already knows our own slugs; free them so a re-run recomputes the same ones
        Map<String, Integer> education = new HashMap<>();
        Map<UUID, Map<String, Object>> users = ctx.src.usersById();
        Set<String> profileYoksis = new HashSet<>();
        for (Map<String, Object> u : users.values()) {
            UUID id = Db.uuid(u.get("id"));
            Map<String, Object> p = ctx.src.profile(id);
            if (p != null && Db.str(p.get("yoksis_id")) != null) {
                profileYoksis.add(Db.str(p.get("yoksis_id")));
            }
        }
        for (Map<String, Object> u : users.values()) {
            person(u);
        }
        for (Map<String, Object> pu : ctx.src.pendingUsers) {
            pending(pu, profileYoksis);
        }
        ctx.commitNow();
        for (Map<String, Object> u : users.values()) {
            account(u);
        }
        ctx.commitNow();
        for (Map<String, Object> u : users.values()) {
            UUID id = Db.uuid(u.get("id"));
            if (ctx.persons.contains(id)) {
                Map<String, Object> p = ctx.src.profile(id);
                affiliation(id, u, p);
                appointmentFromRole(id, u);
                identifiers(id, p);
                titlesAndDegrees(id, p);
                metrics(id, p);
            }
            systemRoles(id, u);
        }
        externalIdentifiers();
        personModuleEntries(education);
        ctx.commitNow();
    }

    // ------------------------------------------------------------------ person

    private void person(Map<String, Object> u) throws SQLException {
        UUID id = Db.uuid(u.get("id"));
        Map<String, Object> p = ctx.src.profile(id);
        String role = Db.str(u.get("role"));
        boolean researcher = p != null || "ROLE_RESEARCHER".equals(role) || LEADERSHIP.contains(role);
        if (!researcher) {
            ctx.issues.info("user", id, "role", "USER_WITHOUT_PERSON", role + " without researcher profile: account only");
            return;
        }
        String[] names = names(Db.str(u.get("first_name")), Db.str(u.get("last_name")), "user", id);
        if (names == null) {
            ctx.issues.unmappable("user", id, "first_name/last_name", "PERSON_NAME_MISSING", null);
            return;
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("given", names[0]);
        row.put("family", names[1]);
        String email = Db.str(u.get("email"));
        row.put("email", email == null ? null : email.toLowerCase(java.util.Locale.ROOT));
        row.put("status", Db.bool(u.get("is_active")) ? "ACTIVE" : "LEFT");
        if (!Db.bool(u.get("is_active"))) {
            ctx.issues.info("user", id, "is_active", "INACTIVE_USER_AS_LEFT", "person status LEFT, account DISABLED");
        }
        row.put("mawRef", "rdl:" + id);
        row.put("mawResearcherId", mawResearcherId(id));
        if (p != null) {
            profileFields(id, p, row);
        } else {
            row.put("publicProfile", true);
        }
        List<String> variants = new ArrayList<>(Text.nameVariants(names[0], names[1]));
        for (String alt : alternativeNames(p == null ? null : Db.str(p.get("alternative_names")))) {
            if (!variants.contains(alt) && !alt.equals(names[0] + " " + names[1])) {
                variants.add(alt);
            }
        }
        row.put("variants", variants);
        writePerson(id, row, p == null ? null : Db.str(p.get("slug")), p == null ? null : Db.instant(p.get("created_at")));
    }

    private void profileFields(UUID id, Map<String, Object> p, Map<String, Object> row) {
        Mapping.Lookup g = ctx.mapping.person("gender", Db.str(p.get("gender")));
        if (Db.str(p.get("gender")) != null && g.code() == null) {
            ctx.issues.unmappable("profile", id, "gender", "GENDER_UNKNOWN_VALUE", p.get("gender"));
        }
        row.put("gender", g.code());
        LocalDate birth = Db.date(p.get("birth_date"));
        row.put("birthYear", birth == null ? null : birth.getYear());
        if (birth != null) {
            ctx.issues.dropped("profile", id, "birth_date", "BIRTH_DATE_REDUCED_TO_YEAR", null);
        }
        row.put("biography", lt(Db.str(p.get("biography")), Db.str(p.get("biography_en"))));
        row.put("interests", lt(Db.str(p.get("research_areas")), Db.str(p.get("research_areas_en"))));
        row.put("lastUserEdit", p.get("last_user_edited_at") == null ? null : Db.instant(p.get("last_user_edited_at")).toString());
        Map<String, Object> vis = Json.map(Db.str(p.get("profile_visibility")));
        List<String> hidden = vis.entrySet().stream().filter(e -> Boolean.FALSE.equals(e.getValue())).map(Map.Entry::getKey).toList();
        row.put("publicProfile", vis.isEmpty() || hidden.size() < vis.size());
        if (!hidden.isEmpty()) {
            ctx.issues.warning("profile", id, "profile_visibility", "SECTION_VISIBILITY_NOT_MIGRATED", hidden,
                    "Ultra has per-record visibility, not per-section; sections hidden in rdl-sis are public in Ultra until reviewed");
        }
        for (String col : List.of("phone", "office_phone", "address", "website")) {
            if (Db.str(p.get(col)) != null) {
                ctx.issues.unmappable("profile", id, col, "NO_ULTRA_CONTACT_FIELD", p.get(col));
            }
        }
        if (Db.str(p.get("photo_url")) != null) {
            ctx.issues.unmappable("profile", id, "photo_url", "PHOTO_FILE_NOT_COPIED", p.get("photo_url"));
        }
        for (String col : List.of("academic_duties", "academic_duties_en", "administrative_duties", "administrative_duties_en",
                "education_info", "education_info_en")) {
            if (Db.str(p.get(col)) != null) {
                ctx.issues.unmappable("profile", id, col, "FREE_TEXT_NOT_STRUCTURED", p.get(col));
            }
        }
        if (Db.str(p.get("uak_temel_alan")) != null) {
            ctx.issues.dropped("profile", id, "uak_temel_alan", "K19_SCORING_FIELD", p.get("uak_temel_alan"));
        }
        for (String col : List.of("wos_yearly_stats", "scholar_yearly_stats", "rdl_yearly_stats", "wos_subject_categories",
                "crossref_citations", "mendeley_readers", "metrics_ext")) {
            if (p.get(col) != null && Db.str(p.get(col)) != null) {
                ctx.issues.dropped("profile", id, col, "DERIVED_FROM_MAW_IN_ULTRA", null);
            }
        }
    }

    private void pending(Map<String, Object> pu, Set<String> profileYoksis) throws SQLException {
        String oldId = String.valueOf(pu.get("id"));
        String yok = Db.str(pu.get("yok_id"));
        if (yok != null && profileYoksis.contains(yok)) {
            ctx.issues.info("pending_user", oldId, "yok_id", "PENDING_ALREADY_A_USER", "skipped: a user profile has the same YÖKSİS id");
            return;
        }
        String full = Db.str(pu.get("name"));
        if (full == null) {
            ctx.issues.unmappable("pending_user", oldId, "name", "PERSON_NAME_MISSING", null);
            return;
        }
        String[] names = names(full, null, "pending_user", oldId);
        UUID id = Text.nameUuid("pending_user", oldId);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("given", names[0]);
        row.put("family", names[1]);
        row.put("email", null);
        row.put("status", "ACTIVE");
        // never registered at MAW by rdl-sis (no UUID existed): new people get rdl:<person uuid>
        row.put("mawRef", "rdl:" + id);
        row.put("mawResearcherId", null);
        row.put("publicProfile", true);
        row.put("interests", lt(Db.str(pu.get("research_areas")), Db.str(pu.get("research_areas_en"))));
        row.put("variants", Text.nameVariants(names[0], names[1]));
        writePerson(id, row, null, Db.instant(pu.get("created_at")));
        ctx.map.put("pending_user_person", oldId, id, "");
        // affiliation, identifiers
        UUID unit = units.resolve(Db.str(pu.get("faculty")), Db.str(pu.get("department")), Db.str(pu.get("division")));
        String position = staffPosition(oldId, "pending_user", null, Db.str(pu.get("title")));
        writeAffiliation(id, unit, position, Db.date(pu.get("created_at")), "pending_user", oldId,
                pu.get("faculty") + " / " + pu.get("department") + " / " + pu.get("division"));
        addIdentifier(id, "orcid", Db.str(pu.get("orcid")), "SELF", "rdl-sis pending_users", "pending_user", oldId);
        addIdentifier(id, "scopus", Db.str(pu.get("scopus_id")), "SELF", "rdl-sis pending_users", "pending_user", oldId);
        addIdentifier(id, "yoksis", yok, "ADMIN", "rdl-sis pending_users", "pending_user", oldId);
        for (String col : List.of("academic_duties", "administrative_duties", "education_info", "keywords", "photo_url")) {
            if (Db.str(pu.get(col)) != null) {
                ctx.issues.unmappable("pending_user", oldId, col, "FREE_TEXT_NOT_STRUCTURED", pu.get(col));
            }
        }
    }

    private void writePerson(UUID id, Map<String, Object> row, String legacySlug, Instant created) throws SQLException {
        String given = (String) row.get("given");
        String family = (String) row.get("family");
        @SuppressWarnings("unchecked")
        List<String> variants = (List<String>) row.get("variants");
        String search = Text.fold(given + " " + family + " " + String.join(" ", variants));
        Instant createdAt = created == null ? ctx.now : created;
        ctx.sync(PHASE, "person", id.toString(), "person", row, id, new Ctx.Writer() {
            @Override
            public void insert(UUID pid) throws SQLException {
                String slug = UnitPhase.unique(Text.slugify(given + " " + family, 120), slugs);
                Db.update(ctx.target, """
                        insert into person (id, version, created_at, updated_at, public_id, slug, given_name, family_name, name_variants,
                          email, gender, birth_year, biography, research_interests, status, public_profile, maw_external_ref,
                          maw_researcher_id, last_user_edit_at, search_text)
                        values (?,0,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?,?,?,?)""",
                        pid, createdAt, ctx.now, UnitPhase.publicId(publicIds), slug, given, family,
                        Db.textArray(ctx.target, variants), row.get("email"), row.get("gender"),
                        row.get("birthYear") == null ? null : ((Integer) row.get("birthYear")).shortValue(),
                        row.get("biography") == null ? null : Json.write(row.get("biography")),
                        row.get("interests") == null ? null : Json.write(row.get("interests")),
                        row.get("status"), row.getOrDefault("publicProfile", true), row.get("mawRef"), row.get("mawResearcherId"),
                        row.get("lastUserEdit") == null ? null : Instant.parse((String) row.get("lastUserEdit")), search);
            }

            @Override
            public void update(UUID pid) throws SQLException {
                Db.update(ctx.target, """
                        update person set given_name = ?, family_name = ?, name_variants = ?, email = ?, gender = ?, birth_year = ?,
                          biography = ?::jsonb, research_interests = ?::jsonb, status = ?, public_profile = ?, maw_external_ref = ?,
                          maw_researcher_id = ?, last_user_edit_at = ?, search_text = ?, updated_at = ? where id = ?""",
                        given, family, Db.textArray(ctx.target, variants), row.get("email"), row.get("gender"),
                        row.get("birthYear") == null ? null : ((Integer) row.get("birthYear")).shortValue(),
                        row.get("biography") == null ? null : Json.write(row.get("biography")),
                        row.get("interests") == null ? null : Json.write(row.get("interests")),
                        row.get("status"), row.getOrDefault("publicProfile", true), row.get("mawRef"), row.get("mawResearcherId"),
                        row.get("lastUserEdit") == null ? null : Instant.parse((String) row.get("lastUserEdit")), search, ctx.now, pid);
            }
        });
        ctx.persons.add(id);
        ctx.personName.put(id, given + " " + family);
        ctx.personNames.put(id, new String[]{given, family});
        if (legacySlug != null) {
            ctx.legacySlugs.put(legacySlug, id);
        }
    }

    private String[] names(String first, String last, String entity, Object id) {
        String f = first == null ? null : first.strip();
        String l = last == null ? null : last.strip();
        if (Text.blank(f) && Text.blank(l)) {
            return null;
        }
        if (Text.blank(l) || Text.blank(f)) {
            String full = Text.blank(f) ? l : f;
            int sp = full.lastIndexOf(' ');
            if (sp <= 0) {
                ctx.issues.warning(entity, id, "name", "SINGLE_NAME", full, "used as both given and family name");
                return new String[]{full, full};
            }
            ctx.issues.warning(entity, id, "name", "NAME_SPLIT_HEURISTIC", full, "last word taken as family name; review");
            return new String[]{full.substring(0, sp).strip(), full.substring(sp + 1).strip()};
        }
        return new String[]{f, l};
    }

    private static List<String> alternativeNames(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        Object parsed = Json.parse(raw);
        if (parsed instanceof List<?> l) {
            l.forEach(x -> {
                if (x != null && !x.toString().isBlank()) {
                    out.add(x.toString().strip());
                }
            });
            return out;
        }
        // rdl-sis wrote "; " (ORCID import) and newline; CoAuthorService also split on ","
        String sep = raw.contains(";") || raw.contains("\n") ? "[;\n]" : ",(?![^,]*\\.$)";
        for (String s : raw.split(sep)) {
            if (!s.isBlank()) {
                out.add(s.strip());
            }
        }
        return out;
    }

    private Long mawResearcherId(UUID user) {
        Long best = null;
        for (Map<String, Object> h : ctx.src.by("external_harvest_requests", "user_id", user)) {
            if (h.get("external_researcher_id") != null) {
                best = ((Number) h.get("external_researcher_id")).longValue();
            }
        }
        return best;
    }

    private static Map<String, Object> lt(String tr, String en) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (!Text.blank(tr)) {
            m.put("tr", tr.strip());
        }
        if (!Text.blank(en)) {
            m.put("en", en.strip());
        }
        return m.isEmpty() ? null : m;
    }

    // ------------------------------------------------------------------ user account

    private void account(Map<String, Object> u) throws SQLException {
        UUID id = Db.uuid(u.get("id"));
        String email = Db.str(u.get("email"));
        if (email == null) {
            ctx.issues.unmappable("user", id, "email", "USER_EMAIL_MISSING", null);
            return;
        }
        String lower = email.toLowerCase(java.util.Locale.ROOT);
        if (!emails.add(lower)) {
            ctx.issues.unmappable("user", id, "email", "EMAIL_CASE_DUPLICATE", email);
            return;
        }
        String hash = Db.str(u.get("password_hash"));
        boolean active = Db.bool(u.get("is_active"));
        Instant setAt = Db.instant(u.get("password_set_at"));
        Instant invitedAt = Db.instant(u.get("password_setup_email_sent_at"));
        String status;
        String ultraHash = null;
        boolean compatible = hash != null && BCRYPT.matcher(hash).matches();
        if ("invite".equals(ctx.settings.passwords)) {
            status = active ? "INVITED" : "DISABLED";
        } else if (!compatible) {
            status = active ? "INVITED" : "DISABLED";
            if (hash != null) {
                ctx.issues.warning("user", id, "password_hash", "PASSWORD_HASH_INCOMPATIBLE", null, "user will be invited");
            }
        } else if (setAt == null && invitedAt != null) {
            // invitation sent but never completed: the stored hash is a random placeholder
            status = active ? "INVITED" : "DISABLED";
        } else {
            status = active ? "ACTIVE" : "DISABLED";
            ultraHash = "{bcrypt}" + hash;
        }
        if ("INVITED".equals(status)) {
            ctx.issues.info("user", id, null, "INVITATION_REQUIRED", "send the bulk invitation from Ultra's admin panel");
        }
        String[] n = ctx.personNames.get(id);
        String display = n != null ? n[0] + " " + n[1]
                : Text.blank(Db.str(u.get("first_name"))) && Text.blank(Db.str(u.get("last_name"))) ? lower
                : ((Db.str(u.get("first_name")) == null ? "" : Db.str(u.get("first_name"))) + " "
                + (Db.str(u.get("last_name")) == null ? "" : Db.str(u.get("last_name")))).strip();
        UUID person = ctx.persons.contains(id) ? id : null;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("email", lower);
        row.put("display", display);
        row.put("status", status);
        row.put("hash", ultraHash == null ? null : Text.sha256(ultraHash)); // checksum only, never the hash
        row.put("person", person == null ? null : person.toString());
        String hashFinal = ultraHash;
        ctx.sync(PHASE, "user", id.toString(), "user_account", row, id, new Ctx.Writer() {
            @Override
            public void insert(UUID uid) throws SQLException {
                Db.update(ctx.target, """
                        insert into user_account (id, version, created_at, updated_at, email, display_name, password_hash, status, locale,
                          person_id, mfa_enabled, password_changed_at) values (?,0,?,?,?,?,?,?,?,?,false,?)""",
                        uid, ctx.now, ctx.now, lower, display, hashFinal, status, ctx.settings.locale, person,
                        hashFinal == null ? null : setAt);
            }

            @Override
            public void update(UUID uid) throws SQLException {
                Db.update(ctx.target, """
                        update user_account set email = ?, display_name = ?, password_hash = ?, status = ?, person_id = ?, updated_at = ?
                        where id = ?""", lower, display, hashFinal, status, person, ctx.now, uid);
            }
        });
    }

    private void systemRoles(UUID id, Map<String, Object> u) throws SQLException {
        Map<String, Object> rule = ctx.mapping.role(Db.str(u.get("role")));
        if (rule == null) {
            ctx.issues.unmappable("user", id, "role", "ROLE_UNKNOWN", u.get("role"));
            return;
        }
        if (rule.get("role") instanceof String code && ctx.map.get("user", id.toString()) != null) {
            roleAssignment(Text.nameUuid("role_assignment", id + "|" + code), id, code, null, ctx.settings.migrationDate,
                    "MANUAL", null, "migrated from rdl-sis " + u.get("role"));
        }
    }

    private void roleAssignment(UUID rid, UUID user, String role, UUID scope, LocalDate from, String source, UUID sourceRef,
                                String reason) throws SQLException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("role", role);
        payload.put("scope", scope == null ? null : scope.toString());
        payload.put("from", from.toString());
        payload.put("source", source);
        ctx.sync(PHASE, "role_assignment", rid.toString(), "role_assignment", payload, rid, new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                Db.update(ctx.target, """
                        insert into role_assignment (id, version, created_at, updated_at, user_id, role_code, scope_unit_id, valid_from,
                          source, source_ref, reason) values (?,0,?,?,?,?,?,?,?,?,?)""",
                        id, ctx.now, ctx.now, user, role, scope, from, source, sourceRef, reason);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Db.update(ctx.target, "update role_assignment set role_code = ?, scope_unit_id = ?, valid_from = ?, updated_at = ? where id = ?",
                        role, scope, from, ctx.now, id);
            }
        });
    }

    // ------------------------------------------------------------------ affiliation / appointments

    private void affiliation(UUID id, Map<String, Object> u, Map<String, Object> p) throws SQLException {
        UUID unit = ctx.canonicalUnit(Db.uuid(u.get("unit_id")));
        String rawUnit = null;
        if (unit == null && p != null) {
            rawUnit = p.get("faculty") + " / " + p.get("department") + " / " + p.get("division");
            unit = units.resolve(Db.str(p.get("faculty")), Db.str(p.get("department")), Db.str(p.get("division")));
            if (unit != null) {
                ctx.issues.warning("profile", id, "faculty/department/division", "UNIT_MATCHED_BY_NAME", rawUnit,
                        "users.unit_id was empty; resolved from profile strings");
            }
        } else if (Db.uuid(u.get("unit_id")) != null && !Db.uuid(u.get("unit_id")).equals(unit)) {
            ctx.issues.info("user", id, "unit_id", "UNIT_REASSIGNED_TO_MERGED_UNIT", String.valueOf(unit));
        }
        String position = staffPosition(id.toString(), "profile", p == null ? null : Db.str(p.get("staff_title")),
                p == null ? null : Db.str(p.get("title")));
        LocalDate start = p == null ? null : Db.date(p.get("created_at"));
        writeAffiliation(id, unit, position, start, "user", id.toString(), rawUnit);
    }

    private String staffPosition(String oldId, String entity, String staffTitle, String title) {
        List<String> undecided = new ArrayList<>();
        boolean leftUnmapped = false;
        for (String raw : new String[]{staffTitle, title}) {
            if (Text.blank(raw)) {
                continue;
            }
            CodeMap.Decision d = ctx.codeMap.decision("staff_position", List.of(raw.strip()));
            if (d != null && d.code() != null && ctx.ref.exists("staff_position", d.code())) {
                ctx.codeMap.used(d);
                return d.code();
            }
            Mapping.Lookup l = ctx.mapping.person("staffPositions", raw);
            if (l.present() && l.code() == null) {
                // e.g. "Dr." says nothing about the position; try the next source (a gap only if nothing resolves)
                if (d != null && d.skip()) {
                    ctx.codeMap.used(d);
                    leftUnmapped = true;
                    ctx.codeMap.gap("staff_position", raw, "STAFF_POSITION_NO_ULTRA_CODE", true);
                } else {
                    undecided.add(raw);
                }
                continue;
            }
            if (l.code() != null) {
                if (!ctx.ref.exists("staff_position", l.code())) {
                    ctx.issues.unmappable(entity, oldId, "staff_title", "STAFF_POSITION_NOT_IN_ULTRA", l.code());
                    return null;
                }
                if (ctx.mapping.personList("approximateStaffPositions").contains(Text.key(raw))) {
                    ctx.issues.warning(entity, oldId, "staff_title", "APPROXIMATE_STAFF_POSITION", raw, "mapped to " + l.code());
                }
                return l.code();
            }
            String byLabel = ctx.ref.byLabel("staff_position", raw);
            if (byLabel != null) {
                return byLabel;
            }
            if (d != null && d.skip()) {
                ctx.codeMap.used(d);
                leftUnmapped = true;
                ctx.codeMap.gap("staff_position", raw, "STAFF_POSITION_NO_ULTRA_CODE", true);
            } else {
                undecided.add(raw);
            }
        }
        // one decision per person is enough: a value left unmapped on purpose settles the other one too
        for (String raw : undecided) {
            ctx.codeMap.gap("staff_position", raw, "STAFF_POSITION_NO_ULTRA_CODE", leftUnmapped);
        }
        if (!Text.blank(staffTitle) || !Text.blank(title)) {
            ctx.issues.unmappable(entity, oldId, "staff_title/title", "STAFF_POSITION_NO_ULTRA_CODE",
                    (staffTitle == null ? "" : staffTitle) + " | " + (title == null ? "" : title));
        }
        return null;
    }

    private void writeAffiliation(UUID person, UUID unit, String position, LocalDate start, String entity, String oldId,
                                  String rawUnit) throws SQLException {
        if (unit == null) {
            if (rawUnit != null && !rawUnit.replace("null", "").replace("/", "").isBlank()) {
                ctx.issues.unmappable(entity, oldId, "unit", "UNIT_UNRESOLVED", rawUnit);
            } else {
                ctx.issues.unmappable(entity, oldId, "unit", "NO_UNIT", null);
            }
            return;
        }
        ctx.primaryUnit.put(person, unit);
        if (position == null) {
            ctx.issues.unmappable(entity, oldId, "affiliation", "AFFILIATION_WITHOUT_STAFF_POSITION", unit.toString());
            return;
        }
        LocalDate s = start == null ? ctx.settings.migrationDate : start;
        ctx.issues.info(entity, oldId, "affiliation.start_date", "AFFILIATION_START_IS_RECORD_DATE", s.toString());
        Map<String, Object> payload = Map.of("unit", unit.toString(), "position", position, "start", s.toString());
        ctx.sync(PHASE, "affiliation", person.toString(), "affiliation", payload, Text.nameUuid("affiliation", person.toString()),
                new Ctx.Writer() {
                    @Override
                    public void insert(UUID id) throws SQLException {
                        Db.update(ctx.target, """
                                insert into affiliation (id, version, created_at, updated_at, person_id, unit_id, staff_position, is_primary,
                                  fte_percent, start_date) values (?,0,?,?,?,?,?,true,100,?)""", id, ctx.now, ctx.now, person, unit, position, s);
                    }

                    @Override
                    public void update(UUID id) throws SQLException {
                        Db.update(ctx.target, "update affiliation set unit_id = ?, staff_position = ?, start_date = ?, updated_at = ? where id = ?",
                                unit, position, s, ctx.now, id);
                    }
                });
    }

    private void appointmentFromRole(UUID person, Map<String, Object> u) throws SQLException {
        String role = Db.str(u.get("role"));
        if (!LEADERSHIP.contains(role)) {
            return;
        }
        Map<String, Object> rule = ctx.mapping.role(role);
        UUID unit = ctx.canonicalUnit(Db.uuid(u.get("unit_id")));
        String position = null;
        if (rule != null && rule.get("position") instanceof String pos) {
            position = pos;
            if (unit == null || !"core:rectorate".equals(unitTypes.get(unit))) {
                unit = unitTypes.entrySet().stream().filter(e -> "core:rectorate".equals(e.getValue())).map(Map.Entry::getKey)
                        .filter(x -> x.equals(ctx.canonicalUnit(x))).findFirst().orElse(unit);
            }
        } else if (rule != null && rule.get("positionByUnitType") instanceof Map<?, ?> byType && unit != null) {
            Object v = byType.get(unitTypes.get(unit));
            position = v == null ? null : v.toString();
        }
        if (unit == null || position == null) {
            ctx.issues.unmappable("user", person, "role", "ROLE_UNIT_MISMATCH",
                    role + " @ " + (unit == null ? "no unit" : unitTypes.get(unit)));
            return;
        }
        LocalDate start = ctx.src.profile(person) == null ? null : Db.date(ctx.src.profile(person).get("created_at"));
        writeAppointment(person, position, unit, start == null ? ctx.settings.migrationDate : start, null,
                "role:" + person, "user", person.toString());
    }

    private void writeAppointment(UUID person, String position, UUID unit, LocalDate start, LocalDate end, String key,
                                  String entity, String oldId) throws SQLException {
        if (!ctx.ref.exists("admin_position", position)) {
            ctx.issues.unmappable(entity, oldId, "position", "ADMIN_POSITION_NOT_IN_ULTRA", position);
            return;
        }
        UUID aid = Text.nameUuid("admin_appointment", key);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("position", position);
        payload.put("unit", unit.toString());
        payload.put("start", start.toString());
        payload.put("end", end == null ? null : end.toString());
        ctx.sync(PHASE, "admin_appointment", key, "admin_appointment", payload, aid, new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                Db.update(ctx.target, """
                        insert into admin_appointment (id, version, created_at, updated_at, person_id, position_code, unit_id, start_date,
                          end_date, acting) values (?,0,?,?,?,?,?,?,?,false)""", id, ctx.now, ctx.now, person, position, unit, start, end);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Db.update(ctx.target, "update admin_appointment set position_code = ?, unit_id = ?, start_date = ?, end_date = ?, updated_at = ? where id = ?",
                        position, unit, start, end, ctx.now, id);
            }
        });
        // derived role (Ultra PeopleService.grantFromAppointment): only for running appointments of people with an account
        boolean running = end == null || !end.isBefore(LocalDate.now());
        if (running && ctx.map.get("user", person.toString()) != null) {
            Object roleCode = ctx.ref.meta("admin_position", position).get("role");
            List<Object> unitTypesAllowed = Json.list(ctx.ref.meta("admin_position", position).get("unitTypes"));
            if (roleCode != null) {
                UUID scope = unitTypesAllowed.contains("core:rectorate") ? null : unit;
                roleAssignment(Text.nameUuid("role_assignment", key), person, roleCode.toString(), scope, start, "APPOINTMENT", aid,
                        "Görev: " + position);
            }
        }
    }

    // ------------------------------------------------------------------ identifiers

    private void identifiers(UUID person, Map<String, Object> p) throws SQLException {
        if (p == null) {
            return;
        }
        addIdentifier(person, "orcid", Db.str(p.get("orcid")), "SELF", "rdl-sis profile", "profile", person.toString());
        addIdentifier(person, "scopus", Db.str(p.get("scopus_id")), "SELF", "rdl-sis profile", "profile", person.toString());
        addIdentifier(person, "wos_researcher_id", Db.str(p.get("publons_id")), "SELF", "rdl-sis profile", "profile", person.toString());
        addIdentifier(person, "google_scholar", Db.str(p.get("google_scholar_id")), "SELF", "rdl-sis profile", "profile", person.toString());
        addIdentifier(person, "yoksis", Db.str(p.get("yoksis_id")), "ADMIN", "rdl-sis profile", "profile", person.toString());
    }

    private void externalIdentifiers() throws SQLException {
        for (Map<String, Object> e : ctx.src.externalIdentifiers) {
            String ownerType = Db.str(e.get("owner_type"));
            String scheme = Db.str(e.get("scheme"));
            String oldId = String.valueOf(e.get("id"));
            UUID person = null;
            if ("USER".equals(ownerType)) {
                person = Db.uuid(e.get("owner_id"));
            } else if ("PENDING_USER".equals(ownerType)) {
                person = ctx.map.newId("pending_user_person", Db.str(e.get("owner_id")));
            } else if ("UNIT".equals(ownerType)) {
                if ("YOKSIS_UNIT".equals(scheme) && Db.str(e.get("value_plain")) != null) {
                    UUID unit = ctx.canonicalUnit(Db.uuid(e.get("owner_id")));
                    if (unit != null) {
                        Db.update(ctx.target, "update org_unit set yoksis_id = ? where id = ? and yoksis_id is null and not exists "
                                + "(select 1 from org_unit o where o.yoksis_id = ? and o.deleted_at is null)",
                                Db.str(e.get("value_plain")), unit, Db.str(e.get("value_plain")));
                        ctx.count(PHASE, "unit.yoksis_id");
                        continue;
                    }
                }
                ctx.issues.unmappable("external_identifier", oldId, scheme, "UNIT_IDENTIFIER_UNSUPPORTED", e.get("value_plain"));
                continue;
            }
            if (person == null || !ctx.persons.contains(person)) {
                ctx.issues.unmappable("external_identifier", oldId, scheme, "OWNER_NOT_MIGRATED", e.get("owner_id"));
                continue;
            }
            String ultra = switch (scheme == null ? "" : scheme) {
                case "ORCID" -> "orcid";
                case "YOKSIS_RESEARCHER", "YOKSIS_AUTHOR" -> "yoksis";
                case "SCOPUS" -> "scopus";
                case "ROR" -> null;
                default -> null;
            };
            if (ultra == null) {
                if ("NATIONAL_ID".equals(scheme)) {
                    // encrypted in rdl-sis (value_enc); Ultra stores TC no. encrypted + HMAC in its own crypto — not copied
                    ctx.issues.unmappable("external_identifier", oldId, scheme, "NATIONAL_ID_NOT_MIGRATED", null);
                } else {
                    ctx.issues.unmappable("external_identifier", oldId, scheme, "IDENTIFIER_SCHEME_NOT_IN_ULTRA", e.get("value_plain"));
                }
                continue;
            }
            addIdentifier(person, ultra, Db.str(e.get("value_plain")), "ADMIN",
                    "rdl-sis " + (Db.str(e.get("connector")) == null ? "import" : Db.str(e.get("connector"))), "external_identifier", oldId);
        }
    }

    private void addIdentifier(UUID person, String scheme, String raw, String verification, String source, String entity,
                               String oldId) throws SQLException {
        if (Text.blank(raw)) {
            return;
        }
        String value = normalizeIdentifier(scheme, raw);
        String pattern = (String) ctx.ref.meta("identifier_scheme", scheme).get("pattern");
        if (!ctx.ref.exists("identifier_scheme", scheme)) {
            ctx.issues.unmappable(entity, oldId, scheme, "IDENTIFIER_SCHEME_NOT_IN_ULTRA", raw);
            return;
        }
        if (value == null || pattern != null && !Pattern.compile(pattern).matcher(value).matches()
                || "orcid".equals(scheme) && !Text.isValidOrcid(value)) {
            ctx.issues.unmappable(entity, oldId, scheme, "orcid".equals(scheme) ? "ORCID_INVALID_OR_CHECKSUM" : "IDENTIFIER_FORMAT",
                    raw);
            return;
        }
        String k = scheme + "|" + value.toLowerCase(java.util.Locale.ROOT);
        UUID owner = identifierOwner.get(k);
        if (owner != null && !owner.equals(person)) {
            ctx.issues.add(entity, oldId, scheme, "IDENTIFIER_TAKEN", Issues.Severity.CONFLICT, value,
                    "already belongs to person " + owner + "; not duplicated (Ultra enforces one owner per identifier)");
            return;
        }
        identifierOwner.put(k, person);
        UUID iid = Text.nameUuid("person_identifier", person + "|" + k);
        Map<String, Object> payload = Map.of("scheme", scheme, "value", value, "verification", verification);
        ctx.sync(PHASE, "person_identifier", person + "|" + k, "person_identifier", payload, iid, new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                Db.update(ctx.target, """
                        insert into person_identifier (id, version, created_at, updated_at, person_id, scheme, value, verification, source)
                        values (?,0,?,?,?,?,?,?,?)""", id, ctx.now, ctx.now, person, scheme, value, verification, source);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Db.update(ctx.target, "update person_identifier set value = ?, verification = ?, updated_at = ? where id = ?",
                        value, verification, ctx.now, id);
            }
        });
    }

    static String normalizeIdentifier(String scheme, String raw) {
        String v = raw.strip();
        switch (scheme) {
            case "orcid" -> v = Text.normalizeOrcid(v);
            case "scopus" -> v = v.replaceFirst("(?i)^.*authorId=", "").replaceAll("\\D.*$", "");
            case "google_scholar" -> {
                Matcher m = Pattern.compile("[?&]user=([A-Za-z0-9_-]{12})").matcher(v);
                if (m.find()) {
                    v = m.group(1);
                }
            }
            case "wos_researcher_id" -> v = v.toUpperCase(java.util.Locale.ROOT)
                    .replaceFirst("^HTTPS?://.*/RECORD/", "").replaceFirst("/$", "");
            default -> {
            }
        }
        return v.isBlank() ? null : v;
    }

    // ------------------------------------------------------------------ titles / degrees

    private void titlesAndDegrees(UUID person, Map<String, Object> p) {
        if (p == null) {
            return;
        }
        String title = Db.str(p.get("title"));
        if (title != null) {
            Mapping.Lookup t = ctx.mapping.person("academicTitles", title);
            if (t.code() != null) {
                // academic_title_award.conferred_on is NOT NULL; rdl-sis never stored the date
                ctx.issues.unmappable("profile", person, "title", "TITLE_CONFERRED_DATE_UNKNOWN", title);
            }
        }
        boolean doctor = title != null && ctx.mapping.personList("doctorateTitles").contains(Text.key(title));
        LocalDate doctorate = Db.date(p.get("doctorate_date"));
        if (doctor || doctorate != null) {
            boolean fromEducation = ctx.src.by("form_entries", "user_id", person).stream()
                    .anyMatch(fe -> "education".equals(fe.get("category"))
                    && "core:doctorate".equals(ctx.mapping.person("degreeLevels",
                    Values.text(Json.cast(fe.get("data")).get("degree"), "tr")).code()));
            if (!fromEducation) {
                ctx.issues.unmappable("profile", person, "doctorate", "DEGREE_INSTITUTION_UNKNOWN",
                        (doctorate == null ? "" : doctorate.toString()) + " " + (title == null ? "" : title));
            }
        }
    }

    // ------------------------------------------------------------------ person-module form entries

    private void personModuleEntries(Map<String, Integer> unused) throws SQLException {
        for (Map<String, Object> fe : ctx.src.formEntries) {
            String cat = Db.str(fe.get("category"));
            Map<String, Object> rule = ctx.mapping.category(cat);
            if (rule == null || !(rule.get("kind") instanceof String kind) || !kind.startsWith("person:")) {
                continue;
            }
            UUID person = Db.uuid(fe.get("user_id"));
            String oldId = String.valueOf(fe.get("id"));
            Map<String, Object> d = Json.cast(fe.get("data"));
            if (!ctx.persons.contains(person)) {
                ctx.issues.unmappable("form_entry", oldId, cat, "OWNER_NOT_MIGRATED", null);
                continue;
            }
            switch (kind) {
                case "person:degree" -> degree(person, oldId, d);
                case "person:affiliation" -> pastAffiliation(person, oldId, d);
                case "person:appointment" -> pastAppointment(person, oldId, d);
                default -> ctx.issues.unmappable("form_entry", oldId, cat, "UNKNOWN_PERSON_KIND", kind);
            }
            ctx.claimOutcome.put(oldId, "PERSON_MODULE");
        }
    }

    private void degree(UUID person, String oldId, Map<String, Object> d) throws SQLException {
        String levelRaw = Values.text(d.get("degree"), "tr");
        String level = levelRaw == null ? null : ctx.mapping.person("degreeLevels", levelRaw).code();
        if (level == null && levelRaw != null) {
            level = Values.code(ctx, "degree_level", d.get("degree"));
        }
        String institution = Values.text(d.get("institution"), ctx.settings.locale);
        if (level == null || institution == null || !ctx.ref.exists("degree_level", level)) {
            ctx.issues.unmappable("form_entry", oldId, "education", level == null ? "DEGREE_LEVEL_UNKNOWN" : "DEGREE_INSTITUTION_UNKNOWN",
                    d);
            return;
        }
        String field = Values.text(d.get("field_of_study") != null ? d.get("field_of_study") : d.get("department"), ctx.settings.locale);
        String country = d.get("country") == null ? null : Values.code(ctx, "country", d.get("country"));
        if (d.get("country") != null && country == null) {
            ctx.issues.unmappable("form_entry", oldId, "country", "COUNTRY_UNKNOWN", d.get("country"));
        }
        Integer year = Values.year(d.get("end_date"));
        if (year == null) {
            year = Values.year(d.get("year"));
        }
        String thesis = Values.text(d.get("thesis_title"), ctx.settings.locale);
        for (String k : d.keySet()) {
            if (!Set.of("degree", "institution", "field_of_study", "department", "country", "end_date", "year", "thesis_title",
                    "start_date", "faculty").contains(k) && !Values.isEmpty(d.get(k))) {
                ctx.issues.unmappable("form_entry", oldId, k, "UNMAPPED_FIELD", d.get(k));
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("level", level);
        payload.put("institution", Text.trimTo(institution, 300));
        payload.put("field", Text.trimTo(field, 300));
        payload.put("country", country);
        payload.put("year", year);
        payload.put("thesis", Text.trimTo(thesis, 1000));
        String lvl = level;
        Integer yr = year;
        UUID id = UUID.fromString(oldId);
        ctx.sync(PHASE, "degree", oldId, "degree", payload, id, new Ctx.Writer() {
            @Override
            public void insert(UUID did) throws SQLException {
                Db.update(ctx.target, """
                        insert into degree (id, version, created_at, updated_at, person_id, level_code, field, institution_name, country_code,
                          year, thesis_title) values (?,0,?,?,?,?,?,?,?,?,?)""", did, ctx.now, ctx.now, person, lvl,
                        payload.get("field"), payload.get("institution"), country, yr == null ? null : yr.shortValue(), payload.get("thesis"));
            }

            @Override
            public void update(UUID did) throws SQLException {
                Db.update(ctx.target, """
                        update degree set level_code = ?, field = ?, institution_name = ?, country_code = ?, year = ?, thesis_title = ?, updated_at = ?
                        where id = ?""", lvl, payload.get("field"), payload.get("institution"), country,
                        yr == null ? null : yr.shortValue(), payload.get("thesis"), ctx.now, did);
            }
        });
    }

    private void pastAffiliation(UUID person, String oldId, Map<String, Object> d) throws SQLException {
        UUID unit = units.resolve(Values.text(d.get("faculty"), "tr"), Values.text(d.get("department"), "tr"), null);
        String position = ctx.mapping.person("staffPositions", Values.text(d.get("appointment"), "tr")).code();
        if (position == null) {
            position = Values.code(ctx, "staff_position", d.get("appointment"));
        }
        LocalDate start = parseDay(Values.date(d.get("begin_date")));
        if (unit == null || position == null || start == null) {
            ctx.issues.unmappable("form_entry", oldId, "academic_appointments",
                    unit == null ? "EMPLOYMENT_OUTSIDE_INSTITUTION_OR_UNIT_UNRESOLVED" : position == null ? "STAFF_POSITION_NO_ULTRA_CODE"
                            : "START_DATE_MISSING", d);
            return;
        }
        LocalDate end = parseDay(Values.date(d.get("end_date")));
        if (end == null && unit.equals(ctx.primaryUnit.get(person))) {
            ctx.issues.info("form_entry", oldId, "academic_appointments", "SAME_AS_CURRENT_AFFILIATION", "covered by the profile affiliation");
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("unit", unit.toString());
        payload.put("position", position);
        payload.put("start", start.toString());
        payload.put("end", end == null ? null : end.toString());
        String pos = position;
        UUID u = unit;
        ctx.sync(PHASE, "affiliation_history", oldId, "affiliation", payload, UUID.fromString(oldId), new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                Db.update(ctx.target, """
                        insert into affiliation (id, version, created_at, updated_at, person_id, unit_id, staff_position, is_primary,
                          fte_percent, start_date, end_date) values (?,0,?,?,?,?,?,false,100,?,?)""", id, ctx.now, ctx.now, person, u, pos,
                        start, end != null && end.isBefore(start) ? start : end);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Db.update(ctx.target, "update affiliation set unit_id = ?, staff_position = ?, start_date = ?, end_date = ?, updated_at = ? where id = ?",
                        u, pos, start, end != null && end.isBefore(start) ? start : end, ctx.now, id);
            }
        });
    }

    private void pastAppointment(UUID person, String oldId, Map<String, Object> d) throws SQLException {
        String posRaw = Values.text(d.get("position"), "tr");
        String position = posRaw == null ? null : ctx.mapping.person("adminPositions", posRaw).code();
        if (position == null) {
            position = Values.code(ctx, "admin_position", d.get("position"));
        }
        UUID unit = units.resolve(Values.text(d.get("faculty"), "tr"), Values.text(d.get("department"), "tr"), null);
        LocalDate start = parseDay(Values.date(d.get("begin_date")));
        if (position == null || unit == null || start == null) {
            ctx.issues.unmappable("form_entry", oldId, "admin_experience",
                    position == null ? "ADMIN_POSITION_UNKNOWN" : unit == null ? "EMPLOYMENT_OUTSIDE_INSTITUTION_OR_UNIT_UNRESOLVED"
                            : "START_DATE_MISSING", d);
            return;
        }
        LocalDate end = parseDay(Values.date(d.get("end_date")));
        writeAppointment(person, position, unit, start, end != null && end.isBefore(start) ? start : end, "fe:" + oldId,
                "form_entry", oldId);
    }

    private static LocalDate parseDay(String d) {
        if (d == null) {
            return null;
        }
        if (d.length() == 4) {
            return LocalDate.of(Integer.parseInt(d), 1, 1);
        }
        if (d.length() == 7) {
            return LocalDate.parse(d + "-01");
        }
        return LocalDate.parse(d);
    }

    // ------------------------------------------------------------------ metrics

    private void metrics(UUID person, Map<String, Object> p) throws SQLException {
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> s : ctx.src.by("researcher_metric_snapshots", "user_id", person)) {
            String source = "RDL".equals(Db.str(s.get("source"))) ? "OPENALEX" : Db.str(s.get("source"));
            Instant at = Db.instant(s.get("snapshot_at"));
            metric(person, source, "h_index", s.get("h_index"), at, seen);
            metric(person, source, "citations_total", s.get("citations"), at, seen);
            metric(person, source, "works_count", s.get("documents"), at, seen);
            metric(person, source, "i10", s.get("i10_index"), at, seen);
        }
        if (p == null) {
            return;
        }
        Instant fallback = Db.instant(p.get("updated_at"));
        String[][] cols = {{"WOS", "wos"}, {"SCOPUS", "scopus"}, {"SCHOLAR", "scholar"}, {"OPENALEX", "rdl"}};
        for (String[] c : cols) {
            Instant at = Db.instant(p.get(c[1] + "_last_updated"));
            Instant when = at != null ? at : fallback;
            if (when == null) {
                continue;
            }
            metric(person, c[0], "h_index", p.get(c[1] + "_h_index"), when, seen);
            metric(person, c[0], "citations_total", p.get(c[1] + "_citations"), when, seen);
            metric(person, c[0], "works_count", p.get(c[1] + "_documents"), when, seen);
            metric(person, c[0], "i10", p.get(c[1] + "_i10_index"), when, seen);
        }
    }

    private void metric(UUID person, String source, String metric, Object value, Instant at, Set<String> seen)
            throws SQLException {
        if (value == null || at == null) {
            return;
        }
        String key = person + "|" + source + "|" + metric + "|" + at;
        if (!seen.add(key)) {
            return;
        }
        java.math.BigDecimal v = new java.math.BigDecimal(value.toString());
        Map<String, Object> payload = Map.of("v", v.toPlainString());
        ctx.sync(PHASE, "metric_observation", key, "metric_observation", payload, Text.nameUuid("metric", key), new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                Db.update(ctx.target, """
                        insert into metric_observation (id, person_id, source, metric, value, computed, observed_at, source_date)
                        values (?,?,?,?,?,false,?,?)""", id, person, source, metric, v, at, at);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Db.update(ctx.target, "update metric_observation set value = ? where id = ?", v, id);
            }
        });
    }
}
