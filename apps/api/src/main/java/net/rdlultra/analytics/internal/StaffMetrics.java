package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.internal.Metric.DataClass;
import net.rdlultra.analytics.internal.Metric.ValueUnit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static net.rdlultra.analytics.internal.Defs.*;

/**
 * Staff metrics (§2.8, §4.6). Academic staff = membership active on the reference date (31 December,
 * today for the current year) with an academic staff position (reference list academic=true).
 * Gender and age are S2: aggregated only; the engine suppresses cells with n &lt; k and applies
 * complementary suppression.
 */
final class StaffMetrics {

    static final String AGE_BAND = "CASE WHEN p.age IS NULL THEN 'UNKNOWN' WHEN p.age < 30 THEN '<30' "
            + "WHEN p.age < 40 THEN '30-39' WHEN p.age < 50 THEN '40-49' WHEN p.age < 60 THEN '50-59' ELSE '60+' END";
    static final List<String> AGE_BANDS = List.of("<30", "30-39", "40-49", "50-59", "60+", "UNKNOWN");

    private StaffMetrics() {
    }

    private static String dim(Ctx c, String d) {
        return switch (d) {
            case "year" -> "p.year";
            case "unit" -> WorkQueries.unitBucket(c.scope, "p.path");
            case "title" -> "coalesce(p.title_code, 'NONE')";
            case "position" -> "coalesce(p.staff_position, 'NONE')";
            case "gender" -> "coalesce(p.gender, 'UNKNOWN')";
            case "ageBand" -> AGE_BAND;
            default -> throw new IllegalArgumentException(d);
        };
    }

    /** Academic headcount rows (person counted once per group). Without a year dimension: the last year of the range. */
    static List<Map<String, Object>> headcount(Ctx c, List<String> dims, String select, String extraCond) {
        boolean byYear = dims.contains("year");
        Sql s = new Sql().add("WITH p AS (SELECT pp.person_id, pp.unit_path AS path, pp.year::int AS year, pp.title_code, "
                + "pp.staff_position, pp.gender, pp.age FROM " + c.t("person_period") + " pp WHERE pp.academic"
                + " AND pp.year BETWEEN ? AND ?", byYear ? c.yearFrom() : c.yearTo(), c.yearTo());
        if (!c.f().titles().isEmpty()) {
            s.in("coalesce(pp.title_code, 'NONE')", c.f().titles());
        }
        if (!c.f().positions().isEmpty()) {
            s.in("coalesce(pp.staff_position, 'NONE')", c.f().positions());
        }
        s.add(c.scope.condition("pp.unit_path") + extraCond + ")");
        StringBuilder sel = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            sel.append(dim(c, dims.get(i))).append(" AS d").append(i).append(", ");
        }
        s.add(" SELECT " + sel + select + " FROM p");
        if (!dims.isEmpty()) {
            s.add(" GROUP BY " + WorkQueries.positions(dims.size()) + " ORDER BY " + WorkQueries.positions(dims.size()));
        }
        return WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
    }

    static Metric.Result count(Ctx c, List<String> dims) {
        List<Map<String, Object>> rows = headcount(c, dims, "count(DISTINCT p.person_id) AS value", "");
        return new Metric.Result(rows, meta("referenceDate", dims.contains("year") ? "31 December of each year"
                : c.yearTo() + "-12-31", "denominator", "academic_staff"));
    }

    static Metric.Drill drill(Ctx c) {
        Sql s = new Sql().add("FROM " + c.t("person_period") + " pp JOIN person pe ON pe.id = pp.person_id "
                + "WHERE pp.academic AND pp.year = ?", c.yearTo());
        if (!c.f().titles().isEmpty()) {
            s.in("coalesce(pp.title_code, 'NONE')", c.f().titles());
        }
        if (!c.f().positions().isEmpty()) {
            s.in("coalesce(pp.staff_position, 'NONE')", c.f().positions());
        }
        s.add(c.scope.condition("pp.unit_path"));
        Long total = c.jdbc.queryForObject("SELECT count(DISTINCT pp.person_id) " + s, Long.class, s.params());
        List<Object> args = new ArrayList<>(s.args);
        args.add(c.q.size());
        args.add(c.q.page() * c.q.size());
        List<Map<String, Object>> rows = c.jdbc.queryForList("SELECT pp.person_id, btrim(pe.given_name || ' ' || pe.family_name) AS name, "
                + "pp.unit_id, pp.title_code, pp.staff_position " + s + " ORDER BY pe.family_name, pe.given_name, pp.person_id LIMIT ? OFFSET ?",
                args.toArray());
        return new Metric.Drill(rows, total == null ? 0 : total, null);
    }

    static void register(List<Metric> out) {
        Metric.Def academic = m("staff.academic").fam(STAFF).unit(ValueUnit.PERSONS).dims(STAFF_DIMS).filters(STAFF_FILTERS).drill()
                .label("Akademik kadro", "Academic staff", "Akademik heyət")
                .desc("Referans tarihinde (31 Aralık; içinde bulunulan yıl için bugün) aktif görevi olan ve kadro türü akademik olan kişiler. Admin, misafir ve idari personel girmez.",
                        "People with an active membership on the reference date (31 December; today for the current year) whose staff position is academic. Administrators, guests and administrative staff are excluded.",
                        "İstinad tarixində (31 dekabr; cari il üçün bu gün) aktiv vəzifəsi olan və vəzifə növü akademik olan şəxslər.").build();
        out.add(Defs.metric(academic, c -> count(c, WorkMetrics.dims(c, academic)), StaffMetrics::drill));

        Metric.Def byTitle = m("staff.academic.byTitle").fam(STAFF).unit(ValueUnit.PERSONS).dims(STAFF_DIMS).forced("title")
                .filters(STAFF_FILTERS).drill().label("Unvana göre akademik kadro", "Academic staff by title", "Elmi ada görə akademik heyət")
                .desc("Kodlu akademik unvana göre (ÜAK/AAK); unvanı olmayanlar NONE.", "By coded academic title; people without a title are NONE.",
                        "Kodlu elmi ada görə; adı olmayanlar NONE.").build();
        out.add(Defs.metric(byTitle, c -> count(c, WorkMetrics.dims(c, byTitle)), StaffMetrics::drill));

        Metric.Def byUnit = m("staff.byUnit").fam(STAFF).unit(ValueUnit.PERSONS).dims(STAFF_DIMS).forced("unit")
                .filters(STAFF_FILTERS).drill().label("Birime göre kadro", "Staff by unit", "Bölmələrə görə heyət").build();
        out.add(Defs.metric(byUnit, c -> count(c, WorkMetrics.dims(c, byUnit)), StaffMetrics::drill));

        Metric.Def byPosition = m("staff.byPosition").fam(STAFF).unit(ValueUnit.PERSONS).dims(STAFF_DIMS).forced("position")
                .filters(STAFF_FILTERS).drill().label("Kadroya göre dağılım", "Staff by position", "Vəzifəyə görə heyət").build();
        out.add(Defs.metric(byPosition, c -> count(c, WorkMetrics.dims(c, byPosition)), StaffMetrics::drill));

        Metric.Def gender = m("staff.gender").fam(STAFF).cls(DataClass.S2).unit(ValueUnit.PERSONS)
                .dims(List.of("unit", "title", "year")).forced("gender").filters(STAFF_FILTERS).sensitive("gender")
                .label("Cinsiyet dağılımı", "Gender distribution", "Cinsə görə bölgü")
                .desc("Hassas (S2): yalnız toplu; n < k hücreler ve tamamlayıcı hücreler gizlenir. Kişi listesi yoktur.",
                        "Sensitive (S2): aggregated only; cells with n < k and complementary cells are suppressed. No person lists.",
                        "Həssas (S2): yalnız toplu; n < k xanaları və tamamlayıcı xanalar gizlədilir.").build();
        out.add(Defs.metric(gender, c -> new Metric.Result(headcount(c, WorkMetrics.dims(c, gender),
                "count(DISTINCT p.person_id) AS value", ""), meta()), null));

        Metric.Def age = m("staff.age").fam(STAFF).cls(DataClass.S2).unit(ValueUnit.PERSONS)
                .dims(List.of("unit", "title", "year")).forced("ageBand").filters(STAFF_FILTERS).sensitive("ageBand")
                .label("Yaş dağılımı", "Age distribution", "Yaş bölgüsü")
                .desc("Hassas (S2): referans tarihindeki yaş bandı; doğum yılı yoksa 'bilinmiyor'. n < k hücreler gizlenir.",
                        "Sensitive (S2): age band on the reference date; unknown birth year is 'unknown'. Cells with n < k are suppressed.",
                        "Həssas (S2): istinad tarixindəki yaş qrupu; n < k xanaları gizlədilir.").build();
        out.add(Defs.metric(age, c -> new Metric.Result(headcount(c, WorkMetrics.dims(c, age),
                "count(DISTINCT p.person_id) AS value", ""), meta("bands", AGE_BANDS)), null));

        Metric.Def ageByTitle = m("staff.ageByTitle").fam(STAFF).cls(DataClass.S2).unit(ValueUnit.RATIO)
                .dims(List.of("unit", "year")).forced("title").filters(STAFF_FILTERS)
                .label("Unvana göre yaş ortalaması", "Mean age by title", "Elmi ada görə orta yaş")
                .desc("Hassas (S2): yaşı bilinen akademik kadronun tam yaş ortalaması; n < k ise gizlenir.",
                        "Sensitive (S2): mean age of academic staff with a known age; hidden when n < k.",
                        "Həssas (S2): yaşı məlum akademik heyətin orta yaşı; n < k olduqda gizlədilir.").build();
        out.add(Defs.metric(ageByTitle, c -> {
            List<Map<String, Object>> rows = headcount(c, WorkMetrics.dims(c, ageByTitle),
                    "round(avg(p.age), 1) AS mean, count(DISTINCT p.person_id) AS n", " AND pp.age IS NOT NULL");
            int suppressed = 0;
            for (Map<String, Object> r : rows) {
                if (Defs.lng(r.get("n")) < c.k) {
                    r.put("value", null);
                    r.put("suppressed", true);
                    suppressed++;
                } else {
                    r.put("value", r.get("mean"));
                }
                r.remove("mean");
                r.remove("n");
            }
            return new Metric.Result(rows, meta("suppressed", suppressed, "k", c.k));
        }, null));

        for (String code : List.of("staff.identifierCoverage", "dq.identifierCoverage")) {
            Metric.Def idc = m(code).fam(DQ_STAFF).cls(DataClass.S1).unit(ValueUnit.RATIO).dims(List.of("unit"))
                    .filters(java.util.Set.of("unit")).drill()
                    .label("Kimlik kapsaması", "Researcher identifier coverage", "İdentifikator əhatəsi")
                    .desc("Aktif akademik kadrodan ilgili kimliği (ORCID, Scopus, WoS, Scholar, OpenAlex, YÖKSİS, TR Dizin) kayıtlı olanların oranı.",
                            "Share of active academic staff with the identifier recorded (ORCID, Scopus, WoS, Scholar, OpenAlex, YÖKSİS, TR Dizin).",
                            "Aktiv akademik heyətdən müvafiq identifikatoru qeydə alınanların payı.").build();
            out.add(Defs.metric(idc, StaffMetrics::identifierCoverage, StaffMetrics::identifierDrill));
        }
    }

    static final java.util.Set<String> DQ_STAFF = java.util.Set.of("dq", "staff");

    private static Metric.Result identifierCoverage(Ctx c) {
        List<String> dims = new ArrayList<>(c.q.groupBy());
        String sel = dims.contains("unit") ? WorkQueries.unitBucket(c.scope, "d.cur_unit_path") + " AS unit, " : "";
        String sql = "SELECT " + sel + "s.scheme, count(*) FILTER (WHERE s.scheme = ANY(d.identifier_schemes)) AS with_id, "
                + "count(*) AS total FROM " + c.t("data_quality") + " d CROSS JOIN (SELECT code AS scheme, sort_order FROM ref_item "
                + "WHERE list_code = 'identifier_scheme' AND active AND deleted_at IS NULL) s WHERE d.academic AND d.active"
                + c.scope.condition("d.cur_unit_path") + " GROUP BY " + (sel.isEmpty() ? "s.scheme, s.sort_order ORDER BY s.sort_order"
                : "1, s.scheme, s.sort_order ORDER BY 1, s.sort_order");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : c.jdbc.queryForList(sql)) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("value", Defs.ratio(r.get("with_id"), r.get("total")));
            m.put("withIdentifier", m.remove("with_id"));
            rows.add(m);
        }
        return new Metric.Result(rows, meta("population", "active_academic_staff"));
    }

    private static Metric.Drill identifierDrill(Ctx c) {
        String where = " FROM " + c.t("data_quality") + " d JOIN person pe ON pe.id = d.person_id WHERE d.academic AND d.active"
                + c.scope.condition("d.cur_unit_path");
        Long total = c.jdbc.queryForObject("SELECT count(*)" + where, Long.class);
        List<Map<String, Object>> rows = c.jdbc.queryForList("SELECT d.person_id, btrim(pe.given_name || ' ' || pe.family_name) AS name, "
                + "d.cur_unit_id AS unit_id, array_to_string(d.identifier_schemes, ',') AS identifiers, "
                + "(SELECT string_agg(s.code, ',' ORDER BY s.sort_order) FROM ref_item s WHERE s.list_code = 'identifier_scheme' "
                + "AND s.active AND s.deleted_at IS NULL AND NOT (s.code = ANY(d.identifier_schemes))) AS missing" + where
                + " ORDER BY pe.family_name, pe.given_name, d.person_id LIMIT ? OFFSET ?", c.q.size(), c.q.page() * c.q.size());
        return new Metric.Drill(rows, total == null ? 0 : total, null);
    }
}
