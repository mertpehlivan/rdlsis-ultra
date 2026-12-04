package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Non-publication form entries → cv_record (+ record_participant), via the katalog §3 mapping.
 * Projects sharing a grant number and IP records sharing a registration number are one shared
 * record with several participants (Ultra's own duplicate rule); the three rdl-sis project
 * categories therefore collapse into one project (audit D3). Out-of-scope and person-module
 * categories are reported here as well, so every form entry has an outcome.
 */
final class RecordPhase {

    static final String PHASE = "records";
    private final Ctx ctx;
    private final FormMapper mapper;
    private Map<String, Integer> schemaVersions;
    private java.util.Set<String> publicIds;

    RecordPhase(Ctx ctx) {
        this.ctx = ctx;
        this.mapper = new FormMapper(ctx);
    }

    static Map<String, Integer> schemaVersions(Ctx ctx) throws SQLException {
        Map<String, Integer> m = new HashMap<>();
        for (Map<String, Object> r : Db.rows(ctx.target, """
                select f.record_type_code, f.schema_version from form_definition f join record_type t on t.code = f.record_type_code
                where f.status = 'PUBLISHED' and f.deleted_at is null and t.deleted_at is null and t.active""")) {
            m.put((String) r.get("record_type_code"), ((Number) r.get("schema_version")).intValue());
        }
        return m;
    }

    record Item(String id, UUID owner, String category, FormMapper.Result result, Map<String, Object> raw, boolean visible,
                Instant created) {
    }

    void run() throws SQLException {
        ctx.issues.phase(PHASE);
        schemaVersions = schemaVersions(ctx);
        publicIds = new java.util.HashSet<>(Db.rows(ctx.target, "select public_id from cv_record").stream()
                .map(m -> (String) m.get("public_id")).toList());
        Map<String, List<Item>> groups = new LinkedHashMap<>();
        for (Map<String, Object> fe : ctx.src.formEntries) {
            String cat = Db.str(fe.get("category"));
            String id = String.valueOf(fe.get("id"));
            Map<String, Object> rule = ctx.mapping.category(cat);
            if (rule == null) {
                ctx.issues.unmappable("form_entry", id, "category", "CATEGORY_UNKNOWN", cat);
                ctx.claimOutcome.put(id, "UNMAPPABLE");
                continue;
            }
            String kind = String.valueOf(rule.get("kind"));
            switch (kind) {
                case "publication" -> {
                    continue;
                }
                case "out_of_scope" -> {
                    ctx.issues.dropped("form_entry", id, "category", String.valueOf(rule.get("reason")), cat);
                    ctx.claimOutcome.put(id, "OUT_OF_SCOPE");
                    continue;
                }
                case "unmapped" -> {
                    ctx.issues.unmappable("form_entry", id, cat, String.valueOf(rule.get("reason")), fe.get("data"));
                    ctx.claimOutcome.put(id, "UNMAPPABLE");
                    continue;
                }
                default -> {
                    if (kind.startsWith("person:")) {
                        continue; // PeoplePhase
                    }
                }
            }
            UUID owner = Db.uuid(fe.get("user_id"));
            if (!ctx.persons.contains(owner)) {
                ctx.issues.unmappable("form_entry", id, "user_id", "OWNER_NOT_MIGRATED", owner);
                ctx.claimOutcome.put(id, "UNMAPPABLE");
                continue;
            }
            Map<String, Object> data = Json.cast(fe.get("data"));
            FormMapper.Result r = mapper.map(cat, rule, data, id, owner);
            if (r == null) {
                ctx.claimOutcome.put(id, "UNMAPPABLE");
                continue;
            }
            Item item = new Item(id, owner, cat, r, data, fe.get("is_visible") == null || Db.bool(fe.get("is_visible")),
                    Db.instant(fe.get("created_at")));
            String coreKind = r.form().coreKind();
            String shareKey = null;
            if ("PROJECT".equals(coreKind) && r.data().get("grant_number") instanceof String g && !g.isBlank()) {
                shareKey = "PROJECT|" + g.strip().toLowerCase(Locale.ROOT);
            } else if ("INTELLECTUAL_PROPERTY".equals(coreKind) && r.data().get("registration_number") instanceof String n
                    && !n.isBlank()) {
                shareKey = "IP|" + n.strip().toLowerCase(Locale.ROOT);
            }
            groups.computeIfAbsent(shareKey == null ? "fe:" + id : shareKey, k -> new ArrayList<>()).add(item);
        }
        for (Map.Entry<String, List<Item>> g : groups.entrySet()) {
            write(g.getKey(), g.getValue());
        }
        ctx.commitNow();
    }

    @SuppressWarnings("unchecked")
    private void write(String key, List<Item> group) throws SQLException {
        Item primary = group.stream().max(java.util.Comparator.comparing((Item i) -> i.result().data().size())
                .thenComparing(i -> i.id())).orElseThrow();
        String type = primary.result().recordType();
        String coreKind = primary.result().form().coreKind();
        Integer schema = schemaVersions.get(type);
        if (schema == null) {
            for (Item i : group) {
                ctx.issues.unmappable("form_entry", i.id(), "category", "RECORD_TYPE_NOT_INSTALLED_IN_ULTRA", type);
                ctx.claimOutcome.put(i.id(), "UNMAPPABLE");
            }
            return;
        }
        String participantsField = switch (coreKind) {
            case "PROJECT" -> "participants";
            case "INTELLECTUAL_PROPERTY" -> "inventors";
            case "AWARD" -> "recipients";
            default -> null;
        };
        List<FormMapper.Contributor> participants = new ArrayList<>();
        Map<String, Object> data = new LinkedHashMap<>(primary.result().data());
        if (participantsField != null && primary.result().form().field(participantsField) != null) {
            Object raw = firstNonEmpty(primary.raw(), "authors", "inventors", "participants", "recipients");
            participants = mapper.contributors(raw, primary.owner(), null, primary.id(), null);
            for (Item i : group) {
                if (participants.stream().noneMatch(c -> i.owner().equals(c.personId()))) {
                    int idx = mapper.nameMatch(participants, i.owner());
                    if (idx >= 0) {
                        FormMapper.Contributor c = participants.get(idx);
                        participants.set(idx, new FormMapper.Contributor(c.name(), i.owner(), c.orcid(), c.corresponding(), c.role()));
                    } else {
                        participants.add(new FormMapper.Contributor(ctx.personName.getOrDefault(i.owner(), "—"), i.owner(), null, false, null));
                    }
                }
            }
            data.put(participantsField, FormMapper.asFormContributors(participants));
        } else {
            participants.add(new FormMapper.Contributor(ctx.personName.getOrDefault(primary.owner(), "—"), primary.owner(), null, false, null));
            if (group.size() > 1) {
                ctx.issues.warning("cv_record", key, null, "SHARED_RECORD_SINGLE_OWNER_KIND", group.size(), "first owner kept");
            }
        }
        if (group.size() > 1) {
            ctx.issues.info("cv_record", key, null, "SHARED_RECORD_MERGED", group.size() + " entries (" +
                    String.join(",", group.stream().map(Item::category).distinct().toList()) + ") → 1 record");
        }
        FormMapper.Result v = mapper.validate(new FormMapper.Result(type, primary.result().form(), data, null, List.of(), null),
                primary.id(), primary.raw());
        Map<String, Object> core = v.split().core();
        Map<String, Object> extra = v.split().extra();
        Map<String, Object> cols = columns(coreKind, core);
        String visibility = group.stream().anyMatch(Item::visible) ? "PUBLIC" : "PRIVATE";
        Instant created = group.stream().map(Item::created).filter(Objects::nonNull).min(Instant::compareTo).orElse(ctx.now);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("cols", cols);
        payload.put("extra", extra);
        payload.put("participants", FormMapper.asFormContributors(participants));
        payload.put("visibility", visibility);
        List<FormMapper.Contributor> parts = participants;
        // keep the form entry id as record id when the record is not shared
        UUID preferred = group.size() == 1 ? UUID.fromString(primary.id()) : null;
        ctx.sync(PHASE, "cv_record", key, "cv_record", payload, preferred, new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                Db.update(ctx.target, "insert into cv_record (id, version, created_at, updated_at, public_id, record_type_code, core_kind,"
                                + " schema_version) values (?,0,?,?,?,?,?,?)", id, created, ctx.now, UnitPhase.publicId(publicIds), type,
                        coreKind, schema);
                update(id);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Db.update(ctx.target, """
                        update cv_record set record_type_code = ?, core_kind = ?, schema_version = ?, title = ?::jsonb, sub_type = ?,
                          period_start = ?, period_end = ?, period_ongoing = ?, event_date = ?, institution = ?, country_code = ?,
                          role_code = ?, scope_code = ?, status_code = ?, funder = ?, funder_ror = ?, programme_code = ?, grant_number = ?,
                          amount = ?, currency = ?, office_code = ?, application_number = ?, application_date = ?, registration_number = ?,
                          registration_date = ?, student_name = ?, advisor_role = ?, internal_student = ?, course_code = ?,
                          academic_year = ?, semester_code = ?, weekly_theory_hours = ?, weekly_practice_hours = ?, student_count = ?,
                          grantor = ?, sdgs = ?, extra = ?::jsonb, visibility = ?, source = 'MANUAL', updated_at = ?
                        where id = ?""",
                        type, coreKind, schema, cols.get("title"), cols.get("sub_type"), cols.get("period_start"), cols.get("period_end"),
                        cols.get("period_ongoing"), cols.get("event_date"), trim(cols.get("institution"), 1000), cols.get("country_code"),
                        cols.get("role_code"), cols.get("scope_code"), cols.get("status_code"), trim(cols.get("funder"), 500),
                        cols.get("funder_ror"), cols.get("programme_code"), trim(cols.get("grant_number"), 128), cols.get("amount"),
                        cols.get("currency"), cols.get("office_code"), trim(cols.get("application_number"), 128), cols.get("application_date"),
                        trim(cols.get("registration_number"), 128), cols.get("registration_date"), trim(cols.get("student_name"), 300),
                        cols.get("advisor_role"), cols.get("internal_student"), cols.get("course_code"), cols.get("academic_year"),
                        cols.get("semester_code"), cols.get("weekly_theory_hours"), cols.get("weekly_practice_hours"),
                        cols.get("student_count"), trim(cols.get("grantor"), 500),
                        Db.shortArray(ctx.target, (List<Integer>) cols.getOrDefault("sdgs", List.of())), Json.write(extra), visibility,
                        ctx.now, id);
                Db.update(ctx.target, "delete from record_participant where record_id = ?", id);
                int pos = 1;
                for (FormMapper.Contributor c : parts) {
                    Db.update(ctx.target, """
                            insert into record_participant (id, record_id, position, name, person_id, orcid, role, confirmed)
                            values (?,?,?,?,?,?,?,?)""", Text.nameUuid("record_participant", id + "|" + pos), id, pos,
                            c.name(), c.personId(), c.orcid(), c.role(), c.personId() != null);
                    pos++;
                }
            }
        });
        UUID recordId = ctx.map.newId("cv_record", key);
        for (Item i : group) {
            ctx.map.put("cv_record_entry", i.id(), recordId, "");
            ctx.claimOutcome.put(i.id(), i == primary ? "RECORD:" + coreKind : "MERGED:" + coreKind);
        }
    }

    private static Object trim(Object o, int max) {
        return o instanceof String s ? Text.trimTo(s, max) : o;
    }

    private static Object firstNonEmpty(Map<String, Object> raw, String... keys) {
        for (String k : keys) {
            if (!Values.isEmpty(raw.get(k))) {
                return raw.get(k);
            }
        }
        return null;
    }

    /** Port of Ultra activities/internal/CoreMapping.apply (core values → typed columns). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> columns(String kind, Map<String, Object> c) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("title", c.get("title") == null ? null : Json.write(c.get("title")));
        r.put("sdgs", c.get("sdgs") == null ? List.of() : c.get("sdgs"));
        if (c.get("period") instanceof Map<?, ?> p) {
            r.put("period_start", p.get("start"));
            r.put("period_end", p.get("end"));
            r.put("period_ongoing", Boolean.TRUE.equals(p.get("ongoing")));
        } else {
            r.put("period_ongoing", false);
        }
        r.put("role_code", c.get("role"));
        r.put("scope_code", c.get("scope"));
        r.put("status_code", c.get("status"));
        r.put("institution", c.get("institution"));
        r.put("country_code", c.get("country"));
        switch (kind) {
            case "PROJECT" -> {
                r.put("sub_type", c.get("project_type"));
                r.put("funder", c.get("funder"));
                r.put("funder_ror", c.get("funder_ror"));
                r.put("programme_code", c.get("programme"));
                r.put("grant_number", c.get("grant_number"));
                money(r, c.get("budget"));
            }
            case "INTELLECTUAL_PROPERTY" -> {
                r.put("sub_type", c.get("ip_type"));
                r.put("office_code", c.get("office"));
                r.put("application_number", c.get("application_number"));
                r.put("application_date", c.get("application_date"));
                r.put("registration_number", c.get("registration_number"));
                r.put("registration_date", c.get("registration_date"));
            }
            case "SUPERVISION" -> {
                r.put("student_name", c.get("student_name"));
                r.put("title", c.get("thesis_title") == null ? null : Json.write(c.get("thesis_title")));
                r.put("sub_type", c.get("degree_level"));
                r.put("advisor_role", c.get("advisor_role"));
                r.put("internal_student", c.get("internal_student"));
            }
            case "TEACHING" -> {
                r.put("title", c.get("course_name") == null ? null : Json.write(c.get("course_name")));
                r.put("course_code", c.get("course_code"));
                r.put("academic_year", c.get("academic_year"));
                r.put("semester_code", c.get("semester"));
                r.put("sub_type", c.get("level"));
                r.put("weekly_theory_hours", decimal(c.get("weekly_theory_hours")));
                r.put("weekly_practice_hours", decimal(c.get("weekly_practice_hours")));
                r.put("student_count", c.get("student_count") == null ? null : ((Number) c.get("student_count")).intValue());
            }
            case "AWARD" -> {
                r.put("sub_type", c.get("award_type"));
                r.put("grantor", c.get("grantor"));
                r.put("event_date", c.get("date"));
                money(r, c.get("amount"));
            }
            default -> {
            }
        }
        return r;
    }

    private static void money(Map<String, Object> r, Object v) {
        if (v instanceof Map<?, ?> m) {
            r.put("amount", new BigDecimal((String) m.get("amount")));
            r.put("currency", m.get("currency"));
        }
    }

    private static BigDecimal decimal(Object v) {
        return v == null ? null : new BigDecimal(v.toString());
    }
}
