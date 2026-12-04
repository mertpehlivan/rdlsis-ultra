package net.rdlultra.analytics.internal;

import net.rdlultra.analytics.internal.Metric.DataClass;
import net.rdlultra.analytics.internal.Metric.ValueUnit;
import net.rdlultra.analytics.internal.RecordMetrics.RecScope;
import net.rdlultra.analytics.internal.RecordMetrics.YearMode;
import net.rdlultra.analytics.internal.WorkQueries.WorkScope;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static net.rdlultra.analytics.internal.Defs.*;

/**
 * Remaining catalogue metrics of istatistik.md §4 (F6 completion): keywords, 3-year citation window, cited
 * share, international collaboration (OpenAlex countries only), staff degrees abroad, languages, gender of
 * managers (S2), funders, project partners, activity countries, grantors, scholarships, money conversion,
 * student origin, SDG activities, inventors and MAW reconciliation. Every formula sits on the shared SQL cores
 * (WorkQueries fa/g, RecordMetrics m/g, person-period facts) so scope, sets and filters apply identically.
 */
final class CatalogueMetrics {

    private CatalogueMetrics() {
    }

    static final String PROJECT_STARTED = " AND NOT r.cancelled";
    static final String GRADUATED_MAIN = " AND r.sub_type IS NOT NULL AND r.advisor_main AND r.end_date IS NOT NULL AND NOT r.ongoing"
            + " AND NOT r.cancelled";

    static void register(List<Metric> out) {
        works(out);
        staff(out);
        records(out);
        money(out);
        quality(out);
    }

    // ================================================================== works

    private static void works(List<Metric> out) {
        Metric.Def kw = m("pub.keywords").fam(PUB).set("E1").dims(List.of("year", "unit")).forced("keyword")
                .filters(WORK_FILTERS).drill()
                .label("Anahtar kelimeler", "Keywords", "Açar sözlər")
                .desc("Yazar anahtar kelimeleri normalize edilerek (küçük harf, boşluklar tekleştirilmiş) tekil eser sayısıyla; Keywords Plus ayrı tutulmadığından gösterilmez.",
                        "Author keywords, normalised (lower case, single spaces), with the number of distinct works; Keywords Plus is not stored and therefore not shown.",
                        "Müəllif açar sözləri normallaşdırılmış şəkildə unikal əsər sayı ilə; Keywords Plus saxlanmır.").build();
        out.add(Defs.metric(kw, c -> {
            Metric.Result r = WorkMetrics.count(c, WorkScope.ELIGIBLE, WorkMetrics.dims(c, kw));
            List<Map<String, Object>> rows = new ArrayList<>(r.rows());
            rows.removeIf(x -> "NONE".equals(x.get("keyword")));
            rows.sort(Comparator.comparing((Map<String, Object> x) -> dec(x.get("value"))).reversed()
                    .thenComparing(x -> String.valueOf(x.get("keyword"))));
            int limit = c.o().limit() == null ? 50 : c.o().limit();
            Map<String, Object> meta = new LinkedHashMap<>(r.meta());
            meta.put("limit", limit);
            meta.put("distinctKeywords", rows.size());
            meta.put("keywordsPlus", "not_stored");
            return new Metric.Result(new ArrayList<>(rows.subList(0, Math.min(limit, rows.size()))), meta);
        }, c -> WorkMetrics.drill(c, WorkMetrics.base(c, " AND cardinality(w.keywords) > 0"))));

        Metric.Def win = m("cit.window3y").fam(PUB_CIT).set("E1").unit(ValueUnit.RATIO)
                .dims(List.of("year", "unit", "title", "type")).filters(WORK_FILTERS).coverage("citation_yearly_series")
                .label("3 yıllık atıf penceresi (eser başına)", "3-year citation window (per work)", "3 illik istinad pəncərəsi (əsər başına)")
                .desc("Yayın yılı dahil 3 yıl içinde alınan atıfların, penceresi tamamlanmış ve seçili kaynakta yıllık serisi olan eserlere ortalaması (yalnız WoS ve OpenAlex). Pencere henüz dolmayan eserler ve serisi olmayan eserler kapsama dışıdır; kapsama oranı gösterilir.",
                        "Mean citations received in the publication year and the two following years, over works whose window is complete and which have a yearly series in the selected source (WoS and OpenAlex only). Works with an incomplete window or no series are outside the coverage, which is shown.",
                        "Nəşr ili daxil 3 il ərzində alınan istinadların, pəncərəsi tamamlanmış və illik seriyası olan əsərlər üzrə ortası (yalnız WoS və OpenAlex).").build();
        out.add(Defs.metric(win, CatalogueMetrics::window3y, null));

        Metric.Def cited = m("cit.citedShare").fam(PUB_CIT).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .coverage("citation_source")
                .label("Atıf alan eser oranı", "Share of cited works", "İstinad alan əsərlərin payı")
                .desc("Seçili kaynakta atıf değeri bilinen eserlerden en az bir atıf almış olanların oranı; öz-atıflar düşülmemiştir.",
                        "Share of works with at least one citation among works whose citation count is known in the selected source; self-citations are not excluded.",
                        "Seçilmiş mənbədə istinad sayı məlum olan əsərlərdən ən azı bir istinad alanların payı.").build();
        out.add(Defs.metric(cited, c -> {
            List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE.whole(), WorkMetrics.dims(c, cited),
                    "count(*) FILTER (WHERE cc.citations > 0) AS num, count(cc.work_id) AS den, count(*) AS works",
                    WorkQueries.citationJoin("cc"));
            rows.forEach(r -> {
                r.put("value", ratio(r.get("num"), r.get("den")));
                r.put("cited", r.remove("num"));
                r.put("covered", r.remove("den"));
                r.put("coverage", ratio(r.get("covered"), r.get("works")));
            });
            return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource()), "selfCitations", "not_excluded"));
        }, null));

        Metric.Def citStaff = m("cit.perStaff").fam(Set.of("pub", "cit", "staff")).set("E1").unit(ValueUnit.RATIO)
                .dims(List.of("unit")).filters(Set.of("year", "unit", "type", "index", "language", "oa", "quartile", "sdg"))
                .label("Öğretim elemanı başına atıf", "Citations per academic staff", "Akademik heyət üzvünə düşən istinad")
                .desc("Yıl aralığındaki eserlere seçili kaynakta yapılan atıf / aralığın son yılının 31 Aralık akademik kadrosu; kaynaklar toplanmaz.",
                        "Citations in the selected source to the works of the year range / academic staff on 31 December of the last year; sources are never added.",
                        "Aralıqdakı əsərlərə istinadlar / son ilin 31 dekabr akademik heyəti.").build();
        out.add(Defs.metric(citStaff, c -> {
            Metric.Result r = RecordMetrics.perStaff(c, d -> CitationMetrics.toWorks(c, d).rows(), WorkMetrics.dims(c, citStaff));
            r.meta().put("sources", List.of(c.o().citationSource()));
            r.meta().put("referenceDate", c.yearTo() + "-12-31");
            return r;
        }, null));

        Metric.Def topR = m("cit.topResearchers").fam(PUB_CIT).set("E1").unit(ValueUnit.CITATIONS).dims(List.of()).forced("person")
                .filters(WORK_FILTERS)
                .label("En çok atıf alan araştırmacılar", "Most cited researchers", "Ən çox istinad edilən tədqiqatçılar")
                .desc("Kişinin kümedeki eserlerinin seçili kaynaktaki atıf toplamı ve bu eserlerden hesaplanan h-indeksi; yanında kaynağın kendi profil değeri (kurum dışı eserleri de içerir, toplanmaz). Adlı tablo; değerlendirme sıralaması değildir.",
                        "Citations of the person's works in the set in the selected source and the h-index computed from them; next to it the source's own profile value (includes works outside the institution, never summed). Named table; not an evaluation ranking.",
                        "Şəxsin kümedəki əsərlərinin seçilmiş mənbədəki istinadları və h-indeksi; yanında mənbənin profil dəyəri.").build();
        out.add(Defs.metric(topR, CatalogueMetrics::topResearchers, null));

        Metric.Def self = m("cit.selfExcluded").fam(PUB_CIT).set("E1").unit(ValueUnit.CITATIONS).dims(List.of()).forced("person")
                .filters(Set.of("year", "unit", "person", "type", "title", "position"))
                .label("Öz-atıf hariç atıf (kaynak profili)", "Citations without self-citations (source profile)",
                        "Özünəistinadsız istinadlar (mənbə profili)")
                .desc("Yalnız kaynak sağlıyorsa: WoS profilindeki 'öz-atıflar hariç' toplam atıf. Profil değeri kurum dışı eserleri de içerir ve kişiler arasında toplanmaz. Kaynak sağlamıyorsa 'öz-atıflar düşülmemiştir' notu döner.",
                        "Only where the source provides it: the WoS profile's citations without self-citations. Profile values include works outside the institution and are never summed across people. Otherwise the result carries the note 'self-citations are not excluded'.",
                        "Yalnız mənbə təqdim etdikdə: WoS profilində özünəistinadsız istinadlar.").build();
        out.add(Defs.metric(self, CatalogueMetrics::selfExcluded, null));

        Metric.Def intl = m("collab.international.share").fam(PUB).set("E1").unit(ValueUnit.RATIO).dims(WORK_DIMS).filters(WORK_FILTERS)
                .coverage("countries")
                .label("Uluslararası iş birliği oranı", "International collaboration share", "Beynəlxalq əməkdaşlıq payı")
                .desc("Ülke bilgisi bilinen eserlerden kurum ülkesi dışında en az bir ülke adresi olanların oranı. Kaynak yalnız OpenAlex'tir (MAW ülke bilgisini yalnız OpenAlex için verir); kapsama oranı zorunludur, serbest metin adres ayrıştırılmaz.",
                        "Share of works with a known country list that have at least one address outside the institution's country. Source: OpenAlex only (MAW provides countries for OpenAlex records only); coverage is mandatory; free-text addresses are never parsed.",
                        "Ölkə məlumatı məlum olan əsərlərdən təşkilatın ölkəsindən kənar ən azı bir ölkə ünvanı olanların payı (yalnız OpenAlex).").build();
        out.add(Defs.metric(intl, c -> {
            String own = Sql.code(c.settings.institutionCountry());
            List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE.whole(), WorkMetrics.dims(c, intl),
                    "count(*) FILTER (WHERE EXISTS (SELECT 1 FROM unnest(w2.countries) AS xi(v) WHERE xi.v <> " + own + ")) AS intl, "
                            + "count(*) FILTER (WHERE cardinality(w2.countries) > 0) AS known, count(*) AS works",
                    " JOIN " + c.t("work") + " w2 ON w2.work_id = g.work_id");
            rows.forEach(r -> {
                r.put("value", ratio(r.get("intl"), r.get("known")));
                r.put("international", r.remove("intl"));
                r.put("coverage", ratio(r.get("known"), r.get("works")));
            });
            return new Metric.Result(rows, meta("sources", List.of("OPENALEX"), "institutionCountry", c.settings.institutionCountry(),
                    "coverage", rows.size() == 1 ? rows.getFirst().get("coverage") : null));
        }, null));

        Metric.Def countries = m("collab.countries").fam(PUB).set("E1").dims(List.of("year", "unit")).forced("country")
                .filters(WORK_FILTERS).drill()
                .label("İş birliği yapılan ülkeler", "Collaborating countries", "Əməkdaşlıq edilən ölkələr")
                .desc("Kurum ülkesi dışındaki her ülke için o ülkeden ortak adresi olan tekil eser sayısı (OpenAlex ülke bilgisi; ülkesi bilinmeyen eserler kapsama dışıdır). Satırlar örtüşür, toplanmaz.",
                        "For every country other than the institution's: distinct works with a co-author address there (OpenAlex countries; works without country data are outside the coverage). Rows overlap and are not additive.",
                        "Təşkilatın ölkəsindən başqa hər ölkə üçün ortaq ünvanlı unikal əsərlər (OpenAlex).").build();
        out.add(Defs.metric(countries, c -> {
            Metric.Result r = WorkMetrics.count(c, WorkScope.ELIGIBLE.whole(), WorkMetrics.dims(c, countries));
            String own = c.settings.institutionCountry();
            List<Map<String, Object>> rows = new ArrayList<>(r.rows());
            rows.removeIf(x -> "UNKNOWN".equals(x.get("country")) || own.equals(x.get("country")));
            rows.sort(Comparator.comparing((Map<String, Object> x) -> dec(x.get("value"))).reversed()
                    .thenComparing(x -> String.valueOf(x.get("country"))));
            Set<Object> distinct = new LinkedHashSet<>();
            rows.forEach(x -> distinct.add(x.get("country")));
            return new Metric.Result(rows, meta("sources", List.of("OPENALEX"), "institutionCountry", own,
                    "foreignCountries", distinct.size(), "note", "rows_not_additive"));
        }, c -> WorkMetrics.drill(c, WorkMetrics.base(c, " AND EXISTS (SELECT 1 FROM unnest(w.countries) AS xd(v) WHERE xd.v <> "
                + Sql.code(c.settings.institutionCountry()) + ")").whole())));
    }

    private static Metric.Result window3y(Ctx c) {
        WorkMetrics.requireYearlySource(c);
        int cur = c.currentYear();
        // carried per work (§6.4): year, citations in the source, "has a yearly series", citations received in [Y, Y+2]
        String covered = "(w2.year IS NOT NULL AND w2.year + 2 < " + cur + " AND cc.work_id IS NOT NULL"
                + " AND (cc.citations = 0 OR g.x_ys))";
        String join = " CROSS JOIN LATERAL (SELECT g.x_year AS year, g.x_win3 AS win) w2" + WorkQueries.citationJoin("cc");
        List<String> dims = new ArrayList<>(c.q.groupBy());
        List<Map<String, Object>> rows = WorkQueries.aggregate(c, WorkScope.ELIGIBLE.whole(), dims,
                "count(*) AS works, count(*) FILTER (WHERE " + covered + ") AS covered, "
                        + "count(*) FILTER (WHERE w2.year IS NOT NULL AND w2.year + 2 >= " + cur + ") AS incomplete, "
                        + "coalesce(sum(coalesce(w2.win, 0)) FILTER (WHERE " + covered + "), 0) AS citations", join);
        rows.forEach(r -> {
            r.put("value", ratio(r.get("citations"), r.get("covered")));
            r.put("coverage", ratio(r.get("covered"), r.get("works")));
            r.put("incompleteWindow", r.remove("incomplete"));
        });
        return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource()), "window", "publication year + 2",
                "lastCompleteWindowEnd", cur - 1, "coverage", rows.size() == 1 ? rows.getFirst().get("coverage") : null));
    }

    /** Latest source-profile observations (h_index, citations_total, …) of people for one MAW source. */
    static Map<UUID, Map<String, Object>> profiles(Ctx c, List<UUID> people, String source, List<String> metrics) {
        Map<UUID, Map<String, Object>> out = new HashMap<>();
        if (people.isEmpty() || source == null) {
            return out;
        }
        Sql s = new Sql().add("SELECT DISTINCT ON (person_id, metric) person_id, metric, value, coalesce(source_date, observed_at) AS at, "
                + "computed FROM metric_observation WHERE person_id = ANY(?::uuid[]) AND source = ?", Projector.array(people), source);
        s.in("metric", metrics);
        s.add(" ORDER BY person_id, metric, observed_at DESC");
        c.jdbc.query(s.toString(), rs -> {
            Map<String, Object> m = out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new LinkedHashMap<>());
            m.put(rs.getString(2), rs.getBigDecimal(3));
            m.put(rs.getString(2) + "_at", rs.getTimestamp(4) == null ? null : rs.getTimestamp(4).toInstant().toString());
            m.put(rs.getString(2) + "_computed", rs.getBoolean(5));
        }, s.params());
        return out;
    }

    /** MAW source of a citation source code (WOS_ALL has no profile). */
    static String profileSource(String citationSource) {
        return "WOS_ALL".equals(citationSource) ? null : citationSource;
    }

    private static Metric.Result topResearchers(Ctx c) {
        int limit = c.o().limit() == null ? 20 : c.o().limit();
        Sql s = new Sql().add("WITH ");
        WorkQueries.fa(s, c, WorkScope.ELIGIBLE.whole());
        // citations of the selected source are carried by the work core (fa.w_cit, §6.4)
        s.add(", pc AS (SELECT DISTINCT person_id, work_id, w_cit AS citations FROM fa), "
                + "rk AS (SELECT person_id, citations, row_number() OVER (PARTITION BY person_id ORDER BY citations DESC) AS r "
                + "FROM pc WHERE citations IS NOT NULL), "
                + "h AS (SELECT person_id, coalesce(max(r) FILTER (WHERE citations >= r), 0) AS h FROM rk GROUP BY person_id)");
        s.add(" SELECT pc.person_id, count(*) AS works, count(pc.citations) AS covered, coalesce(sum(pc.citations), 0) AS citations, "
                + "coalesce(max(h.h), 0) AS h FROM pc LEFT JOIN h ON h.person_id = pc.person_id GROUP BY pc.person_id "
                + "ORDER BY 4 DESC, pc.person_id LIMIT ?", limit);
        List<Map<String, Object>> raw = c.jdbc.queryForList(s.toString(), s.params());
        List<UUID> ids = raw.stream().map(r -> (UUID) r.get("person_id")).toList();
        String ps = profileSource(c.o().citationSource());
        Map<UUID, Map<String, Object>> prof = profiles(c, ids, ps, List.of("h_index", "citations_total"));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            UUID p = (UUID) r.get("person_id");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("person", p.toString());
            m.put("value", r.get("citations"));
            m.put("works", r.get("works"));
            m.put("covered", r.get("covered"));
            m.put("hIndex", r.get("h"));
            Map<String, Object> pr = prof.getOrDefault(p, Map.of());
            m.put("profileCitations", pr.get("citations_total"));
            m.put("profileHIndex", pr.get("h_index"));
            m.put("profileDate", pr.get("citations_total_at"));
            m.put("profileComputed", pr.get("citations_total_computed"));
            rows.add(m);
        }
        return new Metric.Result(rows, meta("sources", List.of(c.o().citationSource()), "limit", limit,
                "profileSource", ps, "profileNote", "source profile values include works outside the institution and are never summed",
                "notRanking", true));
    }

    private static Metric.Result selfExcluded(Ctx c) {
        Sql s = new Sql().add("WITH ");
        WorkQueries.fa(s, c, WorkScope.ELIGIBLE.whole());
        s.add(" SELECT DISTINCT person_id FROM fa ORDER BY person_id");
        List<UUID> people = c.jdbc.queryForList(s.toString(), UUID.class, s.params());
        Map<UUID, Map<String, Object>> prof = profiles(c, people, "WOS", List.of("citations_total", "citations_without_self"));
        List<Map<String, Object>> rows = new ArrayList<>();
        int provided = 0;
        for (UUID p : people) {
            Map<String, Object> pr = prof.get(p);
            if (pr == null) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("person", p.toString());
            m.put("value", pr.get("citations_without_self"));
            m.put("citationsTotal", pr.get("citations_total"));
            m.put("profileDate", pr.get("citations_total_at"));
            if (pr.get("citations_without_self") != null) {
                provided++;
            }
            rows.add(m);
        }
        return new Metric.Result(rows, meta("sources", List.of("WOS"), "level", "source_profile", "provided", provided,
                "note", provided == 0 ? "self_citations_not_provided_by_source" : "profile_level_values_never_summed"));
    }

    // ================================================================== staff (person × year facts)

    private static String ppDim(Ctx c, String d) {
        return switch (d) {
            case "year" -> "pp.year::int";
            case "unit" -> WorkQueries.unitBucket(c.scope, "pp.unit_path");
            case "title" -> "coalesce(pp.title_code, 'NONE')";
            case "position" -> "coalesce(pp.staff_position, 'NONE')";
            case "gender" -> "coalesce(pp.gender, 'UNKNOWN')";
            case "abroad" -> "CASE WHEN pp.degree_country IS NULL THEN 'UNKNOWN' WHEN pp.degree_country = "
                    + Sql.code(c.settings.institutionCountry()) + " THEN 'DOMESTIC' ELSE 'ABROAD' END";
            case "degreeLevel" -> "coalesce(pp.degree_level, 'NONE')";
            case "language" -> "fl.v";
            case "adminPosition" -> "ap.v";
            default -> throw new IllegalArgumentException(d);
        };
    }

    /** Person-period rows (one person counted once per group). Without a year dimension: the last year of the range. */
    static List<Map<String, Object>> persons(Ctx c, List<String> dims, String select, String population) {
        boolean byYear = dims.contains("year");
        Sql s = new Sql().add("SELECT ");
        for (int i = 0; i < dims.size(); i++) {
            s.add(ppDim(c, dims.get(i)) + " AS d" + i + ", ");
        }
        s.add(select + " FROM " + c.t("person_period") + " pp");
        if (dims.contains("language")) {
            s.add(" JOIN LATERAL unnest(pp.foreign_languages) AS fl(v) ON true");
        }
        if (dims.contains("adminPosition")) {
            s.add(" JOIN LATERAL unnest(pp.admin_positions) AS ap(v) ON true");
        }
        s.add(" WHERE " + population + " AND pp.year BETWEEN ? AND ?", byYear ? c.yearFrom() : c.yearTo(), c.yearTo());
        if (!c.f().titles().isEmpty()) {
            s.in("coalesce(pp.title_code, 'NONE')", c.f().titles());
        }
        if (!c.f().positions().isEmpty()) {
            s.in("coalesce(pp.staff_position, 'NONE')", c.f().positions());
        }
        s.add(c.scope.condition("pp.unit_path"));
        if (!dims.isEmpty()) {
            s.add(" GROUP BY " + WorkQueries.positions(dims.size()) + " ORDER BY " + WorkQueries.positions(dims.size()));
        }
        return WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
    }

    /** Adds share = value / Σ value of the same group without {@code part}; null when the group is empty. */
    private static void shares(List<Map<String, Object>> rows, List<String> dims, String part, Map<List<Object>, Long> totals) {
        for (Map<String, Object> r : rows) {
            List<Object> k = new ArrayList<>();
            dims.stream().filter(d -> !d.equals(part)).forEach(d -> k.add(r.get(d) instanceof Number n ? n.intValue() : r.get(d)));
            r.put("share", ratio(r.get("value"), totals.getOrDefault(k, 0L)));
            r.put("population", totals.getOrDefault(k, 0L));
        }
    }

    private static Map<List<Object>, Long> totals(List<Map<String, Object>> rows, List<String> dims) {
        Map<List<Object>, Long> out = new HashMap<>();
        for (Map<String, Object> r : rows) {
            List<Object> k = new ArrayList<>();
            dims.forEach(d -> k.add(r.get(d) instanceof Number n ? n.intValue() : r.get(d)));
            out.merge(k, lng(r.get("value")), Long::sum);
        }
        return out;
    }

    private static void staff(List<Metric> out) {
        Metric.Def abroad = m("staff.educationAbroad").fam(STAFF).unit(ValueUnit.PERSONS).dims(List.of("unit", "title", "year", "degreeLevel"))
                .forced("abroad").filters(STAFF_FILTERS)
                .label("Yurt dışında derece alan kadro", "Staff with a degree from abroad", "Xaricdə dərəcə almış heyət")
                .desc("Akademik kadroda (referans tarihinde) en yüksek derecesini kurum ülkesi dışında almış KİŞİ sayısı (kayıt sayısı değil). En yüksek derece derece düzeyi sırasına göre seçilir; ülkesi girilmemiş derece 'bilinmiyor'dur.",
                        "PERSONS (not records) of the academic staff on the reference date whose highest degree was awarded outside the institution's country. The highest degree follows the degree-level order; a degree without a country is 'unknown'.",
                        "Ən yüksək dərəcəsini təşkilatın ölkəsindən kənarda almış akademik heyət ŞƏXSLƏRİ (qeyd deyil).").build();
        out.add(Defs.metric(abroad, c -> {
            List<String> dims = WorkMetrics.dims(c, abroad);
            List<Map<String, Object>> rows = persons(c, dims, "count(DISTINCT pp.person_id) AS value", "pp.academic");
            List<String> rest = dims.stream().filter(d -> !d.equals("abroad")).toList();
            shares(rows, dims, "abroad", totals(rows, rest));
            return new Metric.Result(rows, meta("institutionCountry", c.settings.institutionCountry(), "counting", "persons",
                    "referenceDate", dims.contains("year") ? "31 December of each year" : c.yearTo() + "-12-31"));
        }, null));

        Metric.Def managers = m("staff.gender.managers").fam(STAFF).cls(DataClass.S2).unit(ValueUnit.PERSONS)
                .dims(List.of("unit", "year", "adminPosition")).forced("gender").filters(Set.of("year", "unit"))
                .sensitive("gender")
                .label("İdari görevlerde cinsiyet dağılımı", "Gender of managers", "İnzibati vəzifələrdə cinsə görə bölgü")
                .desc("Hassas (S2): referans tarihinde idari görev ataması (sistem rolü değil) olan kişilerin cinsiyet dağılımı; yalnız toplu, n < k hücreler ve tamamlayıcı hücreler gizlenir.",
                        "Sensitive (S2): gender of the people holding an administrative appointment (not a system role) on the reference date; aggregated only, cells with n < k and complementary cells are suppressed.",
                        "Həssas (S2): istinad tarixində inzibati vəzifəsi olan şəxslərin cinsə görə bölgüsü.").build();
        out.add(Defs.metric(managers, c -> new Metric.Result(persons(c, WorkMetrics.dims(c, managers),
                "count(DISTINCT pp.person_id) AS value", "cardinality(pp.admin_positions) > 0"),
                meta("population", "administrative_appointments_on_reference_date")), null));

        Metric.Def lang = m("staff.languages").fam(STAFF).unit(ValueUnit.PERSONS).dims(List.of("unit", "title", "year"))
                .forced("language").filters(STAFF_FILTERS)
                .label("Yabancı dil yeterliği", "Foreign language proficiency", "Xarici dil biliyi")
                .desc("Akademik kadroda ana dili olmayan bir dilde en az B2 düzeyi (herhangi bir becerisinde) veya sınav sonucu kayıtlı kişiler; dil başına kişi sayısı ve grubun akademik kadrosuna oranı. Dil kaydı tarihli olmadığı için güncel beyan kullanılır.",
                        "Academic staff with at least B2 (in any skill) or a recorded test result in a non-native language; persons per language and share of the group's academic staff. Language records are undated, so the current declaration is used.",
                        "Ana dili olmayan dildə ən azı B2 səviyyəsi və ya imtahan nəticəsi olan akademik heyət.").build();
        out.add(Defs.metric(lang, c -> {
            List<String> dims = WorkMetrics.dims(c, lang);
            List<Map<String, Object>> rows = persons(c, dims, "count(DISTINCT pp.person_id) AS value", "pp.academic");
            List<String> rest = dims.stream().filter(d -> !d.equals("language")).toList();
            shares(rows, dims, "language", totals(persons(c, rest, "count(DISTINCT pp.person_id) AS value", "pp.academic"), rest));
            return new Metric.Result(rows, meta("threshold", "B2 or exam", "note", "rows_not_additive"));
        }, null));

        Metric.Def table = m("staff.table").fam(Set.of("pub", "cit", "staff", "rec", "dq")).cls(DataClass.S1).unit(ValueUnit.MIXED)
                .dims(List.of()).forced("person").filters(Set.of("year", "unit", "title", "position"))
                .label("Araştırmacı tablosu", "Researcher table", "Tədqiqatçı cədvəli")
                .desc("Kapsamdaki her akademik personel için bir satır: unvan, birim, dönemdeki eser, indeksli eser, Q1+Q2, kaynak başına atıf ve h-indeksi (kümedeki eserlerden) ile kaynak profil değerleri, proje, danışmanlık, faaliyet, kimlik kapsaması ve son güncelleme. Satır sınırı yoktur; yüzdelik ve konum gösterilmez.",
                        "One row per academic staff member in scope: title, unit, works in the period, indexed works, Q1+Q2, citations and h-index per source (from the works in the set) with the source profile values, projects, supervision, activities, identifier coverage and last update. No row limit; no percentiles or positions.",
                        "Əhatədəki hər akademik işçi üçün bir sətir; sətir məhdudiyyəti yoxdur.").build();
        out.add(Defs.metric(table, PeopleTable::compute, null));
    }

    // ================================================================== records

    private static Metric countMetric(Metric.Def def, RecScope rs, boolean drill) {
        return Defs.metric(def, c -> RecordMetrics.count(c, rs, WorkMetrics.dims(c, def)),
                drill ? c -> RecordMetrics.drill(c, rs, false) : null);
    }

    private static void sortDesc(List<Map<String, Object>> rows, String tie) {
        rows.sort(Comparator.comparing((Map<String, Object> x) -> dec(x.get("value"))).reversed()
                .thenComparing(x -> String.valueOf(x.get(tie))));
    }

    private static void records(List<Metric> out) {
        RecScope active = new RecScope("PROJECT", PROJECT_STARTED, YearMode.ACTIVE_PROJECT);
        RecScope act = new RecScope("ACTIVITY", "", YearMode.ACTIVE_ACTIVITY);
        RecScope graduated = new RecScope("SUPERVISION", GRADUATED_MAIN, YearMode.END);
        RecScope grants = new RecScope("INTELLECTUAL_PROPERTY", " AND r.registration_date IS NOT NULL", YearMode.REGISTRATION);
        RecScope awards = new RecScope("AWARD", "", YearMode.EVENT);

        Metric.Def funder = m("prj.byFunder").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("funder").filters(REC_FILTERS).drill()
                .label("Fon kuruluşuna göre proje", "Projects by funder", "Maliyyə təşkilatına görə layihələr")
                .desc("Yürütülen projeler, fon kuruluşu kimliğine göre: ROR (kayıtta veya destek programı referansında), yoksa normalize kuruluş adı, yoksa program kodu. Alt-dize eşleşmesi yapılmaz.",
                        "Active projects by funder identity: ROR (on the record or on the funding programme reference), else the normalised funder name, else the programme code. No substring matching.",
                        "İcra olunan layihələr maliyyə təşkilatının kimliyinə görə (ROR, ad və ya proqram kodu).").build();
        out.add(Defs.metric(funder, c -> {
            List<Map<String, Object>> rows = RecordMetrics.aggregate(c, active, WorkMetrics.dims(c, funder),
                    "count(*) AS value, max(r2.funder_name) AS \"funderName\", max(r2.programme_code) AS programme",
                    " JOIN " + c.t("record") + " r2 ON r2.record_id = g.record_id");
            sortDesc(rows, "funder");
            return new Metric.Result(rows, meta("records", "distinct", "identity", "ror > name > programme"));
        }, c -> RecordMetrics.drill(c, active, false)));

        out.add(countMetric(m("prj.collaboration").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("collaboration")
                .filters(REC_FILTERS).drill()
                .label("Ortaklı projeler", "Projects with partners", "Tərəfdaşlı layihələr")
                .desc("Yürütülen projeler ortak kuruluşlarının ülkesine göre: uluslararası (kurum ülkesi dışında en az bir ortak), ulusal (ortak ülkeleri yalnız kurum ülkesi), ülkesi girilmemiş ortaklı ve ortaksız. Ortak listesi proje formundaki yapısal alandan okunur.",
                        "Active projects by the country of their partner organisations: international (at least one partner outside the institution's country), national (partner countries only the institution's), partners without a country, and no partners. Read from the structured partner field of the project form.",
                        "İcra olunan layihələr tərəfdaş təşkilatların ölkəsinə görə.").build(), active, true));

        Metric.Def byCountry = m("act.byCountry").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("country").filters(REC_FILTERS).drill()
                .label("Ülkeye göre faaliyet", "Activities by country", "Ölkəyə görə fəaliyyətlər")
                .desc("Faaliyetin ülke koduna göre (olay ve süreli kuralı); yabancı ülke sayısı ayrıca verilir, ülkesi boş olanlar 'bilinmiyor'dur.",
                        "By the activity's country code (event and ongoing rule); the number of foreign countries is given separately; empty country is 'unknown'.",
                        "Fəaliyyətin ölkə koduna görə; xarici ölkələrin sayı ayrıca verilir.").build();
        out.add(Defs.metric(byCountry, c -> {
            Metric.Result r = RecordMetrics.count(c, act, WorkMetrics.dims(c, byCountry));
            String own = c.settings.institutionCountry();
            Set<Object> foreign = new LinkedHashSet<>();
            r.rows().forEach(x -> {
                Object cc = x.get("country");
                x.put("foreign", !"UNKNOWN".equals(cc) && !own.equals(cc));
                if (Boolean.TRUE.equals(x.get("foreign"))) {
                    foreign.add(cc);
                }
            });
            return new Metric.Result(r.rows(), meta("records", "distinct", "institutionCountry", own, "foreignCountries", foreign.size()));
        }, c -> RecordMetrics.drill(c, act, false)));

        Metric.Def topAct = m("act.topContributors").fam(REC).unit(ValueUnit.RECORDS).dims(List.of()).forced("person")
                .filters(REC_FILTERS)
                .label("En çok faaliyet kaydı olan araştırmacılar", "Top contributors of scholarly activities",
                        "Ən çox elmi fəaliyyəti olan tədqiqatçılar")
                .desc("Dönemde aktif tekil faaliyet kaydı sayısı kişi başına (adlı tablo; değerlendirme sıralaması değildir).",
                        "Distinct activity records active in the period per person (named table; not an evaluation ranking).",
                        "Dövrdə aktiv unikal fəaliyyət qeydlərinin şəxs üzrə sayı.").build();
        out.add(Defs.metric(topAct, c -> {
            List<Map<String, Object>> rows = RecordMetrics.aggregate(c, act, List.of("person"), "count(*) AS value", "");
            sortDesc(rows, "person");
            int limit = c.o().limit() == null ? 20 : c.o().limit();
            return new Metric.Result(new ArrayList<>(rows.subList(0, Math.min(limit, rows.size()))), meta("limit", limit, "notRanking", true));
        }, null));

        Metric.Def grantor = m("award.byGrantor").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("grantor").filters(REC_FILTERS).drill()
                .label("Veren kuruluşa göre ödül", "Awards by awarding body", "Verən təşkilata görə mükafatlar")
                .desc("Ödül ve burslar veren kuruluşa göre: kuruluş listeden seçildiyse referans kodu (ÜİDR B.6 eşlemesi bu kodla yapılır), değilse normalize edilmiş ad. Grup ödülü bir kez sayılır.",
                        "Awards and scholarships by awarding body: the reference code when the body was selected from the list (ÜİDR B.6 uses this code), else the normalised name. A group award counts once.",
                        "Mükafat və təqaüdlər verən təşkilata görə (istinad kodu və ya normallaşdırılmış ad).").build();
        out.add(Defs.metric(grantor, c -> {
            List<Map<String, Object>> rows = RecordMetrics.aggregate(c, awards, WorkMetrics.dims(c, grantor),
                    "count(*) AS value, max(r2.grantor_name) AS \"grantorName\", max(r2.awarding_body) AS \"awardingBody\"",
                    " JOIN " + c.t("record") + " r2 ON r2.record_id = g.record_id");
            sortDesc(rows, "grantor");
            return new Metric.Result(rows, meta("records", "distinct"));
        }, c -> RecordMetrics.drill(c, awards, false)));

        out.add(countMetric(m("sup.internal").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("studentOrigin").filters(REC_FILTERS).drill()
                .label("Kurum içi / dışı öğrenci", "Internal and external students", "Daxili və xarici tələbələr")
                .desc("Mezun edilen tezler (asıl danışman), öğrencinin kurum içi olup olmadığına göre. Bilgi kayıttaki yapısal 'kurum içi öğrenci' alanından (kurum kimliği) gelir; ad veya kurum metni eşleştirilmez.",
                        "Graduated theses (main supervisor) by whether the student is internal. Taken from the structured 'internal student' field (institution identity); no name or institution-text matching.",
                        "Məzun edilən dissertasiyalar tələbənin daxili olub-olmamasına görə (struktur sahədən).").build(), graduated, true));

        Metric.Def topAdv = m("sup.topAdvisors").fam(REC).unit(ValueUnit.RECORDS).dims(List.of()).forced("person").filters(REC_FILTERS)
                .label("Danışman bazında tez sayıları", "Theses per supervisor", "Rəhbər üzrə dissertasiya sayı")
                .desc("Kişi başına dönemde mezun edilen (asıl danışman), eş danışmanlıkla mezun edilen ve referans tarihinde süren danışmanlıklar. Öğrenci adı içermez.",
                        "Per person: theses graduated in the period as main supervisor, as co-supervisor, and supervisions ongoing on the reference date. No student names.",
                        "Şəxs üzrə məzun edilən və davam edən dissertasiyalar.").build();
        out.add(Defs.metric(topAdv, c -> {
            Map<String, Map<String, Object>> by = new LinkedHashMap<>();
            for (Map<String, Object> r : RecordMetrics.aggregate(c, graduated, List.of("person"), "count(*) AS n", "")) {
                row(by, r).put("value", r.get("n"));
            }
            RecScope co = new RecScope("SUPERVISION", GRADUATED_MAIN.replace("r.advisor_main", "NOT r.advisor_main"), YearMode.END);
            for (Map<String, Object> r : RecordMetrics.aggregate(c, co, List.of("person"), "count(*) AS n", "")) {
                row(by, r).put("coSupervised", r.get("n"));
            }
            RecScope ongoing = new RecScope("SUPERVISION", " AND r.sub_type IS NOT NULL AND r.advisor_main AND NOT r.cancelled",
                    YearMode.ONGOING_AT);
            for (Map<String, Object> r : RecordMetrics.aggregate(c, ongoing, List.of("person"), "count(*) AS n", "")) {
                row(by, r).put("ongoing", r.get("n"));
            }
            List<Map<String, Object>> rows = new ArrayList<>(by.values());
            rows.forEach(r -> {
                r.putIfAbsent("value", 0L);
                r.putIfAbsent("coSupervised", 0L);
                r.putIfAbsent("ongoing", 0L);
            });
            sortDesc(rows, "person");
            int limit = c.o().limit() == null ? 20 : c.o().limit();
            return new Metric.Result(new ArrayList<>(rows.subList(0, Math.min(limit, rows.size()))), meta("limit", limit,
                    "studentNames", "not_included"));
        }, null));

        Metric.Def sdgAct = m("sdg.activities").fam(REC).unit(ValueUnit.RECORDS).dims(REC_DIMS).forced("sdg").filters(REC_FILTERS).drill()
                .label("SDG başına faaliyet", "Activities per SDG", "DİM üzrə fəaliyyətlər")
                .desc("Yayın dışı bilimsel faaliyetler (olay ve süreli kuralı) kayıttaki SDG etiketlerine göre; bir kayıt birden çok amaçta olabilir.",
                        "Non-publication scholarly activities (event and ongoing rule) by the SDG labels on the record; a record can have several goals.",
                        "Nəşrdənkənar elmi fəaliyyətlər DİM etiketlərinə görə.").build();
        out.add(Defs.metric(sdgAct, c -> {
            Metric.Result r = RecordMetrics.count(c, act, WorkMetrics.dims(c, sdgAct));
            r.rows().removeIf(x -> "NONE".equals(x.get("sdg")));
            return r;
        }, c -> RecordMetrics.drill(c, new RecScope("ACTIVITY", " AND cardinality(r.sdgs) > 0", YearMode.ACTIVE_ACTIVITY), false)));

        Metric.Def inventors = m("ip.inventors").fam(REC).unit(ValueUnit.PERSONS).dims(List.of("year", "unit", "title", "subType", "office"))
                .filters(REC_FILTERS)
                .label("Mucit sayısı (tescilli haklar)", "Inventors of granted rights", "Qeydiyyatlı hüquqların ixtiraçıları")
                .desc("Tescil yılı filtredeki yıllarda olan fikri haklarda yer alan tekil kurum içi mucit (kişi) sayısı; bir kişi her grupta bir kez sayılır.",
                        "Distinct internal inventors (persons) of rights registered in the range; a person counts once per group.",
                        "Qeydiyyat ili aralıqda olan hüquqların unikal daxili ixtiraçıları.").build();
        out.add(Defs.metric(inventors, c -> {
            List<String> dims = new ArrayList<>(WorkMetrics.dims(c, inventors));
            List<String> withPerson = new ArrayList<>(dims);
            withPerson.add("person");
            Map<List<Object>, Long> counts = new TreeMap<>(Comparator.comparing(Object::toString));
            for (Map<String, Object> r : RecordMetrics.aggregate(c, grants, withPerson, "count(*) AS n", "")) {
                counts.merge(RecordMetrics.key(r, dims), 1L, Long::sum);
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            counts.forEach((k, v) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                for (int i = 0; i < dims.size(); i++) {
                    m.put(dims.get(i), k.get(i));
                }
                m.put("value", v);
                rows.add(m);
            });
            if (rows.isEmpty() && dims.isEmpty()) {
                rows.add(new LinkedHashMap<>(Map.of("value", 0L)));
            }
            return new Metric.Result(rows, meta("counting", "persons"));
        }, null));

        Metric.Def teach = m("teach.table").fam(REC).cls(DataClass.S1).unit(ValueUnit.HOURS).dims(List.of()).forced("person")
                .filters(Set.of("year", "unit", "academicYear", "person", "title"))
                .label("Kişi bazında ders yükü", "Teaching load per person", "Şəxs üzrə dərs yükü")
                .desc("Her akademik yıl için kişi başına dönem haftalık saatleri (güz, bahar, yaz), yıllık değer (güz ve bahar ortalaması), ders ve öğrenci sayısı; tüm sütunlar aynı pencereden. Sıra yoğun (dense) sıralamadır ve yalnız planlama içindir, performans göstergesi değildir.",
                        "Per person and academic year: weekly hours per term (autumn, spring, summer), the annual value (mean of autumn and spring), courses and students; all columns from the same window. The rank is a dense ranking for planning only, not a performance indicator.",
                        "Şəxs və tədris ili üzrə semestr həftəlik saatları; bütün sütunlar eyni pəncərədən.").build();
        out.add(Defs.metric(teach, CatalogueMetrics::teachingTable, null));
    }

    private static Map<String, Object> row(Map<String, Map<String, Object>> by, Map<String, Object> r) {
        return by.computeIfAbsent(String.valueOf(r.get("person")), k -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("person", k);
            return m;
        });
    }

    private static Metric.Result teachingTable(Ctx c) {
        RecScope rs = RecordMetrics.teachingYears(c, new RecScope("TEACHING", "", YearMode.NONE));
        Sql s = RecordMetrics.mg(c, rs, List.of());
        s.add(" SELECT m.person_id::text AS person, r.academic_year, coalesce(r.semester_code, 'UNKNOWN') AS sem, "
                + "sum(coalesce(r.weekly_hours, 0)) AS load, count(DISTINCT r.record_id) AS courses, sum(r.student_count) AS students "
                + "FROM m JOIN " + c.t("record") + " r ON r.record_id = m.record_id WHERE m.record_id IN (SELECT record_id FROM g) "
                + "GROUP BY 1, 2, 3 ORDER BY 1, 2, 3");
        Map<String, Map<String, Object>> by = new LinkedHashMap<>();
        for (Map<String, Object> t : c.jdbc.queryForList(s.toString(), s.params())) {
            String key = t.get("person") + "|" + t.get("academic_year");
            Map<String, Object> r = by.computeIfAbsent(key, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("person", t.get("person"));
                m.put("academicYear", t.get("academic_year"));
                m.put("fall", BigDecimal.ZERO);
                m.put("spring", BigDecimal.ZERO);
                m.put("summer", BigDecimal.ZERO);
                m.put("courses", 0L);
                m.put("students", 0L);
                return m;
            });
            String col = switch (String.valueOf(t.get("sem"))) {
                case "core:fall" -> "fall";
                case "core:spring" -> "spring";
                case "core:summer" -> "summer";
                default -> "otherTerm";
            };
            r.put(col, dec(r.getOrDefault(col, BigDecimal.ZERO)).add(dec(t.get("load"))).setScale(2, RoundingMode.HALF_UP));
            r.put("courses", lng(r.get("courses")) + lng(t.get("courses")));
            r.put("students", lng(r.get("students")) + lng(t.get("students")));
            if (!"otherTerm".equals(col)) {
                r.put(col + "Taught", true);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>(by.values());
        for (Map<String, Object> r : rows) {
            int terms = (Boolean.TRUE.equals(r.remove("fallTaught")) ? 1 : 0) + (Boolean.TRUE.equals(r.remove("springTaught")) ? 1 : 0);
            r.remove("summerTaught");
            BigDecimal annual = terms == 0 ? null
                    : dec(r.get("fall")).add(dec(r.get("spring"))).divide(BigDecimal.valueOf(terms), 2, RoundingMode.HALF_UP);
            r.put("value", annual);
            r.put("annualPartial", terms == 1);
        }
        // dense ranking by annual value within each academic year (all columns from the same window)
        Map<Object, List<Map<String, Object>>> byYear = new LinkedHashMap<>();
        rows.forEach(r -> byYear.computeIfAbsent(r.get("academicYear"), k -> new ArrayList<>()).add(r));
        for (List<Map<String, Object>> l : byYear.values()) {
            List<BigDecimal> distinct = l.stream().map(r -> (BigDecimal) r.get("value")).filter(java.util.Objects::nonNull)
                    .distinct().sorted(Comparator.reverseOrder()).toList();
            l.forEach(r -> r.put("rank", r.get("value") == null ? null : distinct.indexOf((BigDecimal) r.get("value")) + 1));
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("academicYear")))
                .thenComparing(r -> r.get("rank") == null ? Integer.MAX_VALUE : (Integer) r.get("rank"))
                .thenComparing(r -> String.valueOf(r.get("person"))));
        return new Metric.Result(rows, meta("rule", "annual = mean(autumn, spring); summer excluded from annual; dense rank",
                "notRanking", true));
    }

    // ================================================================== money

    private static void money(List<Metric> out) {
        RecScope started = new RecScope("PROJECT", PROJECT_STARTED, YearMode.START);
        Metric.Def tryEq = m("prj.budget.tryEquivalent").fam(Set.of("rec", "fx")).cls(DataClass.S1).budget().unit(ValueUnit.MONEY)
                .dims(List.of("year", "unit", "funderClass", "subType")).forced("currency").filters(REC_FILTERS).drill()
                .label("Proje bütçesi (kurum para birimi karşılığı)", "Project budget (base-currency equivalent)",
                        "Layihə büdcəsi (əsas valyuta ekvivalenti)")
                .desc("Başlayan projelerin bütçesi para birimi başına toplanır ve başlangıç yılının kur tablosundaki değeriyle kurum para birimine (TRY; AZ profilinde AZN) çevrilir. Kur kaynağı ve tarihi her satırda yazılır. Kuru olmayan para birimi-yıl çevrilmeden ayrıca raporlanır, hiçbir zaman düşürülmez.",
                        "Budgets of projects started in the range, summed per currency and converted into the base currency (TRY; AZN for the AZ profile) with the exchange-rate table value of the start year. Rate source and date are given on every row. A currency-year without a rate is reported unconverted, never dropped.",
                        "Başlanan layihələrin büdcəsi başlanğıc ilinin məzənnəsi ilə əsas valyutaya çevrilir; məzənnəsi olmayanlar ayrıca göstərilir.").build();
        out.add(Defs.metric(tryEq, c -> converted(c, started, WorkMetrics.dims(c, tryEq), "extract(year FROM r2.start_date)::int"),
                c -> RecordMetrics.drill(c, started, true)));

        RecScope scholarships = new RecScope("AWARD", " AND r.type_code = 'core:scholarship'", YearMode.EVENT);
        Metric.Def schol = m("scholarship.amount.byCurrency").fam(Set.of("rec", "fx")).cls(DataClass.S1).budget().unit(ValueUnit.MONEY)
                .dims(List.of("year", "unit", "grantor", "subType")).forced("currency").filters(REC_FILTERS).drill()
                .label("Burs tutarı (para birimi başına)", "Scholarship amounts by currency", "Valyuta üzrə təqaüd məbləğləri")
                .desc("Burs kayıtlarının tutarları para birimi başına (farklı para birimleri toplanmaz); kurum para birimi karşılığı kur tablosundan ayrı sütundadır. Tutarı girilmemiş burslar ayrıca sayılır.",
                        "Scholarship amounts per currency (currencies are never added); the base-currency equivalent from the exchange-rate table is a separate column. Scholarships without an amount are counted separately.",
                        "Təqaüd məbləğləri valyuta üzrə; əsas valyuta ekvivalenti ayrıca sütundadır.").build();
        out.add(Defs.metric(schol, c -> {
            Metric.Result r = converted(c, scholarships, WorkMetrics.dims(c, schol),
                    "extract(year FROM coalesce(r2.event_date, r2.start_date))::int");
            r.rows().forEach(x -> x.put("value", x.get("amount")));
            List<Map<String, Object>> missing = RecordMetrics.aggregate(c, scholarships, List.of(), "count(*) AS n",
                    " JOIN " + c.t("record") + " r3 ON r3.record_id = g.record_id AND (r3.amount IS NULL OR r3.currency IS NULL)");
            r.meta().put("withoutAmount", missing.getFirst().get("n"));
            return r;
        }, c -> RecordMetrics.drill(c, scholarships, true)));
    }

    /**
     * Money per currency (grouping key, never summed across currencies) with the base-currency equivalent of each
     * (currency, year) at that year's rate. value = converted amount; unconverted amounts and years stay visible.
     */
    static Metric.Result converted(Ctx c, RecScope rs, List<String> dimsWithCurrency, String yearExpr) {
        List<String> dims = new ArrayList<>(dimsWithCurrency);
        dims.remove("currency");
        Sql s = RecordMetrics.mg(c, rs, dims);
        StringBuilder sel = new StringBuilder();
        for (int i = 0; i < dims.size(); i++) {
            sel.append("g.d").append(i).append(", ");
        }
        s.add(" SELECT " + sel + "r2.currency AS currency, " + yearExpr + " AS ry, sum(r2.amount) AS amount, count(*) AS records FROM g JOIN "
                + c.t("record") + " r2 ON r2.record_id = g.record_id AND r2.amount IS NOT NULL AND r2.currency IS NOT NULL GROUP BY "
                + WorkQueries.positions(dims.size() + 2) + " ORDER BY " + WorkQueries.positions(dims.size() + 2));
        List<Map<String, Object>> raw = WorkQueries.rename(c.jdbc.queryForList(s.toString(), s.params()), dims);
        String base = c.settings.baseCurrency();
        Map<String, ExchangeRates.Rate> rates = ExchangeRates.rates(c.jdbc, base);
        Map<List<Object>, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        Map<List<Object>, Long> records = new HashMap<>();
        for (Map<String, Object> r : raw) {
            List<Object> k = RecordMetrics.key(r, dims);
            k.add(String.valueOf(r.get("currency")).strip());
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("currency", String.valueOf(r.get("currency")).strip());
            a.put("year", r.get("ry"));
            a.put("amount", r.get("amount"));
            groups.computeIfAbsent(k, x -> new ArrayList<>()).add(a);
            records.merge(k, lng(r.get("records")), Long::sum);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        List<Map<String, Object>> unconverted = new ArrayList<>();
        for (var e : groups.entrySet()) {
            ExchangeRates.Conversion conv = ExchangeRates.convert(e.getValue(), rates, base);
            ExchangeRates.CurrencyTotal t = conv.byCurrency().values().iterator().next();
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < dims.size(); i++) {
                row.put(dims.get(i), e.getKey().get(i));
            }
            row.put("currency", t.currency());
            row.put("amount", t.amount());
            row.put("value", t.converted().signum() == 0 && t.unconverted().signum() > 0 ? null : t.converted());
            row.put("convertedAmount", t.converted());
            row.put("unconvertedAmount", t.unconverted());
            row.put("missingRateYears", t.missingYears());
            row.put("rates", t.rates());
            row.put("baseCurrency", base);
            row.put("records", records.get(e.getKey()));
            rows.add(row);
            total = total.add(t.converted());
            if (t.unconverted().signum() > 0) {
                unconverted.add(Map.of("currency", t.currency(), "amount", t.unconverted(), "years", t.missingYears()));
            }
        }
        Map<String, Object> meta = meta("baseCurrency", base, "note", "currencies_not_additive_except_converted_values",
                "unconverted", unconverted);
        if (dims.isEmpty()) {
            meta.put("totalConverted", total);
        }
        return new Metric.Result(rows, meta);
    }

    // ================================================================== data quality

    private static void quality(List<Metric> out) {
        Metric.Def rec = m("dq.mawReconciliation").fam(Set.of("maw", "dq")).cls(DataClass.S1).unit(ValueUnit.PERSONS)
                .dims(List.of("unit")).filters(Set.of("unit")).drill()
                .label("MAW mutabakatı", "MAW reconciliation", "MAW uzlaşması")
                .desc("Gece işi (MAW'a çağrı yapmadan): araştırmacı başına Ultra'daki onaylı aktif eser sayısı ile son çekimde saklanan MAW toplamı karşılaştırılır; fark bekleyen gelen kutusu, reddedilenler, yalnız Ultra'da elle eklenenler, kural gereği dışlananlar ve birleşme bekleyenlerle açıklanır. Değer, açıklanamayan farkı olan kişi sayısıdır.",
                        "Nightly job (no MAW calls): per researcher, Ultra's confirmed active works are compared with the MAW total stored at the last harvest; the difference is explained by pending inbox, rejected, manual-only, excluded by rule and awaiting merge. The value is the number of people with an unexplained difference.",
                        "Gecə işi: Ultra-dakı təsdiqlənmiş əsərlər ilə son MAW cəmi müqayisə edilir; dəyər izah olunmayan fərqi olan şəxslərin sayıdır.").build();
        out.add(Defs.metric(rec, c -> {
            boolean byUnit = c.q.groupBy().contains("unit");
            String sql = "SELECT " + (byUnit ? WorkQueries.unitBucket(c.scope, "d.cur_unit_path") + " AS unit, " : "")
                    + "count(*) FILTER (WHERE x.status = 'UNEXPLAINED') AS value, count(*) AS persons, "
                    + "count(*) FILTER (WHERE x.status = 'MATCH') AS match, count(*) FILTER (WHERE x.status = 'EXPLAINED') AS explained, "
                    + "count(*) FILTER (WHERE x.status = 'NO_OVERVIEW') AS \"noOverview\", "
                    + "coalesce(sum(abs(x.unexplained)), 0) AS \"unexplainedWorks\", coalesce(sum(x.pending_inbox), 0) AS \"pendingInbox\", "
                    + "coalesce(sum(x.rejected), 0) AS rejected, coalesce(sum(x.manual_only), 0) AS \"manualOnly\", "
                    + "coalesce(sum(x.excluded_by_rule), 0) AS \"excludedByRule\", coalesce(sum(x.merge_pending), 0) AS \"mergePending\", "
                    + "max(x.computed_at) AS \"computedAt\" FROM analytics_maw_reconciliation x JOIN " + c.t("data_quality")
                    + " d ON d.person_id = x.person_id WHERE d.active" + c.scope.condition("d.cur_unit_path")
                    + (byUnit ? " GROUP BY 1 ORDER BY 1" : "");
            return new Metric.Result(c.jdbc.queryForList(sql), meta("source", "last stored MAW overview (no MAW calls)"));
        }, c -> {
            String where = " FROM analytics_maw_reconciliation x JOIN " + c.t("data_quality") + " d ON d.person_id = x.person_id "
                    + "JOIN person pe ON pe.id = x.person_id WHERE d.active AND x.status = 'UNEXPLAINED'" + c.scope.condition("d.cur_unit_path");
            Long total = c.jdbc.queryForObject("SELECT count(*)" + where, Long.class);
            List<Map<String, Object>> rows = c.jdbc.queryForList("SELECT x.person_id, btrim(pe.given_name || ' ' || pe.family_name) AS name, "
                    + "d.cur_unit_id AS unit_id, x.maw_total, x.ultra_total, x.manual_only, x.pending_inbox, x.rejected, x.excluded_by_rule, "
                    + "x.merge_pending, x.difference, x.unexplained, x.computed_at" + where
                    + " ORDER BY abs(x.unexplained) DESC, x.person_id LIMIT ? OFFSET ?", c.q.size(), c.q.page() * c.q.size());
            return new Metric.Drill(rows, total == null ? 0 : total, null);
        }));
    }
}
