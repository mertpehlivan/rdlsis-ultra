package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.internal.Metric.DataClass;
import net.rdlultra.analytics.internal.Metric.ValueUnit;
import net.rdlultra.analytics.internal.WorkQueries.WorkScope;
import net.rdlultra.analytics.internal.WorkQueries.YearMode;
import net.rdlultra.shared.domain.DomainException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static net.rdlultra.analytics.internal.Defs.*;

/** Publication, quality (quartile/index), open science, impact and SDG metrics (§4.1, 4.2, 4.4, 4.5, 4.13). */
final class WorkMetrics {

    private WorkMetrics() {
    }

    // ------------------------------------------------------------------ shared formulas

    static List<String> dims(Ctx c, Metric.Def d) {
        List<String> dims = new ArrayList<>(c.q.groupBy());
        for (String f : d.forced()) {
            if (!dims.contains(f)) {
                dims.add(f);
            }
        }
        return dims;
    }

    /** Distinct works per group (whole) or Σ author shares (fractional). */
    static Metric.Result count(Ctx c, WorkScope ws, List<String> dims) {
        boolean frac = WorkQueries.fractional(c, ws);
        List<Map<String, Object>> rows = WorkQueries.aggregate(c, ws, dims, "count(*) AS works, sum(g.share) AS frac", "");
        for (Map<String, Object> r : rows) {
            Object v = frac ? (r.get("frac") == null ? BigDecimal.ZERO : r.get("frac")) : r.get("works");
            r.remove("works");
            r.remove("frac");
            r.put("value", v);
        }
        return new Metric.Result(rows, meta("counting", frac ? "fractional" : "whole", "set", c.o().set()));
    }

    static Metric.Drill drill(Ctx c, WorkScope ws) {
        return WorkQueries.drill(c, ws, "", "", WorkQueries.fractional(c, ws) ? "share" : null,
                "w.year DESC NULLS LAST, w.work_id", c.scope.named());
    }

    static WorkScope base(Ctx c, String extraCondition) {
        return new WorkScope("w.eligible" + extraCondition, false, YearMode.PUB_YEAR, false);
    }

    static String indexExists(Ctx c, String condition) {
        return " AND EXISTS (SELECT 1 FROM " + c.t("work_index") + " xi3 WHERE xi3.work_id = w.work_id AND (" + condition + "))";
    }

    private static Metric countMetric(Metric.Def def, java.util.function.Function<Ctx, WorkScope> scope) {
        return Defs.metric(def, c -> count(c, scope.apply(c), dims(c, def)), c -> drill(c, scope.apply(c)));
    }

    // ------------------------------------------------------------------ registry

    static void register(List<Metric> out) {

        out.add(countMetric(m("pub.count").fam(PUB).set("E1").dims(WORK_DIMS).filters(WORK_FILTERS).drill()
                .label("Yayın sayısı", "Number of publications", "Nəşrlərin sayı")
                .desc("Onaylı, geri çekilmemiş ve kaynakta kaldırılmamış tekil eserler (E1 varsayılan). Yıl filtresi yayın yılına uygulanır; ortak eser her düzeyde bir kez sayılır.",
                        "Approved, non-retracted distinct works not removed at source (E1 by default). The year filter applies to the publication year; a co-authored work counts once at every level.",
                        "Təsdiqlənmiş, geri çağırılmamış və mənbədə silinməmiş unikal əsərlər (standart E1). İl filtri nəşr ilinə tətbiq olunur; birgə əsər hər səviyyədə bir dəfə sayılır.")
                .build(), c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("pub.count.byType").fam(PUB).set("E1").dims(WORK_DIMS).forced("type").filters(WORK_FILTERS).drill()
                .label("Türe göre yayın", "Publications by type", "Növə görə nəşrlər")
                .desc("Eser türü referans listesine göre tekil eser sayısı.", "Distinct works per type of work (reference list).",
                        "Əsər növü üzrə unikal əsərlərin sayı (istinad siyahısı).").build(), c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("pub.trend.byType").fam(PUB).set("E1").dims(WORK_DIMS).forced("year", "type").filters(WORK_FILTERS).drill()
                .label("Yıllara ve türe göre yayın", "Publications by year and type", "İllərə və növə görə nəşrlər")
                .desc("Yayın yılı ve eser türüne göre tekil eser sayısı.", "Distinct works by publication year and type.",
                        "Nəşr ili və əsər növü üzrə unikal əsərlər.").build(), c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("pub.byUnit").fam(PUB).set("E1").dims(WORK_DIMS).forced("unit").filters(WORK_FILTERS).drill()
                .label("Birime göre yayın", "Publications by unit", "Bölmələrə görə nəşrlər")
                .desc("Tam sayımda ortak eser her alt birimde ayrı sayılır, üst toplam tekildir. Kesirli sayımda alt birimler ile 'doğrudan bağlı' ve 'atanmamış' kovalarının toplamı üst birime eşittir.",
                        "Whole counting: a joint work counts in each sub-unit, the parent total is distinct. Fractional counting: sub-units plus the 'direct' and 'unassigned' buckets sum to the parent.",
                        "Tam sayımda birgə əsər hər alt bölmədə ayrıca sayılır, üst cəm unikaldır. Kəsrli sayımda alt bölmələr və 'birbaşa' və 'təyin edilməmiş' qrupları üst bölməyə bərabərdir.")
                .build(), c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("pub.byTitle").fam(PUB).set("E1").dims(WORK_DIMS).forced("title").filters(WORK_FILTERS).drill()
                .label("Unvana göre yayın", "Publications by academic title", "Elmi ada görə nəşrlər")
                .desc("Yazarın yayın yılındaki akademik unvanına (kodlu) göre. Bir eser farklı unvanlı yazarlarda bir kez sayılır.",
                        "By the author's academic title (coded) in the publication year; a work counts once per title group.",
                        "Müəllifin nəşr ilindəki elmi adına (kodlu) görə; əsər hər qrupda bir dəfə sayılır.").build(),
                c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("pub.byLanguage").fam(PUB).set("E1").dims(WORK_DIMS).forced("language").filters(WORK_FILTERS).drill()
                .label("Dile göre yayın", "Publications by language", "Dilə görə nəşrlər")
                .desc("Eserin dil koduna göre.", "By language code of the work.", "Əsərin dil koduna görə.").build(),
                c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("oa.byStatus").fam(PUB).set("E1").dims(WORK_DIMS).forced("oa").filters(WORK_FILTERS).drill()
                .label("Açık erişim türüne göre yayın", "Publications by open access status", "Açıq giriş statusuna görə nəşrlər")
                .desc("Normalize açık erişim sözlüğü (gold, diamond, hybrid, bronze, green, closed, bilinmiyor).",
                        "Normalised open access vocabulary (gold, diamond, hybrid, bronze, green, closed, unknown).",
                        "Normallaşdırılmış açıq giriş lüğəti (gold, diamond, hybrid, bronze, green, closed, naməlum).").build(),
                c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("idx.distribution").fam(PUB).set("E1").dims(WORK_DIMS).forced("index").filters(WORK_FILTERS).drill()
                .label("İndeks dağılımı", "Index distribution", "İndeks bölgüsü")
                .desc("Bir eser birden çok indekste olabilir; satırlar örtüşür ve toplanmamalıdır.",
                        "A work can be in several indexes; rows overlap and must not be summed.",
                        "Əsər bir neçə indeksdə ola bilər; sətirlər üst-üstə düşür və toplanmamalıdır.").build(),
                c -> WorkScope.ELIGIBLE));

        out.add(countMetric(m("pub.count.indexed").fam(PUB).set("E1").dims(WORK_DIMS).filters(WORK_FILTERS).drill()
                .label("İndeksli yayın", "Indexed publications", "İndeksləşdirilmiş nəşrlər")
                .desc("Seçili indekslerden en az birinde olan tekil eser (seçim yoksa WoS Core veya Scopus).",
                        "Distinct works in at least one of the selected indexes (default: WoS Core or Scopus).",
                        "Seçilmiş indekslərdən ən azı birində olan unikal əsər (standart: WoS Core və ya Scopus).").build(),
                c -> c.f().indexes().isEmpty() ? base(c, indexExists(c, "xi3.wos_core OR xi3.index_code = 'core:scopus'"))
                        : WorkScope.ELIGIBLE));

        out.add(countMetric(m("idx.wosCore.count").fam(PUB).set("E1").dims(WORK_DIMS).filters(WORK_FILTERS).drill()
                .label("WoS Core indeksli yayın", "WoS Core-indexed publications", "WoS Core indeksli nəşrlər")
                .desc("Web of Science Core Collection edisyonlarından en az birinde olan eser.",
                        "Works in at least one Web of Science Core Collection edition.",
                        "Web of Science Core Collection nəşrlərindən ən azı birində olan əsər.").build(),
                c -> base(c, indexExists(c, "xi3.wos_core"))));
        out.add(countMetric(m("idx.scopus.count").fam(PUB).set("E1").dims(WORK_DIMS).filters(WORK_FILTERS).drill()
                .label("Scopus indeksli yayın", "Scopus-indexed publications", "Scopus indeksli nəşrlər").build(),
                c -> base(c, indexExists(c, "xi3.index_code = 'core:scopus'"))));
        out.add(countMetric(m("idx.trdizin.count").fam(PUB).set("E1").dims(WORK_DIMS).filters(WORK_FILTERS).drill()
                .label("TR Dizin indeksli yayın", "TR Dizin-indexed publications", "TR Dizin indeksli nəşrlər").build(),
                c -> base(c, indexExists(c, "xi3.index_code = 'tr:trdizin'"))));
        out.add(countMetric(m("idx.aak.count").fam(PUB).set("E1").dims(WORK_DIMS).filters(WORK_FILTERS).drill()
                .label("AAK listesindeki yayın", "Publications in the HAC list", "AAK siyahısındakı nəşrlər").build(),
                c -> base(c, indexExists(c, "xi3.index_code = 'az:aak'"))));

        // ---- shares and derived publication metrics
        Metric.Def shareArticles = m("pub.share.articles").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS)
                .filters(WORK_FILTERS).label("Dergi makalesi oranı", "Share of journal articles", "Jurnal məqalələrinin payı")
                .desc("Dergi makaleleri (makale, derleme) / tüm eserler.", "Journal articles (article, review) / all works.",
                        "Jurnal məqalələri (məqalə, icmal) / bütün əsərlər.").build();
        out.add(Defs.metric(shareArticles, c -> ratioMetric(c, WorkScope.ELIGIBLE.whole(), dims(c, shareArticles),
                "count(*) FILTER (WHERE w2.journal_article) AS num, count(*) AS den"), null));

        Metric.Def multi = m("pub.multiAuthor.share").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS)
                .filters(WORK_FILTERS).label("Çok yazarlı eser oranı", "Share of multi-author works", "Çoxmüəllifli əsərlərin payı")
                .desc("Kaynağın bildirdiği toplam yazar sayısı (dış yazarlar dahil) 1'den büyük olan eserlerin oranı.",
                        "Share of works whose source-reported author count (including external authors) exceeds 1.",
                        "Mənbənin bildirdiyi ümumi müəllif sayı (xarici müəlliflər daxil) 1-dən çox olan əsərlərin payı.").build();
        out.add(Defs.metric(multi, c -> ratioMetric(c, WorkScope.ELIGIBLE.whole(), dims(c, multi),
                "count(*) FILTER (WHERE w2.author_count > 1) AS num, count(*) AS den"), null));

        Metric.Def avg = m("pub.avgPerYear").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(List.of("unit", "type", "title"))
                .filters(WORK_FILTERS).label("Yıllık ortalama yayın", "Average publications per year", "İllik orta nəşr sayı")
                .desc("Aralıktaki yayın sayısı / aralıktaki yıl sayısı.", "Publications in the range / number of years in the range.",
                        "Aralıqdakı nəşrlər / aralıqdakı illərin sayı.").build();
        out.add(Defs.metric(avg, c -> {
            requireYearRange(c);
            int years = c.f().yearTo() - c.f().yearFrom() + 1;
            Metric.Result r = count(c, WorkScope.ELIGIBLE, dims(c, avg));
            r.rows().forEach(x -> x.put("value", Defs.ratio(x.get("value"), years)));
            r.meta().put("years", years);
            return r;
        }, null));

        Metric.Def peak = m("pub.peak").fam(PUB).set("E1").dims(List.of()).filters(WORK_FILTERS)
                .label("En çok yayın yapılan yıl", "Peak publication year", "Ən çox nəşr olunan il").build();
        out.add(Defs.metric(peak, c -> {
            Metric.Result r = count(c, WorkScope.ELIGIBLE, List.of("year"));
            Object max = r.rows().stream().filter(x -> x.get("year") != null).map(x -> Defs.dec(x.get("value")))
                    .max(Comparator.naturalOrder()).orElse(null);
            List<Map<String, Object>> rows = r.rows().stream()
                    .filter(x -> x.get("year") != null && max != null && Defs.dec(x.get("value")).compareTo((BigDecimal) max) == 0)
                    .toList();
            return new Metric.Result(new ArrayList<>(rows), r.meta());
        }, null));

        Metric.Def venue = m("pub.byVenue").fam(PUB).set("E1").dims(List.of("year")).forced("venue").filters(WORK_FILTERS).drill()
                .label("En çok yayın yapılan mecralar", "Most frequent venues", "Ən çox nəşr olunan nəşr orqanları")
                .desc("Normalize mecra adına göre tekil eser sayısı (ISSN ile).", "Distinct works per normalised venue name (with ISSN).",
                        "Normallaşdırılmış nəşr orqanı adına görə unikal əsərlər (ISSN ilə).").build();
        out.add(Defs.metric(venue, c -> {
            List<String> d = dims(c, venue);
            boolean frac = c.o().fractional();
            List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE, d,
                    "count(*) AS works, sum(g.share) AS frac, max(w2.venue_name) AS \"venueName\", max(w2.issn) AS issn",
                    " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id");
            rows.removeIf(r -> "UNKNOWN".equals(r.get("venue")));
            rows.forEach(r -> {
                r.put("value", frac ? r.get("frac") : r.get("works"));
                r.remove("works");
                r.remove("frac");
            });
            rows.sort(Comparator.comparing((Map<String, Object> r) -> Defs.dec(r.get("value"))).reversed()
                    .thenComparing(r -> String.valueOf(r.get("venue"))));
            int limit = c.o().limit() == null ? 20 : c.o().limit();
            return new Metric.Result(new ArrayList<>(rows.subList(0, Math.min(limit, rows.size()))),
                    meta("limit", limit, "counting", frac ? "fractional" : "whole"));
        }, c -> drill(c, WorkScope.ELIGIBLE)));

        Metric.Def researcher = m("pub.byResearcher").fam(PUB).set("E1").dims(List.of("year")).forced("person")
                .filters(WORK_FILTERS).drill().label("Araştırmacıya göre yayın", "Publications by researcher", "Tədqiqatçıya görə nəşrlər")
                .desc("Adlı tablo (A düzeyi); yalnız kapsam içindeki kişiler. Sıralama ölçütü değildir.",
                        "Named table (level A); only people within scope. Not an evaluation ranking.",
                        "Adlı cədvəl (A səviyyəsi); yalnız əhatə daxilindəki şəxslər. Qiymətləndirmə sıralaması deyil.").build();
        out.add(Defs.metric(researcher, c -> {
            Metric.Result r = count(c, WorkScope.ELIGIBLE, dims(c, researcher));
            r.rows().sort(Comparator.comparing((Map<String, Object> x) -> Defs.dec(x.get("value"))).reversed()
                    .thenComparing(x -> String.valueOf(x.get("person"))));
            return r;
        }, c -> drill(c, WorkScope.ELIGIBLE)));

        Metric.Def position = m("pub.authorship.position").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(List.of())
                .filters(WORK_FILTERS).label("Yazar pozisyonu", "Authorship position", "Müəllif mövqeyi")
                .desc("Kapsam içindeki bir kurum yazarının ilk, son veya sorumlu yazar olduğu eserlerin oranı (MAW sahip bloğu).",
                        "Share of works where an in-scope internal author is first, last or corresponding author.",
                        "Əhatə daxilindəki daxili müəllifin birinci, sonuncu və ya məsul müəllif olduğu əsərlərin payı.").build();
        out.add(Defs.metric(position, WorkMetrics::authorship, null));

        // ---- open science and impact
        Metric.Def oaShare = m("oa.share").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .coverage("open_access").label("Açık erişim oranı", "Open access share", "Açıq giriş payı")
                .desc("Açık erişim durumu bilinen eserler arasında açık olanların oranı; kapsama oranıyla.",
                        "Share of open works among works with a known open access status; with coverage.",
                        "Açıq giriş statusu məlum olan əsərlər arasında açıq olanların payı; əhatə ilə.").build();
        out.add(Defs.metric(oaShare, c -> {
            List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE.whole(), dims(c, oaShare),
                    "count(*) FILTER (WHERE w2.oa_open) AS open, count(w2.oa_open) AS known, count(*) AS works",
                    " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id");
            rows.forEach(r -> {
                r.put("value", Defs.ratio(r.get("open"), r.get("known")));
                r.put("coverage", Defs.ratio(r.get("known"), r.get("works")));
            });
            return new Metric.Result(rows, meta("coverage", rows.size() == 1 ? rows.getFirst().get("coverage") : null));
        }, null));

        out.add(fwci("impact.fwci.median", "percentile_cont(0.5) WITHIN GROUP (ORDER BY w2.fwci)",
                "FWCI medyanı", "Median FWCI", "FWCI medianı", true));
        out.add(fwci("impact.fwci.mean", "avg(w2.fwci)", "FWCI ortalaması (ikincil)", "Mean FWCI (secondary)", "Orta FWCI (ikinci dərəcəli)", true));
        out.add(fwci("impact.fwci.aboveOne", "(count(*) FILTER (WHERE w2.fwci > 1))::numeric / nullif(count(w2.fwci), 0)",
                "FWCI > 1 olan eser oranı", "Share of works with FWCI > 1", "FWCI > 1 olan əsərlərin payı", true));

        Metric.Def top10 = m("impact.top10.share").fam(PUB_CIT).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .coverage("citation_percentile").label("En çok atıf alan %10 payı", "Top 10% most cited share", "Ən çox istinad edilən 10%-in payı")
                .desc("OpenAlex atıf yüzdeliği ≥ 0,90 olan eserlerin, yüzdeliği bilinen eserlere oranı (OpenAlex).",
                        "Share of works with OpenAlex citation percentile ≥ 0.90 among works with a known percentile (OpenAlex).",
                        "OpenAlex istinad faizi ≥ 0,90 olan əsərlərin faizi məlum olanlara nisbəti (OpenAlex).").build();
        out.add(Defs.metric(top10, c -> {
            List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE.whole(), dims(c, top10),
                    "count(*) FILTER (WHERE w2.citation_percentile >= 0.9) AS top, count(w2.citation_percentile) AS covered, count(*) AS works",
                    " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id");
            rows.forEach(r -> {
                r.put("value", Defs.ratio(r.get("top"), r.get("covered")));
                r.put("coverage", Defs.ratio(r.get("covered"), r.get("works")));
            });
            return new Metric.Result(rows, meta("sources", List.of("OPENALEX")));
        }, null));

        // ---- SDG
        Metric.Def sdg = m("sdg.works").fam(PUB).set("E1").dims(WORK_DIMS).forced("sdg").filters(WORK_FILTERS).drill()
                .label("SDG başına eser", "Works per SDG", "DİM üzrə əsərlər")
                .desc("Kayıttaki SDG etiketlerine göre; bir eser birden çok amaçta olabilir, satırlar toplanmaz.",
                        "By the SDG labels stored on the work; a work can have several goals, rows are not additive.",
                        "Əsərdəki DİM etiketlərinə görə; əsər bir neçə məqsədə aid ola bilər, sətirlər toplanmır.").build();
        out.add(Defs.metric(sdg, c -> {
            Metric.Result r = count(c, WorkScope.ELIGIBLE, dims(c, sdg));
            r.rows().removeIf(x -> "NONE".equals(x.get("sdg")));
            return r;
        }, c -> drill(c, base(c, " AND cardinality(w.sdgs) > 0"))));

        Metric.Def sdgCov = m("sdg.coverage").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .label("SDG etiketli eser oranı", "Share of SDG-labelled works", "DİM etiketli əsərlərin payı").build();
        out.add(Defs.metric(sdgCov, c -> ratioMetric(c, WorkScope.ELIGIBLE.whole(), dims(c, sdgCov),
                "count(*) FILTER (WHERE cardinality(w2.sdgs) > 0) AS num, count(*) AS den"), null));

        // ---- quartiles
        Metric.Def qd = m("q.distribution").fam(PUB).set("E1").dims(WORK_DIMS).forced("quartile").filters(WORK_FILTERS).drill()
                .coverage("quartile").label("Çeyreklik dağılımı", "Quartile distribution", "Kvartil bölgüsü")
                .desc("Payda yalnız dergi makaleleri (makale, derleme). Q1–Q4, 'kaynakta var, çeyrekliği yok' (NONE), 'kaynakta yok' (NOT_IN_SOURCE) ve 'sınıflanmamış' ayrı gösterilir; yayın yılındaki en iyi kategori, vekil yıl işaretli.",
                        "Denominator: journal articles only (article, review). Q1–Q4, 'in source without quartile' (NONE), 'not in source' and 'unclassified' are separate; best category in the publication year, proxy years flagged.",
                        "Məxrəc yalnız jurnal məqalələridir. Q1–Q4, 'mənbədə var, kvartil yoxdur', 'mənbədə yoxdur' və 'təsnif olunmamış' ayrıca göstərilir; əvəzedici il işarələnir.").build();
        out.add(Defs.metric(qd, WorkMetrics::quartiles, c -> WorkQueries.drill(c, WorkScope.ELIGIBLE.journal().whole(),
                ", " + WorkQueries.quartileExpr(c, "w") + " AS quartile", "", null, "w.year DESC NULLS LAST, w.work_id",
                c.scope.named())));

        Metric.Def q12 = m("q.q1q2.share").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .label("Q1+Q2 oranı", "Q1+Q2 share", "Q1+Q2 payı")
                .desc("Q1 veya Q2 dergi makaleleri / tüm dergi makaleleri (seçili çeyreklik kaynağı).",
                        "Q1 or Q2 journal articles / all journal articles (selected quartile source).",
                        "Q1 və ya Q2 jurnal məqalələri / bütün jurnal məqalələri (seçilmiş kvartil mənbəyi).").build();
        out.add(Defs.metric(q12, c -> {
            Metric.Result r = ratioMetric(c, WorkScope.ELIGIBLE.journal().whole(), dims(c, q12),
                    "count(*) FILTER (WHERE g.x_quartile IN ('Q1', 'Q2')) AS num, count(*) AS den");
            r.meta().put("quartileSource", c.o().quartileSource());
            return r;
        }, null));

        Metric.Def proxy = m("q.proxyYear.share").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .label("Vekil yıl kullanım oranı", "Share of proxy-year quartiles", "Əvəzedici il kvartillərinin payı")
                .desc("Kaynakta çeyrekliği olan dergi makalelerinden vekil yıl kullanılanların oranı.",
                        "Share of journal articles with a quartile in the source that use a proxy year.",
                        "Mənbədə kvartili olan jurnal məqalələrindən əvəzedici il istifadə edilənlərin payı.").build();
        out.add(Defs.metric(proxy, c -> {
            Metric.Result r = ratioMetric(c, WorkScope.ELIGIBLE.journal().whole(), dims(c, proxy),
                    "count(*) FILTER (WHERE q2.proxy_year) AS num, count(q2.work_id) AS den", carriedQuartileJoin());
            r.meta().put("quartileSource", c.o().quartileSource());
            return r;
        }, null));
    }

    // ------------------------------------------------------------------ formulas

    /**
     * Replaces {@code LEFT JOIN work_quartile q2 ON … AND q2.source = <selected source>}: the quartile row of the selected
     * source is carried by the work core (g.x_qx = proxy flags, NULL = not in the source; §6.4).
     */
    static String carriedQuartileJoin() {
        return " CROSS JOIN LATERAL (SELECT CASE WHEN g.x_qx IS NOT NULL THEN g.work_id END AS work_id, "
                + "(g.x_qx & 1) = 1 AS proxy_year) q2";
    }

    static Metric.Result ratioMetric(Ctx c, WorkScope ws, List<String> dims, String select) {
        return ratioMetric(c, ws, dims, select, " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id");
    }

    static Metric.Result ratioMetric(Ctx c, WorkScope ws, List<String> dims, String select, String join) {
        List<Map<String, Object>> rows = WorkQueries.aggregate(c, ws, dims, select, join);
        rows.forEach(r -> {
            r.put("value", Defs.ratio(r.get("num"), r.get("den")));
            r.put("numerator", r.remove("num"));
            r.put("denominator", r.remove("den"));
        });
        return new Metric.Result(rows, meta());
    }

    private static Metric fwci(String code, String agg, String tr, String en, String az, boolean hideLowCoverage) {
        Metric.Def def = m(code).fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .coverage("fwci").label(tr, en, az)
                .desc("Yalnız OpenAlex FWCI değeri olan eserlerden; kapsama oranı eşiğin (%50) altındaysa değer gizlenir.",
                        "Only works with an OpenAlex FWCI; hidden when coverage is below the threshold (50%).",
                        "Yalnız OpenAlex FWCI dəyəri olan əsərlərdən; əhatə həddən (50%) aşağıdırsa dəyər gizlədilir.").build();
        return Defs.metric(def, c -> {
            List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE.whole(), WorkMetrics.dims(c, def),
                    agg + " AS v, count(w2.fwci) AS covered, count(*) AS works",
                    " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id");
            int hidden = 0;
            for (Map<String, Object> r : rows) {
                BigDecimal cov = Defs.ratio(r.get("covered"), r.get("works"));
                r.put("coverage", cov);
                Object v = r.remove("v");
                if (hideLowCoverage && (cov == null || cov.doubleValue() < c.settings.fwciMinCoverage())) {
                    r.put("value", null);
                    r.put("hidden", "coverage_below_threshold");
                    hidden++;
                } else {
                    r.put("value", v == null ? null : Defs.dec(v).setScale(4, java.math.RoundingMode.HALF_UP));
                }
            }
            return new Metric.Result(rows, meta("sources", List.of("OPENALEX"), "hiddenForCoverage", hidden,
                    "minCoverage", c.settings.fwciMinCoverage()));
        }, null);
    }

    private static Metric.Result authorship(Ctx c) {
        Sql s = new Sql().add("WITH ");
        WorkQueries.fa(s, c, WorkScope.ELIGIBLE.whole());
        s.add(" SELECT count(DISTINCT work_id) AS total, count(DISTINCT work_id) FILTER (WHERE is_first) AS first, "
                + "count(DISTINCT work_id) FILTER (WHERE is_last) AS last, "
                + "count(DISTINCT work_id) FILTER (WHERE is_corresponding) AS corresponding FROM fa");
        Map<String, Object> r = c.jdbc.queryForMap(s.toString(), s.params());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String role : List.of("first", "last", "corresponding")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", role);
            m.put("works", r.get(role));
            m.put("value", Defs.ratio(r.get(role), r.get("total")));
            rows.add(m);
        }
        return new Metric.Result(rows, meta("denominator", r.get("total")));
    }

    static final List<String> BUCKETS = List.of("Q1", "Q2", "Q3", "Q4", "NONE", "UNCLASSIFIED", "NOT_IN_SOURCE");

    private static Metric.Result quartiles(Ctx c) {
        List<String> dims = new ArrayList<>(c.q.groupBy());
        dims.remove("quartile");
        dims.add("quartile");
        List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE.journal().whole(), dims,
                "count(*) AS works, count(*) FILTER (WHERE q2.proxy_year) AS proxy", carriedQuartileJoin());
        List<String> buckets = new ArrayList<>(BUCKETS);
        if (c.o().official()) {
            buckets.add("PROXY_EXCLUDED");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        long proxyTotal = 0;
        for (var e : Defs.groups(rows, dims, "quartile").entrySet()) {
            Map<String, Map<String, Object>> byBucket = new HashMap<>();
            long total = 0;
            for (Map<String, Object> r : e.getValue()) {
                byBucket.put(String.valueOf(r.get("quartile")), r);
                total += Defs.lng(r.get("works"));
            }
            for (String b : buckets) {
                Map<String, Object> r = new LinkedHashMap<>();
                int i = 0;
                for (String d : dims) {
                    if (!d.equals("quartile")) {
                        r.put(d, e.getKey().get(i++));
                    }
                }
                Map<String, Object> src = byBucket.get(b);
                long works = src == null ? 0 : Defs.lng(src.get("works"));
                long px = src == null ? 0 : Defs.lng(src.get("proxy"));
                proxyTotal += px;
                r.put("quartile", b);
                r.put("value", works);
                r.put("share", Defs.ratio(works, total));
                r.put("proxyYear", px);
                out.add(r);
            }
        }
        return new Metric.Result(out, meta("quartileSource", c.o().quartileSource(), "denominator", "journal_articles",
                "proxyYearWorks", proxyTotal, "official", c.o().official()));
    }

    static Set<String> requireYearlySource(Ctx c) {
        if (!QuerySpec.YEARLY_SOURCES.contains(c.o().citationSource())) {
            throw new DomainException.Invalid("source_without_yearly_series", c.o().citationSource());
        }
        return QuerySpec.YEARLY_SOURCES;
    }
}
