package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.internal.Metric.DataClass;
import net.rdlultra.analytics.internal.Metric.ValueUnit;
import net.rdlultra.analytics.internal.WorkQueries.WorkScope;
import net.rdlultra.analytics.internal.WorkQueries.YearMode;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static net.rdlultra.analytics.internal.Defs.*;

/** Per-staff ratios (§4.1/4.2) and data-quality metrics (§4.15). */
final class QualityMetrics {

    private QualityMetrics() {
    }

    /** Work metrics on the researchers' current units (E3 attribution: data quality is about today's people). */
    private static Ctx e3(Ctx c) {
        return c.with(new QuerySpec(c.q.metric(), c.f(), c.q.groupBy(), c.o().withSet("E3"), c.q.page(), c.q.size()));
    }

    private static Metric dqWorks(String code, String condition, YearMode years, String tr, String en, String az,
                                  String dtr, String den, String daz) {
        Metric.Def def = m(code).fam(DQ).cls(DataClass.S1).unit(ValueUnit.WORKS).set("E3").dims(List.of("unit", "type", "year"))
                .filters(Set.of("year", "unit", "type", "person")).drill().label(tr, en, az).desc(dtr, den, daz).build();
        WorkScope ws = new WorkScope(condition, false, years, true);
        return Defs.metric(def, c -> WorkMetrics.count(e3(c), ws, WorkMetrics.dims(c, def)), c -> WorkMetrics.drill(e3(c), ws));
    }

    static void register(List<Metric> out) {
        Metric.Def perStaff = m("pub.perStaff").fam(PUB_STAFF).unit(ValueUnit.RATIO).set("E1").dims(List.of("year", "unit"))
                .forced("year").filters(Set.of("year", "unit", "type", "index", "language", "oa", "quartile", "sdg"))
                .label("Öğretim elemanı başına yayın", "Publications per academic staff", "Akademik heyət üzvünə düşən nəşr")
                .desc("pub.count(Y) / akademik kadro (31.12.Y); payda o yılın kadrosudur, bugünkü kadro değil.",
                        "pub.count(Y) / academic staff on 31 Dec Y; the denominator is that year's staff, not today's.",
                        "pub.count(Y) / 31.12.Y tarixində akademik heyət.").build();
        out.add(Defs.metric(perStaff, c -> RecordMetrics.perStaff(c,
                d -> WorkMetrics.count(c, WorkScope.ELIGIBLE, d).rows(), WorkMetrics.dims(c, perStaff)), null));

        Metric.Def perStaffUnit = m("pub.perStaff.byUnit").fam(PUB_STAFF).unit(ValueUnit.RATIO).set("E1").dims(List.of("unit"))
                .forced("unit").filters(Set.of("year", "unit", "type", "index", "language", "oa", "quartile", "sdg"))
                .label("Birime göre kişi başı yayın", "Publications per academic staff by unit", "Bölmələrə görə nəşr/heyət")
                .desc("Tek yıl (aralığın son yılı): birim yayın sayısı / birimin 31 Aralık akademik kadrosu.",
                        "Single year (last year of the range): unit publications / unit academic staff on 31 December.",
                        "Tək il: bölmə nəşrləri / bölmənin 31 dekabr akademik heyəti.").build();
        out.add(Defs.metric(perStaffUnit, c -> {
            Ctx single = c.with(new QuerySpec(c.q.metric(), c.f().withYears(c.yearTo(), c.yearTo()), c.q.groupBy(), c.o(),
                    c.q.page(), c.q.size()));
            return RecordMetrics.perStaff(single, d -> WorkMetrics.count(single, WorkScope.ELIGIBLE, d).rows(),
                    WorkMetrics.dims(c, perStaffUnit));
        }, null));

        out.add(dqWorks("dq.unknownYear", "w.eligible", YearMode.UNKNOWN_YEAR, "Yılı bilinmeyen eser", "Works with unknown year",
                "İli naməlum əsərlər", "Yıl filtresi olan göstergelere giremeyen onaylı eserler (araştırmacının bugünkü birimine göre).",
                "Approved works that cannot enter year-filtered indicators (by the researcher's current unit).",
                "İl filtrli göstəricilərə daxil ola bilməyən təsdiqlənmiş əsərlər."));
        out.add(dqWorks("dq.unmatchedAffiliation", "w.eligible AND NOT w.e2", YearMode.PUB_YEAR, "Kurum adresi eşleşmemiş eser",
                "Works without a matched institution address", "Təşkilat ünvanı uyğunlaşdırılmamış əsərlər",
                "E2 kümesine giremeyen (adres eşleşmesi yok veya belirsiz) onaylı eserler.",
                "Approved works outside set E2 (address not matched or unknown).", "E2 kümesinə daxil olmayan əsərlər."));
        out.add(dqWorks("dq.removedAtSource", "w.removed_at_source AND w.has_internal_author", YearMode.PUB_YEAR,
                "Kaynakta kaldırılan eser", "Works removed at source", "Mənbədə silinmiş əsərlər",
                "Kaynağın artık döndürmediği eserler; sayımlara girmez, araştırmacıya gösterilir.",
                "Works the source no longer returns; excluded from counts and shown to the researcher.",
                "Mənbənin artıq qaytarmadığı əsərlər; sayılara daxil edilmir."));
        out.add(dqWorks("dq.retracted", "w.retracted AND w.has_internal_author", YearMode.PUB_YEAR, "Geri çekilmiş eser",
                "Retracted works", "Geri çağırılmış əsərlər", "Geri çekilmiş eserler sayımlardan çıkar ve burada ayrı listelenir.",
                "Retracted works are excluded from counts and listed here separately.", "Geri çağırılmış əsərlər ayrıca siyahılanır."));
        // corrections of MAW source data (citations, quartiles, identifiers, indexes, FWCI, …) count in the statistics;
        // this list marks the works whose figures were entered or corrected by hand (provenance MANUAL / ADMIN)
        out.add(dqWorks("dq.manualSourceData", "w.eligible AND EXISTS (SELECT 1 FROM publication mp"
                        + " CROSS JOIN LATERAL jsonb_each_text(mp.field_provenance) e WHERE mp.id = w.work_id"
                        + " AND e.value IN ('MANUAL', 'ADMIN') AND (e.key LIKE 'citations.%' OR e.key LIKE 'quartile.%'"
                        + " OR e.key LIKE 'id.%' OR e.key IN ('indexes', 'fwci', 'citation_percentile', 'author_count', 'countries')))",
                YearMode.PUB_YEAR, "Kaynak verisi elle girilen eser", "Works with hand-entered source data",
                "Mənbə məlumatı əl ilə daxil edilmiş əsərlər",
                "Atıf, çeyreklik, dizin, FWCI gibi MAW verileri araştırmacı ya da yönetici tarafından elle girilmiş veya düzeltilmiş onaylı eserler; bu değerler göstergelere dahildir.",
                "Approved works whose MAW figures (citations, quartiles, indexes, FWCI, …) were entered or corrected by hand; these values are included in the indicators.",
                "Atıf, kvartil, indeks, FWCI kimi MAW məlumatları əl ilə daxil edilmiş və ya düzəldilmiş əsərlər; bu dəyərlər göstəricilərə daxildir."));
        out.add(dqWorks("dq.duplicateSuspects", "w.eligible AND w.title IS NOT NULL AND EXISTS (SELECT 1 FROM f_work w3 WHERE w3.eligible"
                        + " AND w3.work_id <> w.work_id AND lower(btrim(w3.title)) = lower(btrim(w.title))"
                        + " AND w3.year IS NOT DISTINCT FROM w.year)", YearMode.PUB_YEAR,
                "Kopya şüphesi", "Duplicate suspects", "Dublikat şübhəsi",
                "Aynı başlık ve yıla sahip birden fazla onaylı eser (birleştirme adayı).",
                "More than one approved work with the same title and year (merge candidates).",
                "Eyni başlıq və ilə malik birdən çox əsər."));

        Metric.Def inbox = m("dq.pendingInbox").fam(Set.of("dq")).cls(DataClass.S1).unit(ValueUnit.WORKS).dims(List.of("unit"))
                .filters(Set.of("unit")).label("Bekleyen gelen kutusu", "Pending inbox", "Gözləyən gələnlər qutusu")
                .desc("Araştırmacı onayı bekleyen aday eserler (istatistiğe girmez).", "Candidate works awaiting the researcher's decision (not counted in statistics).",
                        "Tədqiqatçının qərarını gözləyən namizəd əsərlər.").build();
        out.add(Defs.metric(inbox, c -> dqPersons(c, "coalesce(sum(d.pending_inbox), 0) AS value, count(*) FILTER (WHERE d.pending_inbox > 0) AS persons", ""), null));

        Metric.Def stale = m("dq.staleProfiles").fam(Set.of("dq")).cls(DataClass.S1).unit(ValueUnit.PERSONS).dims(List.of("unit"))
                .filters(Set.of("unit")).drill().label("Uzun süredir güncellenmeyen profil", "Stale profiles", "Uzun müddət yenilənməyən profillər")
                .desc("Son kullanıcı güncellemesi ayardaki gün sayısından eski (veya hiç) olan aktif akademik kadro; senkron güncellemeleri sayılmaz.",
                        "Active academic staff whose last own edit is older than the configured number of days (or never); sync updates do not count.",
                        "Son istifadəçi yeniləməsi parametrdəki gün sayından köhnə olan aktiv akademik heyət.").build();
        out.add(Defs.metric(stale, c -> dqPersons(c, "count(*) FILTER (WHERE d.last_user_edit_at IS NULL OR d.last_user_edit_at < now() - make_interval(days => "
                + c.settings.staleProfileDays() + ")) AS value, count(*) AS persons", " AND d.academic"), c -> {
            // R-ARS-02: last own edit (sync updates never count), stale people first
            String where = " FROM " + c.t("data_quality") + " d JOIN person pe ON pe.id = d.person_id WHERE d.active AND d.academic"
                    + " AND (d.last_user_edit_at IS NULL OR d.last_user_edit_at < now() - make_interval(days => "
                    + c.settings.staleProfileDays() + "))" + c.scope.condition("d.cur_unit_path");
            Long total = c.jdbc.queryForObject("SELECT count(*)" + where, Long.class);
            List<Map<String, Object>> rows = c.jdbc.queryForList("SELECT d.person_id, btrim(pe.given_name || ' ' || pe.family_name) AS name, "
                    + "d.cur_unit_id AS unit_id, d.last_user_edit_at" + where
                    + " ORDER BY d.last_user_edit_at NULLS FIRST, pe.family_name, d.person_id LIMIT ? OFFSET ?", c.q.size(), c.q.page() * c.q.size());
            return new Metric.Drill(rows, total == null ? 0 : total, null);
        }));
    }

    private static Metric.Result dqPersons(Ctx c, String select, String cond) {
        boolean byUnit = c.q.groupBy().contains("unit");
        String sql = "SELECT " + (byUnit ? WorkQueries.unitBucket(c.scope, "d.cur_unit_path") + " AS unit, " : "") + select
                + " FROM " + c.t("data_quality") + " d WHERE d.active" + cond + c.scope.condition("d.cur_unit_path")
                + (byUnit ? " GROUP BY 1 ORDER BY 1" : "");
        List<Map<String, Object>> rows = c.jdbc.queryForList(sql);
        return new Metric.Result(rows, meta("population", "active_staff"));
    }
}
