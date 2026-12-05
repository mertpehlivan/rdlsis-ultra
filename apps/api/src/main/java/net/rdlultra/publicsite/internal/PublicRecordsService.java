package net.rdlultra.publicsite.internal;

import net.rdlultra.shared.domain.DomainException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.publicsite.internal.PublicReadService.PUBLIC_PERSON;
import static net.rdlultra.publicsite.internal.PublicReadService.label;
import static net.rdlultra.publicsite.internal.PublicReadService.workTitle;

/**
 * CV records (projects, awards, scientific activities, …) on a public profile, by record type: the side menu's groups
 * and types with counts, and one type's records as a page. Only records with visibility PUBLIC on which the researcher
 * is a confirmed participant — an unconfirmed name match never shows a record on someone's profile.
 */
@Service
class PublicRecordsService {

    /** Core fields whose reference-list code becomes the record's sub-type (CoreMapping: one per core kind). */
    private static final List<String> SUB_TYPE_CORES = List.of("project_type", "ip_type", "degree_level", "level", "award_type");

    private static final String VISIBLE = """
            r.deleted_at is null and r.visibility = 'PUBLIC'
              and exists (select 1 from record_participant rp where rp.record_id = r.id and rp.person_id = ? and rp.confirmed)""";

    private final JdbcTemplate jdbc;

    PublicRecordsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record TypeCount(String code, String name, String group, String groupName, long count) {
    }

    record RecordRow(String publicId, String title, String subType, String role, String scope, String status,
                     String institution, String funder, String grantor, String studentName, String academicYear,
                     String periodStart, String periodEnd, boolean ongoing, String eventDate) {
    }

    /** Record types the researcher has public records of, in menu order (group order, then type order). */
    List<TypeCount> types(String slug, String locale) {
        UUID person = person(slug);
        return jdbc.query("""
                select t.code, %s as name, t.group_code, %s as group_name, count(*) as n
                from cv_record r
                join record_type t on t.code = r.record_type_code and t.deleted_at is null and t.active
                left join ref_item g on g.list_code = 'record_group' and g.code = t.group_code and g.deleted_at is null
                where %s
                group by t.code, t.name, t.group_code, g.labels, g.sort_order, t.sort_order
                order by g.sort_order nulls last, t.group_code, t.sort_order, t.code""".formatted(
                        label("t.name", locale), label("g.labels", locale), VISIBLE),
                (rs, i) -> new TypeCount(rs.getString("code"), rs.getString("name"), rs.getString("group_code"),
                        rs.getString("group_name"), rs.getLong("n")),
                person);
    }

    /** One page of the researcher's public records of a type, newest first. */
    PublicReadService.Page<RecordRow> records(String slug, String type, String locale, int page, int size) {
        UUID person = person(slug);
        Map<String, String> lists = lists(type);
        Long total = jdbc.queryForObject("select count(*) from cv_record r where r.record_type_code = ? and " + VISIBLE,
                Long.class, type, person);
        // ref labels: each code is read from the list the type's published form binds that field to
        List<RecordRow> rows = jdbc.query("""
                select r.public_id, %s as title, r.period_start, r.period_end, r.period_ongoing, r.event_date,
                  r.academic_year, r.institution, r.funder, r.grantor, r.student_name,
                  %s as sub_type, %s as role, %s as scope, %s as status
                from cv_record r
                left join ref_item st on st.list_code = ? and st.code = r.sub_type and st.deleted_at is null
                left join ref_item ro on ro.list_code = ? and ro.code = r.role_code and ro.deleted_at is null
                left join ref_item sc on sc.list_code = ? and sc.code = r.scope_code and sc.deleted_at is null
                left join ref_item ss on ss.list_code = ? and ss.code = r.status_code and ss.deleted_at is null
                where r.record_type_code = ? and %s
                order by coalesce(r.period_start, r.event_date, r.application_date, r.academic_year) desc nulls last,
                  r.created_at desc
                limit ? offset ?""".formatted(workTitle("r.title", locale), label("st.labels", locale),
                        label("ro.labels", locale), label("sc.labels", locale), label("ss.labels", locale), VISIBLE),
                (rs, i) -> new RecordRow(rs.getString("public_id"), rs.getString("title"), rs.getString("sub_type"),
                        rs.getString("role"), rs.getString("scope"), rs.getString("status"),
                        rs.getString("institution"), rs.getString("funder"), rs.getString("grantor"),
                        rs.getString("student_name"), rs.getString("academic_year"), rs.getString("period_start"),
                        rs.getString("period_end"), rs.getBoolean("period_ongoing"), rs.getString("event_date")),
                lists.get("sub_type"), lists.get("role"), lists.get("scope"), lists.get("status"), type, person,
                size, (long) page * size);
        return new PublicReadService.Page<>(rows, page, size, total == null ? 0 : total);
    }

    private UUID person(String slug) {
        List<UUID> ids = jdbc.queryForList("select p.id from person p where p.slug = ? and " + PUBLIC_PERSON, UUID.class, slug);
        if (ids.isEmpty()) {
            throw new DomainException.NotFound("Researcher", slug);
        }
        return ids.getFirst();
    }

    /** Reference list of each core field (role, scope, status, sub-type) in the type's published form. */
    private Map<String, String> lists(String type) {
        Map<String, String> out = new HashMap<>();
        jdbc.query("""
                select f ->> 'core' as core, f ->> 'list' as list
                from form_definition d, jsonb_path_query(d.schema, 'strict $.**') f
                where d.record_type_code = ? and d.status = 'PUBLISHED' and d.deleted_at is null
                  and jsonb_typeof(f) = 'object' and f ->> 'core' is not null and f ->> 'list' is not null""", rs -> {
            String core = rs.getString("core");
            out.putIfAbsent(SUB_TYPE_CORES.contains(core) ? "sub_type" : core, rs.getString("list"));
        }, type);
        return out;
    }
}
