package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.internal.Metric.DataClass;
import net.rdlultra.analytics.internal.Metric.ValueUnit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static net.rdlultra.analytics.internal.Defs.*;

/**
 * Non-publication records (§4.7–4.12): one shared record, many participants — a joint project,
 * patent, thesis or group award is counted once at every level (§2.2). Money is summed only per
 * currency (§2.9). Teaching load is a per-term mean; the annual value is the mean of the autumn and
 * spring term means, never their sum (§4.11).
 */
final class RecordMetrics {

    private RecordMetrics() {
    }

    enum YearMode { START, END, EVENT, APPLICATION, REGISTRATION, ANCHOR, ACTIVE_PROJECT, ACTIVE_ACTIVITY, ONGOING_AT, NONE }

    /** Base population of a record metric. */
    record RecScope(String kind, String condition, YearMode mode) {
    }

    static String yearExpr(YearMode mode) {
        return switch (mode) {
            case START -> "extract(year FROM r.start_date)::int";
            case END -> "extract(year FROM r.end_date)::int";
            case EVENT -> "extract(year FROM coalesce(r.event_date, r.start_date))::int";
            case APPLICATION -> "extract(year FROM r.application_date)::int";
            case REGISTRATION -> "extract(year FROM r.registration_date)::int";
            case ANCHOR -> "extract(year FROM r.anchor_date)::int";
            case ACTIVE_PROJECT, ACTIVE_ACTIVITY -> "yy.v";
            case ONGOING_AT, NONE -> "NULL::int";
        };
    }

    static String activeStart(YearMode m) {
        return m == YearMode.ACTIVE_PROJECT ? "r.start_date" : "coalesce(r.start_date, r.event_date)";
    }

    static String activeEnd(YearMode m) {
        return m == YearMode.ACTIVE_PROJECT
                ? "CASE WHEN r.end_date IS NOT NULL THEN r.end_date WHEN r.status_code = 'core:completed' THEN r.start_date "
                + "ELSE 'infinity'::date END"
                : "CASE WHEN r.end_date IS NOT NULL THEN r.end_date WHEN r.ongoing THEN 'infinity'::date "
                + "ELSE coalesce(r.start_date, r.event_date) END";
    }

    private static String dim(Ctx c, String d, YearMode mode) {
        return switch (d) {
            case "year" -> yearExpr(mode);
            case "unit" -> WorkQueries.unitBucket(c.scope, "m.path");
            case "type" -> "r.type_code";
            case "subType" -> "coalesce(r.sub_type, 'UNKNOWN')";
            case "group" -> "coalesce(r.group_code, 'UNKNOWN')";
            case "funderClass" -> "coalesce(r.funder_class, 'UNCLASSIFIED')";
            case "scope" -> "coalesce(r.scope_code, 'UNKNOWN')";
            case "office" -> "coalesce(r.office_code, 'UNKNOWN')";
            case "status" -> "coalesce(r.status_code, 'UNKNOWN')";
            case "role" -> "coalesce(m.role, r.role_code, 'UNKNOWN')";
            case "title" -> "coalesce(m.title_code, 'NONE')";
            case "sdg" -> "coalesce(xs.v::text, 'NONE')";
            case "currency" -> "coalesce(r.currency, 'NONE')";
            case "person" -> "m.person_id::text";
            case "semester" -> "coalesce(r.semester_code, 'UNKNOWN')";
            case "academicYear" -> "r.academic_year";
            case "funder" -> "coalesce(r.funder_key, 'UNKNOWN')";
            case "grantor" -> "coalesce(r.grantor_key, 'UNKNOWN')";
            case "country" -> "coalesce(r.country_code, 'UNKNOWN')";
            case "studentOrigin" -> "CASE WHEN r.internal_student THEN 'INTERNAL' WHEN NOT r.internal_student THEN 'EXTERNAL' "
                    + "ELSE 'UNKNOWN' END";
            case "collaboration" -> "CASE WHEN r.partner_count = 0 THEN 'NONE' WHEN EXISTS (SELECT 1 FROM unnest(r.partner_countries) "
                    + "AS pc(v) WHERE pc.v <> " + Sql.code(c.settings.institutionCountry()) + ") THEN 'INTERNATIONAL' "
                    + "WHEN cardinality(r.partner_countries) > 0 THEN 'NATIONAL' ELSE 'UNKNOWN_COUNTRY' END";
            default -> throw new IllegalArgumentException(d);
        };
    }

    /** m = in-scope participant rows of eligible records of one kind; g = (dims, record_id). */
    static Sql mg(Ctx c, RecScope rs, List<String> dims) {
        var f = c.f();
        Sql s = new Sql().add("WITH m AS (SELECT fm.record_id, fm.person_id, fm.unit_path AS path, fm.role, fm.title_code FROM "
                + c.t("record_member") + " fm JOIN " + c.t("record") + " r ON r.record_id = fm.record_id"
                + " WHERE r.eligible AND r.core_kind = " + Sql.code(rs.kind()) + rs.condition());
        if (c.publicOnly) {
            s.add(" AND r.is_public");
        }
        if (!f.recordTypes().isEmpty()) {
            s.in("r.type_code", f.recordTypes());
        }
        if (!f.subTypes().isEmpty()) {
            s.in("coalesce(r.sub_type, 'UNKNOWN')", f.subTypes());
        }
        if (!f.funderClasses().isEmpty()) {
            s.in("coalesce(r.funder_class, 'UNCLASSIFIED')", f.funderClasses());
        }
        if (!f.currencies().isEmpty()) {
            s.in("r.currency", f.currencies());
        }
        if (!f.scopes().isEmpty()) {
            s.in("coalesce(r.scope_code, 'UNKNOWN')", f.scopes());
        }
        if (!f.offices().isEmpty()) {
            s.in("coalesce(r.office_code, 'UNKNOWN')", f.offices());
        }
        if (!f.groups().isEmpty()) {
            s.in("coalesce(r.group_code, 'UNKNOWN')", f.groups());
        }
        if (!f.roles().isEmpty()) {
            s.in("coalesce(fm.role, r.role_code, 'UNKNOWN')", f.roles());
        }
        if (!f.grantors().isEmpty()) {
            s.in("coalesce(r.grantor_key, 'UNKNOWN')", f.grantors());
        }
        if (!f.titles().isEmpty()) {
            s.in("coalesce(fm.title_code, 'NONE')", f.titles());
        }
        if (!f.semesters().isEmpty()) {
            s.in("coalesce(r.semester_code, 'UNKNOWN')", f.semesters());
        }
        if (f.academicYear() != null) {
            s.add(" AND r.academic_year = ?", f.academicYear());
        }
        if (!f.sdgs().isEmpty()) {
            s.add(" AND r.sdgs && ARRAY[" + f.sdgs().stream().map(String::valueOf).collect(Collectors.joining(","))
                    + "]::smallint[]");
        }
        if (f.person() != null) {
            s.add(" AND fm.person_id = ?", f.person());
        }
        s.add(c.scope.condition("fm.unit_path") + ")");

        StringBuilder sel = new StringBuilder();
        boolean sdg = false;
        for (int i = 0; i < dims.size(); i++) {
            sel.append(dim(c, dims.get(i), rs.mode())).append(" AS d").append(i).append(", ");
            sdg |= dims.get(i).equals("sdg");
        }
        s.add(", g AS (SELECT " + sel + "m.record_id FROM m JOIN " + c.t("record") + " r ON r.record_id = m.record_id");
        YearMode mode = rs.mode();
        if (mode == YearMode.ACTIVE_PROJECT || mode == YearMode.ACTIVE_ACTIVITY) {
            s.add(" CROSS JOIN generate_series(?, ?) AS yy(v)", c.yearFrom(), c.yearTo());
        }
        if (sdg) {
            s.add(" LEFT JOIN LATERAL unnest(r.sdgs) AS xs(v) ON true");
        }
        s.add(" WHERE true");
        switch (mode) {
            case ACTIVE_PROJECT, ACTIVE_ACTIVITY -> s.add(" AND " + activeStart(mode) + " <= make_date(yy.v, 12, 31) AND "
                    + activeEnd(mode) + " >= make_date(yy.v, 1, 1)");
            case ONGOING_AT -> {
                java.time.LocalDate ref = f.hasYear() ? java.time.LocalDate.of(f.yearTo(), 12, 31) : c.today;
                if (ref.isAfter(c.today)) {
                    ref = c.today;
                }
                s.add(" AND r.start_date <= ? AND (r.ongoing OR r.end_date IS NULL OR r.end_date > ?)", ref, ref);
            }
            case NONE -> {
            }
            default -> {
                if (f.hasYear()) {
                    s.add(" AND " + yearExpr(mode) + " BETWEEN ? AND ?", f.yearFrom(), f.yearTo());
                }
            }
        }
        s.add(" GROUP BY " + WorkQueries.positions(dims.size() + 1) + ")");
        return s;
    }

    static List<Map<String, Object>> aggregate(Ctx c, RecScope rs, List<String> dims, String select, String join) {
        Sql s = mg(c, rs, dims);
        StringBuilder sel = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            sel.append("g.d").append(i).append(", ");
        }
        s.add(" SELECT " + sel + select + " FROM g" + join);
        if (!dims.isEmpty()) {
            s.add(" GROUP BY " + WorkQueries.positions(dims.size()) + " ORDER BY " + WorkQueries.positions(dims.size()));
        }
        return WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
    }

    static Metric.Result count(Ctx c, RecScope rs, List<String> dims) {
        List<Map<String, Object>> rows = aggregate(c, rs, dims, "count(*) AS value", "");
        return new Metric.Result(rows, meta("records", "distinct"));
    }

    static Metric.Drill drill(Ctx c, RecScope rs, boolean withAmount) {
        Sql base = mg(c, rs, List.of());
        Long total = c.jdbc.queryForObject(base + " SELECT count(*) FROM g", Long.class, base.params());
        Sql s = new Sql().add(base.toString(), base.params());
        s.add(" SELECT r.record_id, r.public_id, r.title, r.type_code, r.sub_type, r.status_code, r.start_date, r.end_date, "
                + "r.event_date, r.application_date, r.registration_date" + (withAmount ? ", r.amount, r.currency" : "")
                + " FROM g JOIN " + c.t("record") + " r ON r.record_id = g.record_id"
                + " ORDER BY coalesce(r.anchor_date, '-infinity'::date) DESC, r.record_id LIMIT ? OFFSET ?",
                c.q.size(), c.q.page() * c.q.size());
        List<Map<String, Object>> rows = c.jdbc.queryForList(s.toString(), s.params());
        if (c.scope.named() && !rows.isEmpty()) {
            Map<Object, String> names = new HashMap<>();
            c.jdbc.query("SELECT fm.record_id, string_agg(DISTINCT btrim(p.given_name || ' ' || p.family_name), '; ') FROM "
                            + c.t("record_member") + " fm JOIN person p ON p.id = fm.person_id WHERE fm.record_id = ANY(?::uuid[]) "
                            + "GROUP BY fm.record_id",
                    rs2 -> {
                        names.put(rs2.getObject(1), rs2.getString(2));
                    },
                    Projector.array(rows.stream().map(r -> (java.util.UUID) r.get("record_id")).toList()));
            rows.forEach(r -> r.put("participants", names.get(r.get("record_id"))));
        }
        return new Metric.Drill(rows, total == null ? 0 : total, withAmount ? "amount" : null);
    }

    private static Metric countMetric(Metric.Def def, RecScope rs) {
        return Defs.metric(def, c -> count(c, rs, WorkMetrics.dims(c, def)), c -> drill(c, rs, false));
    }

    /** value(Y) / academic staff(31.12.Y) per year (and unit). */
    static Metric.Result perStaff(Ctx c, Function<List<String>, List<Map<String, Object>>> numerator, List<String> dims) {
        List<Map<String, Object>> num = numerator.apply(dims);
        List<Map<String, Object>> staff = StaffMetrics.headcount(c, dims, "count(DISTINCT p.person_id) AS value", "");
        Map<List<Object>, Object> byKey = new HashMap<>();
        for (Map<String, Object> r : staff) {
            byKey.put(key(r, dims), r.get("value"));
        }
        Map<List<Object>, Object> numKey = new HashMap<>();
        for (Map<String, Object> r : num) {
            numKey.put(key(r, dims), r.get("value"));
        }
        java.util.Set<List<Object>> keys = new java.util.LinkedHashSet<>(numKey.keySet());
        keys.addAll(byKey.keySet());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (List<Object> k : keys) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (int i = 0; i < dims.size(); i++) {
                r.put(dims.get(i), k.get(i));
            }
            Object n = numKey.getOrDefault(k, 0);
            Object st = byKey.getOrDefault(k, 0);
            r.put("numerator", n);
            r.put("staff", st);
            r.put("value", Defs.ratio(n, st));
            rows.add(r);
        }
        rows.sort((a, b) -> String.valueOf(key(a, dims)).compareTo(String.valueOf(key(b, dims))));
        return new Metric.Result(rows, meta("denominator", "academic_staff_31_december"));
    }

    static List<Object> key(Map<String, Object> r, List<String> dims) {
        List<Object> k = new ArrayList<>();
        for (String d : dims) {
            Object v = r.get(d);
            k.add(v instanceof Number n ? (Object) n.intValue() : v);
        }
        return k;
    }

    static void register(List<Metric> out) {
        Set<String> recFilters = REC_FILTERS;
        RecScope started = new RecScope("PROJECT", " AND NOT r.cancelled", YearMode.START);
        RecScope active = new RecScope("PROJECT", " AND NOT r.cancelled", YearMode.ACTIVE_PROJECT);

        out.add(countMetric(m("prj.started").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Başlayan proje", "Projects started", "Başlanan layihələr")
                .desc("Başlangıç yılı filtredeki yıllarda olan, iptal edilmemiş tekil projeler.",
                        "Distinct, non-cancelled projects whose start year is in the range.",
                        "Başlanğıc ili aralıqda olan, ləğv edilməmiş unikal layihələr.").build(), started));
        out.add(countMetric(m("prj.active").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Yürütülen proje", "Active projects", "İcra olunan layihələr")
                .desc("Yıl içinde herhangi bir gün aktif olan, iptal edilmemiş tekil projeler (yıl verilmezse içinde bulunulan yıl).",
                        "Distinct, non-cancelled projects active on any day of the year (current year when no year is given).",
                        "İl ərzində hər hansı gün aktiv olan, ləğv edilməmiş unikal layihələr.").build(), active));
        out.add(countMetric(m("prj.completed").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Tamamlanan proje", "Projects completed", "Tamamlanan layihələr")
                .desc("Durumu 'tamamlandı' olan (veya durum yoksa bitiş tarihi geçmiş) projeler; bitiş yılına göre.",
                        "Projects with status 'completed' (or past end date without status), by end year.",
                        "Statusu 'tamamlanıb' olan layihələr; bitmə ilinə görə.").build(),
                new RecScope("PROJECT", " AND NOT r.cancelled AND (r.status_code = 'core:completed' OR (r.status_code IS NULL"
                        + " AND NOT r.ongoing AND r.end_date < current_date))", YearMode.END)));
        out.add(countMetric(m("prj.cancelled").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("İptal edilen proje", "Projects cancelled", "Ləğv edilən layihələr")
                .desc("Durumu 'iptal edildi' olan projeler; başlangıç yılına göre. Diğer proje sayılarına girmez.",
                        "Projects with status 'cancelled', by start year; excluded from every other project count.",
                        "Statusu 'ləğv edilib' olan layihələr; digər sayılara daxil edilmir.").build(),
                new RecScope("PROJECT", " AND r.cancelled", YearMode.START)));
        out.add(countMetric(m("prj.byFunderClass").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("funderClass")
                .filters(recFilters).drill().label("Fon sınıfına göre proje", "Projects by funder class", "Maliyyə sinfinə görə layihələr")
                .desc("Yürütülen projeler; fon sınıfı destek programı referans kodundan (alt-dize eşleşmesi yok).",
                        "Active projects; funder class from the funding programme reference code (no substring matching).",
                        "İcra olunan layihələr; maliyyə sinfi proqramın istinad kodundan.").build(), active));
        out.add(countMetric(m("prj.byRole").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("role").filters(recFilters).drill()
                .label("Role göre proje", "Projects by role", "Rola görə layihələr")
                .desc("Yürütülen projeler, kurum içi katılımcının rolüne göre (bir proje her rolde bir kez).",
                        "Active projects by the internal participant's role (a project counts once per role).",
                        "İcra olunan layihələr, daxili iştirakçının roluna görə.").build(), active));
        out.add(countMetric(m("sdg.projects").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("sdg").filters(recFilters).drill()
                .label("SDG başına proje", "Projects per SDG", "DİM üzrə layihələr").build(), active));

        Metric.Def budget = m("prj.budget.byCurrency").fam(REC).cls(DataClass.S1).budget().unit(ValueUnit.MONEY)
                .dims(REC_DIMS).forced("currency").filters(recFilters).drill()
                .label("Proje bütçesi (para birimi başına)", "Project budget by currency", "Valyuta üzrə layihə büdcəsi")
                .desc("Başlayan projelerin bütçesi, her para birimi ayrı toplanır; farklı para birimleri asla toplanmaz. Bütçesi girilmemiş projeler ayrıca sayılır.",
                        "Budget of projects started in the range, summed separately per currency; different currencies are never added. Projects without a budget are counted separately.",
                        "Başlanan layihələrin büdcəsi, hər valyuta ayrıca toplanır; fərqli valyutalar heç vaxt toplanmır.").build();
        out.add(Defs.metric(budget, c -> {
            List<String> dims = new ArrayList<>(WorkMetrics.dims(c, budget));
            dims.remove("currency");
            // the currency is always a grouping key: a sum never crosses currencies (§2.9)
            Sql s = mg(c, started, dims);
            StringBuilder sel = new StringBuilder();
            for (int i = 0; i < dims.size(); i++) {
                sel.append("g.d").append(i).append(", ");
            }
            s.add(" SELECT " + sel + "r2.currency, sum(r2.amount) AS amount, count(*) AS projects FROM g JOIN " + c.t("record")
                    + " r2 ON r2.record_id = g.record_id AND r2.amount IS NOT NULL AND r2.currency IS NOT NULL GROUP BY "
                    + WorkQueries.positions(dims.size() + 1) + " ORDER BY " + WorkQueries.positions(dims.size() + 1));
            List<Map<String, Object>> rows = WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
            rows.forEach(r -> r.put("value", r.get("amount")));
            List<Map<String, Object>> missing = aggregate(c, started, List.of(), "count(*) AS n",
                    " JOIN " + c.t("record") + " r3 ON r3.record_id = g.record_id AND (r3.amount IS NULL OR r3.currency IS NULL)");
            return new Metric.Result(rows, meta("projectsWithoutBudget", missing.getFirst().get("n"),
                    "note", "currencies_not_additive"));
        }, c -> drill(c, started, true)));

        Metric.Def prjPerStaff = m("prj.perStaff").fam(REC_STAFF).unit(ValueUnit.RATIO).dims(List.of("year", "unit"))
                .forced("year").filters(Set.of("year", "unit")).label("Kişi başı yürütülen proje", "Active projects per academic staff",
                        "Akademik heyət üzvünə düşən layihə").build();
        out.add(Defs.metric(prjPerStaff, c -> perStaff(c, d -> count(c, active, d).rows(), WorkMetrics.dims(c, prjPerStaff)), null));

        // ---- intellectual property
        RecScope ipAll = new RecScope("INTELLECTUAL_PROPERTY", "", YearMode.ANCHOR);
        RecScope grants = new RecScope("INTELLECTUAL_PROPERTY", " AND r.registration_date IS NOT NULL", YearMode.REGISTRATION);
        out.add(countMetric(m("ip.applications").fam(REC).cls(DataClass.S1).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Fikri mülkiyet başvurusu", "IP applications", "Əqli mülkiyyət müraciətləri")
                .desc("Başvuru yılına göre tekil başvurular (yayımlanmamış başvurular olabileceği için S1).",
                        "Distinct applications by application year (S1: may include unpublished applications).",
                        "Müraciət ilinə görə unikal müraciətlər (S1).").build(),
                new RecScope("INTELLECTUAL_PROPERTY", " AND r.application_date IS NOT NULL", YearMode.APPLICATION)));
        out.add(countMetric(m("ip.grants").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Tescilli fikri hak", "IP grants", "Qeydiyyatdan keçmiş əqli hüquqlar")
                .desc("Tescil yılına göre tekil tescilli haklar; ortak patent bir kez sayılır.",
                        "Distinct granted rights by registration year; a shared patent counts once.",
                        "Qeydiyyat ilinə görə unikal hüquqlar; birgə patent bir dəfə sayılır.").build(), grants));
        out.add(countMetric(m("ip.byType").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("subType").filters(recFilters).drill()
                .label("Türe göre tescilli fikri hak", "IP grants by type", "Növə görə qeydiyyatlı hüquqlar").build(), grants));
        out.add(countMetric(m("ip.byOffice").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("office").filters(recFilters).drill()
                .label("Ofise göre tescilli fikri hak", "IP grants by office", "Ofisə görə qeydiyyatlı hüquqlar")
                .desc("Tescil ofisi kodundan; ofis boşsa 'bilinmiyor' (ulusal sayılmaz).",
                        "From the registration office code; empty office is 'unknown' (not counted as national).",
                        "Qeydiyyat ofisi kodundan; boşdursa 'naməlum'.").build(), grants));
        out.add(countMetric(m("ip.total").fam(REC).cls(DataClass.S1).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Fikri hak (tümü)", "Intellectual property (all)", "Əqli mülkiyyət (hamısı)")
                .desc("Tüm türler ve durumlar, tekil kayıt; ilk tarih (başvuru/tescil) yılına göre.",
                        "All types and statuses, distinct records; by first date (application/registration) year.",
                        "Bütün növlər və statuslar, unikal qeyd.").build(), ipAll));

        // ---- activities
        RecScope act = new RecScope("ACTIVITY", "", YearMode.ACTIVE_ACTIVITY);
        out.add(countMetric(m("act.total").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Bilimsel faaliyet", "Scholarly activities", "Elmi fəaliyyətlər")
                .desc("Olay tipli faaliyetler olay yılında, süreli faaliyetler (editörlük, üyelik) aktif oldukları her yılda sayılır.",
                        "Event-type activities count in the event year; ongoing roles (editorship, membership) in every year they are active.",
                        "Hadisə tipli fəaliyyətlər hadisə ilində, müddətli vəzifələr aktiv olduqları hər ildə sayılır.").build(), act));
        out.add(countMetric(m("act.byType").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("type").filters(recFilters).drill()
                .label("Türe göre faaliyet", "Activities by type", "Növə görə fəaliyyətlər").build(), act));
        out.add(countMetric(m("act.byGroup").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("group").filters(recFilters).drill()
                .label("Gruba göre faaliyet", "Activities by group", "Qrupa görə fəaliyyətlər").build(), act));
        out.add(countMetric(m("act.trend").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("year").filters(recFilters).drill()
                .label("Yıllara göre faaliyet", "Activities by year", "İllərə görə fəaliyyətlər").build(), act));
        Metric.Def actPerStaff = m("act.perStaff").fam(REC_STAFF).unit(ValueUnit.RATIO).dims(List.of("year", "unit"))
                .forced("year").filters(Set.of("year", "unit")).label("Kişi başı faaliyet", "Activities per academic staff",
                        "Akademik heyət üzvünə düşən fəaliyyət").build();
        out.add(Defs.metric(actPerStaff, c -> perStaff(c, d -> count(c, act, d).rows(), WorkMetrics.dims(c, actPerStaff)), null));

        // ---- awards
        RecScope awards = new RecScope("AWARD", "", YearMode.EVENT);
        out.add(countMetric(m("award.count").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Ödül sayısı", "Number of awards", "Mükafatların sayı")
                .desc("Ödül tarihinin yılına göre; grup ödülü tek kayıt olarak bir kez sayılır.",
                        "By year of the award date; a group award is a single record and counts once.",
                        "Mükafat tarixinin ilinə görə; qrup mükafatı bir dəfə sayılır.").build(), awards));
        out.add(countMetric(m("award.count.byType").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("subType")
                .filters(recFilters).drill().label("Türe göre ödül", "Awards by type", "Növə görə mükafatlar").build(), awards));
        out.add(countMetric(m("award.byScope").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("scope").filters(recFilters).drill()
                .label("Kapsama göre ödül", "Awards by scope", "Əhatəyə görə mükafatlar")
                .desc("Uluslararası / ulusal / kurum içi; kapsam referans kodundan.", "International / national / institutional, from the scope reference code.",
                        "Beynəlxalq / milli / təşkilatdaxili; istinad kodundan.").build(), awards));

        // ---- supervision
        String thesis = " AND r.sub_type IS NOT NULL";
        RecScope graduated = new RecScope("SUPERVISION", thesis + " AND r.advisor_main AND r.end_date IS NOT NULL AND NOT r.ongoing"
                + " AND NOT r.cancelled", YearMode.END);
        out.add(countMetric(m("sup.graduated").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Mezun edilen öğrenci (asıl danışman)", "Graduated students (main supervisor)", "Məzun olan tələbələr (əsas rəhbər)")
                .desc("Mezuniyet (bitiş) yılına göre, asıl danışman olarak yürütülen tamamlanmış tezler. Eş danışmanlık ayrı göstergededir.",
                        "Completed theses supervised as main supervisor, by graduation (end) year. Co-supervision is a separate indicator.",
                        "Əsas rəhbər kimi tamamlanmış dissertasiyalar, məzuniyyət ilinə görə.").build(), graduated));
        out.add(countMetric(m("sup.graduated.co").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Mezun edilen öğrenci (eş danışman)", "Graduated students (co-supervisor)", "Məzun olan tələbələr (həmrəhbər)").build(),
                new RecScope("SUPERVISION", thesis + " AND NOT r.advisor_main AND r.end_date IS NOT NULL AND NOT r.ongoing"
                        + " AND NOT r.cancelled", YearMode.END)));
        out.add(countMetric(m("sup.ongoing").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).filters(recFilters).drill()
                .label("Süren danışmanlık", "Ongoing supervision", "Davam edən rəhbərlik")
                .desc("Referans tarihinde (yıl sonu; içinde bulunulan yıl için bugün) süren asıl danışmanlıklar.",
                        "Main supervisions ongoing on the reference date (year end; today for the current year).",
                        "İstinad tarixində davam edən əsas rəhbərliklər.").build(),
                new RecScope("SUPERVISION", thesis + " AND r.advisor_main AND NOT r.cancelled", YearMode.ONGOING_AT)));
        out.add(countMetric(m("sup.byDegree").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("subType").filters(recFilters).drill()
                .label("Dereceye göre mezun", "Graduates by degree", "Dərəcəyə görə məzunlar").build(), graduated));

        // ---- teaching
        Metric.Def load = m("teach.weeklyLoad.mean").fam(REC).cls(DataClass.S1).unit(ValueUnit.HOURS)
                .dims(List.of("unit", "title", "subType")).filters(Set.of("year", "unit", "academicYear", "semester", "title", "person"))
                .label("Haftalık ders yükü ortalaması", "Mean weekly teaching load", "Orta həftəlik dərs yükü")
                .desc("Ders veren kişi başına dönem haftalık saat ortalaması (teorik + uygulama). Güz ve bahar ayrı; yıllık değer iki dönem ortalamasının ortalamasıdır, toplamı değildir. Sıralama ölçütü değildir.",
                        "Mean weekly hours per teaching person per term (theory + practice). Autumn and spring are separate; the annual value is the mean of the two term means, not their sum. Not a ranking indicator.",
                        "Dərs deyən şəxs başına semestr həftəlik saat ortası. Payız və yaz ayrıdır; illik dəyər iki semestrin ortasıdır, cəmi deyil.").build();
        out.add(Defs.metric(load, RecordMetrics::teachingLoad, null));

        Metric.Def courses = m("teach.courses").fam(REC).cls(DataClass.S1).unit(ValueUnit.RECORDS)
                .dims(List.of("unit", "subType", "semester", "academicYear")).filters(Set.of("year", "unit", "academicYear", "semester", "person"))
                .drill().label("Verilen ders sayısı", "Courses taught", "Tədris olunan kurslar").build();
        RecScope teaching = new RecScope("TEACHING", "", YearMode.NONE);
        out.add(Defs.metric(courses, c -> count(c, teachingYears(c, teaching), WorkMetrics.dims(c, courses)),
                c -> drill(c, teachingYears(c, teaching), false)));
    }

    /** Year filter on teaching = academic years starting in the range. */
    static RecScope teachingYears(Ctx c, RecScope rs) {
        if (!c.f().hasYear()) {
            return rs;
        }
        return new RecScope(rs.kind(), rs.condition() + " AND r.ay_start BETWEEN " + c.f().yearFrom() + " AND " + c.f().yearTo(),
                rs.mode());
    }

    private static Metric.Result teachingLoad(Ctx c) {
        List<String> dims = new ArrayList<>(c.q.groupBy());
        RecScope rs = teachingYears(c, new RecScope("TEACHING", "", YearMode.NONE));
        // per person and term: Σ weekly hours of the courses taught
        Sql s = mg(c, rs, List.of());
        StringBuilder sel = new StringBuilder();
        StringBuilder grp = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            String expr = switch (dims.get(i)) {
                case "unit" -> WorkQueries.unitBucket(c.scope, "m.path");
                case "title" -> "coalesce(m.title_code, 'NONE')";
                case "subType" -> "coalesce(r.sub_type, 'UNKNOWN')";
                default -> throw new IllegalArgumentException(dims.get(i));
            };
            sel.append(expr).append(" AS d").append(i).append(", ");
            grp.append("d").append(i).append(", ");
        }
        s.add(", per AS (SELECT " + sel + "r.academic_year, coalesce(r.semester_code, 'UNKNOWN') AS sem, m.person_id, "
                + "sum(coalesce(r.weekly_hours, 0)) AS load, count(DISTINCT r.record_id) AS courses FROM m JOIN "
                + c.t("record") + " r ON r.record_id = m.record_id WHERE m.record_id IN (SELECT record_id FROM g) GROUP BY "
                + WorkQueries.positions(dims.size() + 3) + ")");
        s.add(" SELECT " + grp + "academic_year, sem, avg(load) AS mean, count(*) AS persons, sum(courses) AS courses FROM per"
                + " GROUP BY " + WorkQueries.positions(dims.size() + 2) + " ORDER BY " + WorkQueries.positions(dims.size() + 2));
        List<Map<String, Object>> terms = WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<List<Object>, Map<String, BigDecimal>> annual = new LinkedHashMap<>();
        for (Map<String, Object> t : terms) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (String d : dims) {
                r.put(d, t.get(d));
            }
            r.put("academicYear", t.get("academic_year"));
            r.put("semester", t.get("sem"));
            r.put("value", Defs.dec(t.get("mean")).setScale(2, RoundingMode.HALF_UP));
            r.put("persons", t.get("persons"));
            r.put("courses", t.get("courses"));
            rows.add(r);
            List<Object> k = new ArrayList<>();
            dims.forEach(d -> k.add(t.get(d)));
            k.add(t.get("academic_year"));
            if ("core:fall".equals(t.get("sem")) || "core:spring".equals(t.get("sem"))) {
                annual.computeIfAbsent(k, x -> new LinkedHashMap<>()).put((String) t.get("sem"), Defs.dec(t.get("mean")));
            }
        }
        for (var e : annual.entrySet()) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (int i = 0; i < dims.size(); i++) {
                r.put(dims.get(i), e.getKey().get(i));
            }
            r.put("academicYear", e.getKey().get(dims.size()));
            r.put("semester", "ANNUAL");
            BigDecimal sum = e.getValue().values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            r.put("value", sum.divide(BigDecimal.valueOf(e.getValue().size()), 2, RoundingMode.HALF_UP));
            r.put("partial", e.getValue().size() < 2);
            rows.add(r);
        }
        return new Metric.Result(rows, meta("rule", "annual = mean(autumn mean, spring mean); summer excluded from annual",
                "notRanking", true));
    }
}
