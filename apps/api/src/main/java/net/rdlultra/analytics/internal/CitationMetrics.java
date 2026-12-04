package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.internal.Metric.ValueUnit;
import net.rdlultra.analytics.internal.WorkQueries.WorkScope;
import net.rdlultra.analytics.internal.WorkQueries.YearMode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static net.rdlultra.analytics.internal.Defs.*;

/**
 * Citation metrics (§2.6, §4.3). Every value carries exactly one source label: sources are never
 * summed or averaged (type-level rule: queries always bind a single {@code source}).
 */
final class CitationMetrics {

    private CitationMetrics() {
    }

    /** Citations of the selected source for g (carried from the work core, §6.4): cc.work_id NULL = not in the source. */
    private static String citJoin(Ctx c) {
        return WorkQueries.citationJoin("cc");
    }

    /** The same join for drill lists (alias w = the work row). */
    private static String citJoinDrill(Ctx c) {
        return " LEFT JOIN " + c.t("work_citation") + " cc ON cc.work_id = w.work_id AND cc.source = "
                + Sql.code(c.o().citationSource());
    }

    static Metric.Result toWorks(Ctx c, List<String> dims) {
        boolean frac = c.o().fractional();
        List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE, dims,
                "count(*) AS works, count(cc.work_id) AS covered, coalesce(sum(cc.citations), 0) AS cit, "
                        + "coalesce(sum(cc.citations * g.share), 0) AS citfrac", citJoin(c));
        for (Map<String, Object> r : rows) {
            r.put("value", frac ? r.get("citfrac") : r.get("cit"));
            r.put("coverage", Defs.ratio(r.get("covered"), r.get("works")));
            r.remove("cit");
            r.remove("citfrac");
        }
        return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource()),
                "selfCitations", "not_excluded", "counting", frac ? "fractional" : "whole"));
    }

    static Metric.Drill toWorksDrill(Ctx c) {
        return WorkQueries.drill(c, WorkScope.ELIGIBLE, ", cc.citations", citJoinDrill(c),
                "citations", "cc.citations DESC NULLS LAST, w.work_id", c.scope.named());
    }

    static void register(List<Metric> out) {
        Metric.Def toWorks = m("cit.toWorks").fam(PUB_CIT).set("E1").unit(ValueUnit.CITATIONS).dims(WORK_DIMS)
                .filters(WORK_FILTERS).drill().coverage("citation_source")
                .label("Esere yapılan atıf", "Citations to works", "Əsərlərə istinadlar")
                .desc("Kümedeki eserlerin seçili kaynakta bugüne kadar aldığı atıfların toplamı. Kaynak başına en büyük kayıt; kaynaklar toplanmaz. Öz-atıflar düşülmemiştir.",
                        "Sum of the citations the works in the set have received to date in the selected source (maximum record per source; sources are never added). Self-citations are not excluded.",
                        "Seçilmiş mənbədə əsərlərin bu günə qədər aldığı istinadların cəmi; mənbələr toplanmır. Özünəistinadlar çıxılmayıb.").build();
        out.add(Defs.metric(toWorks, c -> toWorks(c, WorkMetrics.dims(c, toWorks)), CitationMetrics::toWorksDrill));

        Metric.Def cohort = m("cit.cohortByPubYear").fam(PUB_CIT).set("E1").unit(ValueUnit.CITATIONS).dims(WORK_DIMS)
                .forced("year").filters(WORK_FILTERS).drill().label("Yayın yılı kohortuna göre atıf",
                        "Citations by publication-year cohort", "Nəşr ili kohortuna görə istinadlar")
                .desc("Her yayın yılının eserlerinin bugüne kadar aldığı atıf (seçili kaynak).",
                        "Citations received to date by the works of each publication year (selected source).",
                        "Hər nəşr ilinin əsərlərinin bu günə qədər aldığı istinadlar (seçilmiş mənbə).").build();
        out.add(Defs.metric(cohort, c -> toWorks(c, WorkMetrics.dims(c, cohort)), CitationMetrics::toWorksDrill));

        Metric.Def received = m("cit.receivedInYear").fam(PUB_CIT).set("E1").unit(ValueUnit.CITATIONS)
                .dims(List.of("year", "unit", "title", "type")).filters(WORK_FILTERS).drill()
                .label("Yıl içinde alınan atıf", "Citations received in year", "İl ərzində alınan istinadlar")
                .desc("Yıllık seriden: Y yılında alınan atıflar. Yalnız WoS ve OpenAlex. Yıl filtresi atıfın alındığı yıla uygulanır; eser kümesi yayın yılından bağımsızdır.",
                        "From the yearly series: citations received in year Y. WoS and OpenAlex only. The year filter applies to the citing year; the work set is not restricted by publication year.",
                        "İllik seriyadan: Y ilində alınan istinadlar. Yalnız WoS və OpenAlex. İl filtri istinad ilinə tətbiq olunur.").build();
        out.add(Defs.metric(received, CitationMetrics::received, CitationMetrics::receivedDrill));

        Metric.Def perWork = m("cit.perWork").fam(PUB_CIT).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS)
                .filters(WORK_FILTERS).coverage("citation_source")
                .label("Eser başına atıf", "Citations per work", "Əsər başına istinad")
                .desc("Esere yapılan atıf / aynı kaynakta indeksli (atıf değeri bilinen) eser sayısı; aynı küme, aynı kaynak.",
                        "Citations to works / works indexed in the same source (citation value known); same set, same source.",
                        "Əsərlərə istinadlar / eyni mənbədə indeksləşdirilmiş əsərlər; eyni küme, eyni mənbə.").build();
        out.add(Defs.metric(perWork, c -> {
            boolean frac = c.o().fractional();
            List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE, WorkMetrics.dims(c, perWork),
                    "count(*) AS works, count(cc.work_id) AS covered, coalesce(sum(cc.citations), 0) AS cit, "
                            + "coalesce(sum(cc.citations * g.share), 0) AS citfrac, "
                            + "coalesce(sum(g.share) FILTER (WHERE cc.work_id IS NOT NULL), 0) AS covfrac", citJoin(c));
            for (Map<String, Object> r : rows) {
                r.put("value", frac ? Defs.ratio(r.get("citfrac"), r.get("covfrac")) : Defs.ratio(r.get("cit"), r.get("covered")));
                r.put("coverage", Defs.ratio(r.get("covered"), r.get("works")));
                r.put("citations", frac ? r.get("citfrac") : r.get("cit"));
                r.remove("cit");
                r.remove("citfrac");
                r.remove("covfrac");
            }
            return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource())));
        }, null));

        Metric.Def h = m("cit.hIndex.institution").fam(PUB_CIT).set("E1").unit(ValueUnit.INDEX)
                .dims(List.of("unit", "title", "type", "year")).filters(WORK_FILTERS).drill()
                .label("Kurumsal h-indeksi", "Institutional h-index", "Təşkilati h-indeks")
                .desc("Kümedeki eserlerin seçili kaynaktaki atıflarından Ultra'da hesaplanır (h eser en az h atıf).",
                        "Computed in Ultra from the selected source's citations of the works in the set (h works with at least h citations).",
                        "Kümedəki əsərlərin seçilmiş mənbədəki istinadlarından Ultra-da hesablanır.").build();
        out.add(Defs.metric(h, c -> hIndex(c, WorkMetrics.dims(c, h)), CitationMetrics::toWorksDrill));

        Metric.Def top = m("cit.topWorks").fam(PUB_CIT).set("E1").unit(ValueUnit.CITATIONS).dims(List.of())
                .filters(WORK_FILTERS).drill().label("En çok atıf alan eserler", "Most cited works", "Ən çox istinad edilən əsərlər")
                .desc("Seçili kaynakta en çok atıf alan eserler (eser listesi; kişi sıralaması değildir).",
                        "Works with the most citations in the selected source (a list of works, not a ranking of people).",
                        "Seçilmiş mənbədə ən çox istinad edilən əsərlər.").build();
        out.add(Defs.metric(top, c -> {
            int limit = c.o().limit() == null ? 10 : c.o().limit();
            Ctx paged = c.with(new QuerySpec(c.q.metric(), c.f(), List.of(), c.o(), 0, limit));
            Metric.Drill d = WorkQueries.drill(paged, WorkScope.ELIGIBLE, ", cc.citations",
                    " JOIN " + c.t("work_citation") + " cc ON cc.work_id = w.work_id AND cc.source = " + Sql.code(c.o().citationSource()),
                    "citations", "cc.citations DESC, w.work_id", c.scope.named());
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map<String, Object> r : d.rows()) {
                Map<String, Object> m = new LinkedHashMap<>(r);
                m.put("value", r.get("citations"));
                rows.add(m);
            }
            return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource()), "limit", limit));
        }, CitationMetrics::toWorksDrill));

        Metric.Def cmp = m("cit.sourceComparison").fam(PUB_CIT).set("E1").unit(ValueUnit.CITATIONS)
                .dims(List.of("year", "unit", "type", "title")).filters(WORK_FILTERS)
                .label("Atıf kaynakları karşılaştırması", "Citation source comparison", "İstinad mənbələrinin müqayisəsi")
                .desc("Kaynaklar yan yana gösterilir; toplam satırı yoktur, kaynaklar toplanmaz.",
                        "Sources are shown side by side; there is no total row, sources are never added.",
                        "Mənbələr yan-yana göstərilir; cəm sətri yoxdur.").build();
        out.add(Defs.metric(cmp, CitationMetrics::comparison, null));
    }

    private static Metric.Result received(Ctx c) {
        WorkMetrics.requireYearlySource(c);
        List<String> dims = new ArrayList<>(c.q.groupBy());
        boolean byYear = dims.remove("year");
        Ctx noYear = c.with(new QuerySpec(c.q.metric(), c.f(), c.q.groupBy(), c.o(), c.q.page(), c.q.size()));
        Sql s = new Sql().add("WITH ");
        // only works with citations in the citing years can contribute (§6.4: avoids aggregating the whole career set)
        WorkScope cited = new WorkScope("w.eligible AND EXISTS (SELECT 1 FROM " + c.t("work_citation_year") + " cyx WHERE cyx.work_id = "
                + "w.work_id AND cyx.source = " + Sql.code(c.o().citationSource()) + " AND cyx.year BETWEEN " + c.yearFrom() + " AND "
                + c.yearTo() + ")", false, YearMode.NONE, false);
        WorkQueries.fa(s, noYear, cited);
        WorkQueries.g(s, noYear, dims);
        StringBuilder sel = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            sel.append("g.d").append(i).append(", ");
        }
        s.add(" SELECT " + sel + (byYear ? "cy.year::int AS cyear, " : "") + "coalesce(sum(cy.citations), 0) AS cit, "
                + "coalesce(sum(cy.citations * g.share), 0) AS citfrac FROM g JOIN " + c.t("work_citation_year")
                + " cy ON cy.work_id = g.work_id AND cy.source = " + Sql.code(c.o().citationSource())
                + " WHERE cy.year BETWEEN ? AND ?", c.yearFrom(), c.yearTo());
        int n = dims.size() + (byYear ? 1 : 0);
        if (n > 0) {
            s.add(" GROUP BY " + WorkQueries.positions(n) + " ORDER BY " + WorkQueries.positions(n));
        }
        List<Map<String, Object>> rows = WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
        boolean frac = c.o().fractional();
        for (Map<String, Object> r : rows) {
            if (byYear) {
                r.put("year", r.remove("cyear"));
            }
            r.put("value", frac ? r.get("citfrac") : r.get("cit"));
            r.remove("cit");
            r.remove("citfrac");
        }
        if (rows.isEmpty() && n == 0) {
            Map<String, Object> zero = new LinkedHashMap<>();
            zero.put("value", 0);
            rows.add(zero);
        }
        return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource()), "citingYears",
                List.of(c.yearFrom(), c.yearTo())));
    }

    private static Metric.Drill receivedDrill(Ctx c) {
        WorkMetrics.requireYearlySource(c);
        String join = " LEFT JOIN (SELECT cy.work_id, sum(cy.citations) AS cit FROM " + c.t("work_citation_year")
                + " cy WHERE cy.source = " + Sql.code(c.o().citationSource()) + " AND cy.year BETWEEN "
                + c.yearFrom() + " AND " + c.yearTo() + " GROUP BY cy.work_id) ry ON ry.work_id = w.work_id";
        return WorkQueries.drill(c, WorkScope.ELIGIBLE.years(YearMode.NONE), ", ry.cit AS citations", join, "citations",
                "ry.cit DESC NULLS LAST, w.work_id", c.scope.named());
    }

    private static Metric.Result hIndex(Ctx c, List<String> dims) {
        Sql s = new Sql().add("WITH ");
        WorkQueries.fa(s, c, WorkScope.ELIGIBLE.whole());
        WorkQueries.g(s, c, dims, List.of("cit"), false);
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            d.append(i == 0 ? "" : ", ").append("g.d").append(i);
        }
        String partition = dims.isEmpty() ? "" : "PARTITION BY " + d + " ";
        // works in the selected source only (carried citation value; §6.4)
        s.add(", h AS (SELECT " + (dims.isEmpty() ? "" : d + ", ") + "g.x_cit AS cit, row_number() OVER ("
                + partition + "ORDER BY g.x_cit DESC) AS rk FROM g WHERE g.x_cit IS NOT NULL)");
        StringBuilder hd = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            hd.append("d").append(i).append(", ");
        }
        s.add(" SELECT " + hd + "coalesce(max(rk) FILTER (WHERE cit >= rk), 0) AS h, count(*) AS covered FROM h");
        if (!dims.isEmpty()) {
            s.add(" GROUP BY " + WorkQueries.positions(dims.size()) + " ORDER BY " + WorkQueries.positions(dims.size()));
        }
        List<Map<String, Object>> rows = WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
        rows.forEach(r -> r.put("value", r.remove("h")));
        return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource()), "counting", "whole"));
    }

    private static Metric.Result comparison(Ctx c) {
        List<String> dims = new ArrayList<>(c.q.groupBy());
        Sql s = new Sql().add("WITH ");
        WorkQueries.fa(s, c, WorkScope.ELIGIBLE.whole());
        WorkQueries.g(s, c, dims);
        StringBuilder sel = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            sel.append("g.d").append(i).append(", ");
        }
        s.add(" SELECT " + sel + "cc.source, count(*) AS covered, sum(cc.citations) AS cit FROM g JOIN "
                + c.t("work_citation") + " cc ON cc.work_id = g.work_id GROUP BY " + WorkQueries.positions(dims.size() + 1)
                + " ORDER BY " + WorkQueries.positions(dims.size() + 1));
        List<Map<String, Object>> rows = WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
        // totals per group for coverage
        Sql t = new Sql().add("WITH ");
        WorkQueries.fa(t, c, WorkScope.ELIGIBLE.whole());
        WorkQueries.g(t, c, dims);
        t.add(" SELECT " + sel + "count(*) AS works FROM g" + (dims.isEmpty() ? "" : " GROUP BY "
                + WorkQueries.positions(dims.size())));
        Map<List<Object>, Long> totals = new LinkedHashMap<>();
        for (Map<String, Object> r : WorkQueries.rename(c.jdbc.queryForList(t.toString(), t.params()), dims)) {
            List<Object> key = new ArrayList<>();
            dims.forEach(dd -> key.add(r.get(dd)));
            totals.put(key, Defs.lng(r.get("works")));
        }
        for (Map<String, Object> r : rows) {
            List<Object> key = new ArrayList<>();
            dims.forEach(dd -> key.add(r.get(dd)));
            long works = totals.getOrDefault(key, 0L);
            r.put("value", r.get("cit"));
            r.put("citations", r.remove("cit"));
            r.put("perWork", Defs.ratio(r.get("citations"), r.get("covered")));
            r.put("coverage", Defs.ratio(r.get("covered"), works));
            r.put("works", works);
        }
        return new Metric.Result(rows, meta("note", "sources_not_additive"));
    }

    static BigDecimal zero() {
        return BigDecimal.ZERO;
    }
}
