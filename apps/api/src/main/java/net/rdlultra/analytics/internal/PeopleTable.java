package net.rdlultra.analytics.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.rdlultra.analytics.internal.Defs.meta;

/**
 * {@code staff.table} (istatistik.md §4.6, P19): one row per academic staff member in scope on the reference date
 * (31 December of the last year of the range). Work columns use the same set rules as the work core (E1 = in
 * period, E2 = institution address, E3 = career) on the person's own confirmed authorships; citations and
 * h-index are computed per source from those works (sources never summed); the source's own profile value
 * (latest MAW observation) sits next to it. Every row is returned — exports carry all rows.
 */
final class PeopleTable {

    static final List<String> SOURCES = List.of("WOS", "WOS_ALL", "SCOPUS", "OPENALEX", "TRDIZIN", "SCHOLAR");
    static final List<String> PROFILE_SOURCES = List.of("WOS", "SCOPUS", "OPENALEX", "TRDIZIN", "SCHOLAR");

    private PeopleTable() {
    }

    static Metric.Result compute(Ctx c) {
        int yf = c.yearFrom();
        int yt = c.yearTo();
        Sql base = new Sql().add("SELECT pp.person_id, pp.title_code, pp.staff_position, pp.unit_id FROM " + c.t("person_period")
                + " pp JOIN person pe ON pe.id = pp.person_id WHERE pp.academic AND pp.year = ?", yt);
        if (!c.f().titles().isEmpty()) {
            base.in("coalesce(pp.title_code, 'NONE')", c.f().titles());
        }
        if (!c.f().positions().isEmpty()) {
            base.in("coalesce(pp.staff_position, 'NONE')", c.f().positions());
        }
        base.add(c.scope.condition("pp.unit_path") + " ORDER BY pe.family_name, pe.given_name, pp.person_id");
        List<Map<String, Object>> people = c.jdbc.queryForList(base.toString(), base.params());
        List<UUID> ids = people.stream().map(r -> (UUID) r.get("person_id")).toList();
        Map<UUID, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> p : people) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("person", p.get("person_id").toString());
            r.put("title", p.get("title_code"));
            r.put("position", p.get("staff_position"));
            r.put("unitId", p.get("unit_id") == null ? null : p.get("unit_id").toString());
            r.put("works", 0L);
            r.put("value", 0L);
            r.put("indexedWorks", 0L);
            r.put("q1q2", 0L);
            for (String s : SOURCES) {
                r.put("citations" + s, null);
                r.put("h" + s, null);
            }
            for (String s : PROFILE_SOURCES) {
                r.put("profileH" + s, null);
                r.put("profileCitations" + s, null);
            }
            rows.put((UUID) p.get("person_id"), r);
        }
        if (ids.isEmpty()) {
            return new Metric.Result(new ArrayList<>(), meta("referenceDate", yt + "-12-31", "rows", 0));
        }
        String arr = Projector.array(ids);
        String set = c.o().set() == null ? "E1" : c.o().set();
        String setCond = switch (set) {
            case "E2" -> " AND w.e2";
            case "E3" -> "";
            default -> " AND a.in_period";
        };
        String pw = "SELECT DISTINCT a.person_id, a.work_id FROM " + c.t("work_author") + " a JOIN " + c.t("work")
                + " w ON w.work_id = a.work_id WHERE w.eligible AND a.person_id = ANY(?::uuid[]) AND w.year BETWEEN ? AND ?" + setCond;

        c.jdbc.query("WITH pw AS (" + pw + ") SELECT pw.person_id, count(*) AS works, "
                        + "count(*) FILTER (WHERE EXISTS (SELECT 1 FROM " + c.t("work_index") + " xi WHERE xi.work_id = pw.work_id "
                        + "AND (xi.wos_core OR xi.index_code = 'core:scopus'))) AS indexed, "
                        + "count(*) FILTER (WHERE w.journal_article AND q.quartile IN ('Q1', 'Q2')) AS q12 "
                        + "FROM pw JOIN " + c.t("work") + " w ON w.work_id = pw.work_id LEFT JOIN " + c.t("work_quartile")
                        + " q ON q.work_id = pw.work_id AND q.source = " + Sql.code(c.o().quartileSource()) + " GROUP BY pw.person_id",
                rs -> {
                    Map<String, Object> r = rows.get(rs.getObject(1, UUID.class));
                    r.put("works", rs.getLong(2));
                    r.put("value", rs.getLong(2));
                    r.put("indexedWorks", rs.getLong(3));
                    r.put("q1q2", rs.getLong(4));
                }, arr, yf, yt);

        c.jdbc.query("WITH pw AS (" + pw + "), pc AS (SELECT pw.person_id, cc.source, cc.citations, row_number() OVER "
                        + "(PARTITION BY pw.person_id, cc.source ORDER BY cc.citations DESC) AS rk FROM pw JOIN " + c.t("work_citation")
                        + " cc ON cc.work_id = pw.work_id) SELECT person_id, source, sum(citations) AS cit, "
                        + "coalesce(max(rk) FILTER (WHERE citations >= rk), 0) AS h FROM pc GROUP BY person_id, source",
                rs -> {
                    Map<String, Object> r = rows.get(rs.getObject(1, UUID.class));
                    r.put("citations" + rs.getString(2), rs.getLong(3));
                    r.put("h" + rs.getString(2), rs.getLong(4));
                }, arr, yf, yt);

        for (String src : PROFILE_SOURCES) {
            Map<UUID, Map<String, Object>> prof = CatalogueMetrics.profiles(c, ids, src, List.of("h_index", "citations_total"));
            prof.forEach((pid, m) -> {
                Map<String, Object> r = rows.get(pid);
                r.put("profileH" + src, m.get("h_index"));
                r.put("profileCitations" + src, m.get("citations_total"));
            });
        }

        String activeProject = "r.core_kind = 'PROJECT' AND NOT r.cancelled AND "
                + RecordMetrics.activeStart(RecordMetrics.YearMode.ACTIVE_PROJECT) + " <= make_date(?, 12, 31) AND "
                + RecordMetrics.activeEnd(RecordMetrics.YearMode.ACTIVE_PROJECT) + " >= make_date(?, 1, 1)";
        String activeActivity = "r.core_kind = 'ACTIVITY' AND "
                + RecordMetrics.activeStart(RecordMetrics.YearMode.ACTIVE_ACTIVITY) + " <= make_date(?, 12, 31) AND "
                + RecordMetrics.activeEnd(RecordMetrics.YearMode.ACTIVE_ACTIVITY) + " >= make_date(?, 1, 1)";
        java.time.LocalDate ref = java.time.LocalDate.of(yt, 12, 31).isAfter(c.today) ? c.today : java.time.LocalDate.of(yt, 12, 31);
        c.jdbc.query("SELECT fm.person_id, "
                        + "count(DISTINCT r.record_id) FILTER (WHERE " + activeProject
                        + " AND coalesce(fm.role, r.role_code) = 'core:principal_investigator') AS pi, "
                        + "count(DISTINCT r.record_id) FILTER (WHERE " + activeProject
                        + " AND coalesce(fm.role, r.role_code, '') <> 'core:principal_investigator') AS member, "
                        + "count(DISTINCT r.record_id) FILTER (WHERE r.core_kind = 'SUPERVISION' AND r.sub_type IS NOT NULL AND r.advisor_main"
                        + " AND r.end_date IS NOT NULL AND NOT r.ongoing AND NOT r.cancelled AND extract(year FROM r.end_date) BETWEEN ? AND ?) AS grad, "
                        + "count(DISTINCT r.record_id) FILTER (WHERE r.core_kind = 'SUPERVISION' AND r.sub_type IS NOT NULL AND r.advisor_main"
                        + " AND NOT r.cancelled AND r.start_date <= ? AND (r.ongoing OR r.end_date IS NULL OR r.end_date > ?)) AS ongoing, "
                        + "count(DISTINCT r.record_id) FILTER (WHERE " + activeActivity + ") AS act "
                        + "FROM " + c.t("record_member") + " fm JOIN " + c.t("record") + " r ON r.record_id = fm.record_id "
                        + "WHERE r.eligible AND fm.person_id = ANY(?::uuid[]) GROUP BY fm.person_id",
                rs -> {
                    Map<String, Object> r = rows.get(rs.getObject(1, UUID.class));
                    r.put("projectsPrincipal", rs.getLong(2));
                    r.put("projectsOther", rs.getLong(3));
                    r.put("supervisionsGraduated", rs.getLong(4));
                    r.put("supervisionsOngoing", rs.getLong(5));
                    r.put("activities", rs.getLong(6));
                }, yt, yf, yt, yf, yf, yt, java.sql.Date.valueOf(ref), java.sql.Date.valueOf(ref), yt, yf, arr);

        c.jdbc.query("SELECT d.person_id, array_to_string(d.identifier_schemes, ','), d.last_user_edit_at FROM " + c.t("data_quality")
                + " d WHERE d.person_id = ANY(?::uuid[])", rs -> {
            Map<String, Object> r = rows.get(rs.getObject(1, UUID.class));
            r.put("identifiers", rs.getString(2));
            r.put("lastUserEdit", rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant().toString());
        }, arr);

        List<Map<String, Object>> out = new ArrayList<>(rows.values());
        out.forEach(r -> {
            r.putIfAbsent("projectsPrincipal", 0L);
            r.putIfAbsent("projectsOther", 0L);
            r.putIfAbsent("supervisionsGraduated", 0L);
            r.putIfAbsent("supervisionsOngoing", 0L);
            r.putIfAbsent("activities", 0L);
        });
        Map<String, Object> m = meta("referenceDate", yt + "-12-31", "years", List.of(yf, yt), "set", set,
                "quartileSource", c.o().quartileSource(), "rows", out.size(),
                "profileNote", "profile values are the sources' own figures and include works outside the institution",
                "notRanking", true);
        return new Metric.Result(out, m);
    }
}
