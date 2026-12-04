package net.rdlultra.analytics.internal;

import net.rdlultra.access.Permission;
import net.rdlultra.shared.domain.LocalizedText;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Report centre catalogue (istatistik.md §5). A report is a list of parts; every part is one registry metric
 * evaluated through the query engine with the caller's grants (scope, class, named level, dashboards) — there
 * is no report-specific calculation. Named parts are the metric's own drill list. Official reports (R-RSM-*)
 * and the academic CV (R-ARS-03) have dedicated composers on top of the same metrics.
 */
final class ReportCatalog {

    enum Kind { METRICS, OFFICIAL_UIDR, OFFICIAL_KIDR, CV }

    /** Parameters of a run (all optional; the scope always comes from the session). */
    record Params(UUID unit, Integer yearFrom, Integer yearTo, String period, String counting, String citationSource,
                  String set, UUID person, String cvFormat, String style) {

        Map<String, Object> canonical() {
            Map<String, Object> m = new LinkedHashMap<>();
            put(m, "unit", unit);
            put(m, "yearFrom", yearFrom);
            put(m, "yearTo", yearTo);
            put(m, "period", period);
            put(m, "counting", counting);
            put(m, "citationSource", citationSource);
            put(m, "set", set);
            put(m, "person", person);
            put(m, "cvFormat", cvFormat);
            put(m, "style", style);
            return m;
        }

        private static void put(Map<String, Object> m, String k, Object v) {
            if (v != null) {
                m.put(k, v instanceof UUID ? v.toString() : v);
            }
        }

        static Params of(Map<String, Object> m) {
            Map<String, Object> p = m == null ? Map.of() : m;
            return new Params(uuid(p.get("unit")), integer(p.get("yearFrom")), integer(p.get("yearTo")), str(p.get("period")),
                    str(p.get("counting")), str(p.get("citationSource")), str(p.get("set")), uuid(p.get("person")),
                    str(p.get("cvFormat")), str(p.get("style")));
        }

        private static UUID uuid(Object o) {
            try {
                return o == null || String.valueOf(o).isBlank() ? null : UUID.fromString(String.valueOf(o));
            } catch (IllegalArgumentException e) {
                throw new net.rdlultra.shared.domain.DomainException.Invalid("invalid_parameter", "uuid");
            }
        }

        private static Integer integer(Object o) {
            if (o == null) {
                return null;
            }
            try {
                int v = o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
                if (v < 1900 || v > 2200) {
                    throw new NumberFormatException();
                }
                return v;
            } catch (NumberFormatException e) {
                throw new net.rdlultra.shared.domain.DomainException.Invalid("invalid_parameter", "year");
            }
        }

        private static String str(Object o) {
            return o == null || String.valueOf(o).isBlank() ? null : String.valueOf(o);
        }
    }

    /** One part: a registry metric with groupBy/options; named = the metric's drill list. */
    record Part(LocalizedText title, String metric, Map<String, Object> filters, List<String> groupBy, Map<String, Object> options,
                boolean named, String pivotRow, String pivotColumn) {
    }

    /**
     * How a report takes its period (published as {@code parameters.periodMode} so the web needs no report codes):
     * RANGE = yearFrom..yearTo (optionally from a frozen period), SINGLE_YEAR = one year ({@code yearTo}; yearFrom is
     * ignored), FROZEN_ONLY = a frozen period is required (official reports), NONE = no period (academic CV).
     */
    enum PeriodMode { RANGE, SINGLE_YEAR, FROZEN_ONLY, NONE }

    record Def(String code, String group, LocalizedText title, LocalizedText note, Set<Permission> requires, Kind kind,
               PeriodMode periodMode, Function<Params, List<Part>> parts) {

        /** Period mode from the kind: official reports need a frozen period, the CV has none, others take a range. */
        Def(String code, String group, LocalizedText title, LocalizedText note, Set<Permission> requires, Kind kind,
            Function<Params, List<Part>> parts) {
            this(code, group, title, note, requires, kind, switch (kind) {
                case OFFICIAL_UIDR, OFFICIAL_KIDR -> PeriodMode.FROZEN_ONLY;
                case CV -> PeriodMode.NONE;
                case METRICS -> PeriodMode.RANGE;
            }, parts);
        }

        /** Run parameters the report reads (besides the period): unit / counting / set / citationSource or CV options. */
        List<String> options() {
            return kind == Kind.CV ? List.of("person", "cvFormat", "style") : List.of("unit", "counting", "set", "citationSource");
        }
    }

    private ReportCatalog() {
    }

    static LocalizedText t(String tr, String en, String az) {
        return LocalizedText.of(tr, en, az);
    }

    /** Filters of a part: unit + year range of the run (nulls skipped). */
    static Map<String, Object> filters(Params p, Integer from, Integer to) {
        Map<String, Object> f = new HashMap<>();
        if (p.unit() != null) {
            f.put("unit", p.unit().toString());
        }
        if (from != null) {
            f.put("year", List.of(from, to == null ? from : to));
        }
        return f;
    }

    static Map<String, Object> options(Params p) {
        Map<String, Object> o = new HashMap<>();
        if (p.counting() != null) {
            o.put("counting", p.counting());
        }
        if (p.citationSource() != null) {
            o.put("citationSource", p.citationSource());
        }
        if (p.set() != null) {
            o.put("set", p.set());
        }
        if (p.period() != null) {
            o.put("period", p.period());
        }
        return o;
    }

    static Part part(LocalizedText title, String metric, Params p, List<String> groupBy) {
        return new Part(title, metric, filters(p, p.yearFrom(), p.yearTo()), groupBy, options(p), false, null, null);
    }

    static Part named(LocalizedText title, String metric, Params p) {
        return new Part(title, metric, filters(p, p.yearFrom(), p.yearTo()), List.of(), options(p), true, null, null);
    }

    static Part noYear(LocalizedText title, String metric, Params p, List<String> groupBy, boolean named) {
        return new Part(title, metric, filters(p, null, null), groupBy, options(p), named, null, null);
    }

    static final List<Def> ALL = List.of(
            new Def("R-ARS-01", "ARS", t("Araştırmacı kimlik kapsaması", "Researcher identifier coverage", "Tədqiqatçı identifikator əhatəsi"),
                    t("Eksik kimliği olan kişiler adlı listede yer alır.", "People with missing identifiers are listed by name.",
                            "Çatışmayan identifikatoru olan şəxslər adlı siyahıdadır."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, p -> List.of(
                    noYear(t("Kimlik türüne göre kapsama", "Coverage by identifier", "İdentifikator üzrə əhatə"), "dq.identifierCoverage", p, List.of(), false),
                    noYear(t("Birime göre kapsama", "Coverage by unit", "Bölmə üzrə əhatə"), "dq.identifierCoverage", p, List.of("unit"), false),
                    noYear(t("Kişi listesi (eksik kimlikler)", "People (missing identifiers)", "Şəxslər (çatışmayan identifikatorlar)"),
                            "dq.identifierCoverage", p, List.of(), true))),
            new Def("R-ARS-02", "ARS", t("Bilgi güncelleme denetimi", "Profile update audit", "Profil yeniləmə nəzarəti"),
                    t("Yalnız kişinin kendi düzenlemeleri sayılır (senkron güncellemeleri sayılmaz).",
                            "Only the person's own edits count (synchronisation updates do not).",
                            "Yalnız şəxsin öz düzəlişləri sayılır."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, p -> List.of(
                    noYear(t("Birime göre güncellenmeyen profil", "Stale profiles by unit", "Bölmə üzrə yenilənməyən profillər"), "dq.staleProfiles", p, List.of("unit"), false),
                    noYear(t("Uzun süredir güncellenmeyen profiller", "Profiles not updated recently", "Uzun müddət yenilənməyən profillər"),
                            "dq.staleProfiles", p, List.of(), true))),
            new Def("R-BRM-01", "BRM", t("Birim faaliyet raporu", "Unit activity report", "Bölmə fəaliyyət hesabatı"),
                    t("Tüm filtreler tüm bölümlere uygulanır.", "All filters apply to every section.", "Bütün filtrlər bütün bölmələrə tətbiq olunur."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, p -> List.of(
                    part(t("Akademik kadro", "Academic staff", "Akademik heyət"), "staff.academic.byTitle", p, List.of()),
                    part(t("Yayın sayısı", "Publications", "Nəşrlər"), "pub.count", p, List.of()),
                    part(t("Yıllara ve türe göre yayın", "Publications by year and type", "İllərə və növə görə nəşrlər"), "pub.trend.byType", p, List.of()),
                    part(t("İndeksli yayın", "Indexed publications", "İndeksləşdirilmiş nəşrlər"), "pub.count.indexed", p, List.of()),
                    part(t("Çeyreklik dağılımı", "Quartile distribution", "Kvartil bölgüsü"), "q.distribution", p, List.of()),
                    part(t("Esere yapılan atıf", "Citations to works", "Əsərlərə istinadlar"), "cit.toWorks", p, List.of()),
                    part(t("Açık erişim oranı", "Open access share", "Açıq giriş payı"), "oa.share", p, List.of()),
                    part(t("Başlayan proje", "Projects started", "Başlanan layihələr"), "prj.started", p, List.of()),
                    part(t("Yürütülen proje", "Active projects", "İcra olunan layihələr"), "prj.active", p, List.of()),
                    part(t("Proje bütçesi", "Project budgets", "Layihə büdcələri"), "prj.budget.byCurrency", p, List.of()),
                    part(t("Tescilli fikri haklar", "IP grants", "Qeydiyyatlı hüquqlar"), "ip.grants", p, List.of()),
                    part(t("Mezun edilen öğrenci", "Graduated students", "Məzunlar"), "sup.graduated", p, List.of()),
                    part(t("Türe göre faaliyet", "Activities by type", "Növə görə fəaliyyətlər"), "act.byType", p, List.of()),
                    part(t("Ödüller", "Awards", "Mükafatlar"), "award.count", p, List.of()),
                    part(t("SDG başına eser", "Works per SDG", "DİM üzrə əsərlər"), "sdg.works", p, List.of()))),
            new Def("R-BRM-02", "BRM", t("SDG raporu", "SDG report", "DİM hesabatı"),
                    t("Alt birimler dahildir, kesme yoktur.", "Sub-units included, no truncation.", "Alt bölmələr daxildir, kəsmə yoxdur."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, p -> List.of(
                    part(t("SDG etiketli eser oranı", "Share of SDG-labelled works", "DİM etiketli əsərlərin payı"), "sdg.coverage", p, List.of()),
                    part(t("SDG başına eser", "Works per SDG", "DİM üzrə əsərlər"), "sdg.works", p, List.of()),
                    part(t("SDG başına proje", "Projects per SDG", "DİM üzrə layihələr"), "sdg.projects", p, List.of()),
                    part(t("SDG başına faaliyet", "Activities per SDG", "DİM üzrə fəaliyyətlər"), "sdg.activities", p, List.of()),
                    named(t("SDG etiketli eserler (tam liste)", "SDG-labelled works (full list)", "DİM etiketli əsərlər"), "sdg.works", p))),
            new Def("R-BRM-03", "BRM", t("Faaliyet sayıları (birim × tür)", "Activity counts (unit × type)", "Fəaliyyət sayları (bölmə × növ)"),
                    t("Onaylı kayıtlar; olay ve süreli kuralı.", "Approved records; event and ongoing rule.", "Təsdiqlənmiş qeydlər."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, p -> List.of(
                    new Part(t("Birim × faaliyet türü", "Unit × activity type", "Bölmə × fəaliyyət növü"), "act.byType",
                            filters(p, p.yearFrom(), p.yearTo()), List.of("unit"), options(p), false, "unitLabel", "typeLabel"),
                    new Part(t("Birim × faaliyet grubu", "Unit × activity group", "Bölmə × fəaliyyət qrupu"), "act.byGroup",
                            filters(p, p.yearFrom(), p.yearTo()), List.of("unit"), options(p), false, "unitLabel", "group"))),
            new Def("R-ARC-01", "ARC", t("Projeler ve fon", "Projects and funding", "Layihələr və maliyyə"),
                    t("Tekil proje; para birimleri ayrı; fon sınıfı referans kodundan.", "Distinct projects; currencies separate; funder class from the reference code.",
                            "Unikal layihələr; valyutalar ayrıca."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, p -> List.of(
                    part(t("Başlayan proje", "Projects started", "Başlanan layihələr"), "prj.started", p, List.of()),
                    part(t("Yürütülen proje", "Active projects", "İcra olunan layihələr"), "prj.active", p, List.of()),
                    part(t("Tamamlanan proje", "Completed projects", "Tamamlanan layihələr"), "prj.completed", p, List.of()),
                    part(t("Fon sınıfına göre", "By funder class", "Maliyyə sinfinə görə"), "prj.byFunderClass", p, List.of()),
                    part(t("Fon kuruluşuna göre", "By funder", "Maliyyə təşkilatına görə"), "prj.byFunder", p, List.of()),
                    part(t("Role göre", "By role", "Rola görə"), "prj.byRole", p, List.of()),
                    part(t("Ortaklı projeler", "Projects with partners", "Tərəfdaşlı layihələr"), "prj.collaboration", p, List.of()),
                    part(t("Bütçe (para birimi başına)", "Budget by currency", "Valyuta üzrə büdcə"), "prj.budget.byCurrency", p, List.of()),
                    part(t("Bütçe (kurum para birimi karşılığı)", "Budget (base-currency equivalent)", "Büdcə (əsas valyuta)"), "prj.budget.tryEquivalent", p, List.of()),
                    named(t("Proje listesi", "Project list", "Layihə siyahısı"), "prj.active", p))),
            new Def("R-ARC-02", "ARC", t("Fikri mülkiyet", "Intellectual property", "Əqli mülkiyyət"),
                    t("Başvuru ve tescil ayrı; ofis kodundan.", "Applications and grants separate; from the office code.", "Müraciət və qeydiyyat ayrıca."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, p -> List.of(
                    part(t("Başvurular", "Applications", "Müraciətlər"), "ip.applications", p, List.of()),
                    part(t("Tescilli haklar", "Grants", "Qeydiyyatlar"), "ip.grants", p, List.of()),
                    part(t("Türe göre tescil", "Grants by type", "Növə görə qeydiyyat"), "ip.byType", p, List.of()),
                    part(t("Ofise göre tescil", "Grants by office", "Ofisə görə qeydiyyat"), "ip.byOffice", p, List.of()),
                    part(t("Mucitler", "Inventors", "İxtiraçılar"), "ip.inventors", p, List.of()),
                    named(t("Tescil listesi", "List of grants", "Qeydiyyat siyahısı"), "ip.grants", p))),
            new Def("R-ARC-03", "ARC", t("Yıllık araştırma performansı", "Annual research performance", "İllik tədqiqat göstəriciləri"),
                    t("Tek tutarlı küme: tüm bölümler aynı yıl, aynı eser kümesi ve sayım yöntemiyle hesaplanır.",
                            "One consistent set: every section uses the same year, work set and counting method.",
                            "Vahid küme: bütün bölmələr eyni il, küme və sayım üsulu ilə."),
                    Set.of(Permission.REPORTS_RUN), Kind.METRICS, PeriodMode.SINGLE_YEAR, ReportCatalog::annual),
            new Def("R-ARS-03", "ARS", t("Akademik özgeçmiş", "Academic CV", "Akademik tərcümeyi-hal"),
                    t("Kurum formatı veya YÖK benzeri format; eserler APA veya Chicago (yazar-tarih) biçiminde.",
                            "Institution format or YÖK-like format; works in APA or Chicago (author-date) style.",
                            "Təşkilat formatı və ya YÖK formatı; əsərlər APA və ya Chicago üslubunda."),
                    Set.of(), Kind.CV, p -> List.of()),
            new Def("R-RSM-01", "RSM", t("YÖK ÜİDR / izleme göstergeleri", "YÖK ÜİDR monitoring indicators", "YÖK ÜİDR göstəriciləri"),
                    t("Yalnız dondurulmuş dönemden üretilir; E2 kümesi; gösterge kodları 2023 kod kitabına göre (mevzuat.md §1.1).",
                            "Generated from a frozen period only; work set E2; indicator codes as in the 2023 code book (mevzuat.md §1.1).",
                            "Yalnız dondurulmuş dövrdən; E2 kümesi."),
                    Set.of(Permission.REPORTS_RUN, Permission.STATS_DASHBOARD_P16_VIEW), Kind.OFFICIAL_UIDR, p -> List.of()),
            new Def("R-RSM-04", "RSM", t("YÖKAK KİDR Ek-4 Ar-Ge göstergeleri", "YÖKAK KİDR Annex 4 R&D indicators", "YÖKAK KİDR Əlavə-4 göstəriciləri"),
                    t("Yalnız dondurulmuş dönemden üretilir; KİDR kılavuzu v3.2.1 (mevzuat.md §1.2).",
                            "Generated from a frozen period only; KİDR guide v3.2.1 (mevzuat.md §1.2).",
                            "Yalnız dondurulmuş dövrdən; KİDR v3.2.1."),
                    Set.of(Permission.REPORTS_RUN, Permission.STATS_DASHBOARD_P16_VIEW), Kind.OFFICIAL_KIDR, p -> List.of()));

    private static List<Part> annual(Params p) {
        int y = p.yearTo() != null ? p.yearTo() : p.yearFrom() != null ? p.yearFrom() : java.time.LocalDate.now().getYear() - 1;
        Params one = new Params(p.unit(), y, y, p.period(), p.counting(), p.citationSource(), p.set(), null, null, null);
        List<Part> out = new ArrayList<>();
        String[][] items = {
                {"pub.count", "Yayın sayısı", "Publications", "Nəşrlər"},
                {"pub.count.indexed", "İndeksli yayın", "Indexed publications", "İndeksləşdirilmiş nəşrlər"},
                {"idx.wosCore.count", "WoS Core indeksli", "WoS Core-indexed", "WoS Core indeksli"},
                {"idx.scopus.count", "Scopus indeksli", "Scopus-indexed", "Scopus indeksli"},
                {"idx.trdizin.count", "TR Dizin indeksli", "TR Dizin-indexed", "TR Dizin indeksli"},
                {"q.q1q2.share", "Q1+Q2 oranı", "Q1+Q2 share", "Q1+Q2 payı"},
                {"cit.toWorks", "Esere yapılan atıf", "Citations to works", "Əsərlərə istinadlar"},
                {"cit.hIndex.institution", "Kurumsal h-indeksi", "Institutional h-index", "Təşkilati h-indeks"},
                {"oa.share", "Açık erişim oranı", "Open access share", "Açıq giriş payı"},
                {"impact.fwci.median", "FWCI medyanı", "Median FWCI", "FWCI medianı"},
                {"collab.international.share", "Uluslararası iş birliği", "International collaboration", "Beynəlxalq əməkdaşlıq"},
                {"staff.academic", "Akademik kadro", "Academic staff", "Akademik heyət"},
                {"pub.perStaff", "Öğretim elemanı başına yayın", "Publications per academic staff", "Heyət üzvünə düşən nəşr"},
                {"prj.started", "Başlayan proje", "Projects started", "Başlanan layihələr"},
                {"prj.active", "Yürütülen proje", "Active projects", "İcra olunan layihələr"},
                {"ip.grants", "Tescilli fikri hak", "IP grants", "Qeydiyyatlı hüquqlar"},
                {"sup.graduated", "Mezun edilen öğrenci", "Graduated students", "Məzunlar"},
                {"act.total", "Bilimsel faaliyet", "Scholarly activities", "Elmi fəaliyyətlər"},
                {"award.count", "Ödül", "Awards", "Mükafatlar"}};
        for (String[] i : items) {
            out.add(part(t(i[1], i[2], i[3]), i[0], one, List.of()));
        }
        return out;
    }

    static Def require(String code) {
        return ALL.stream().filter(d -> d.code().equals(code)).findFirst()
                .orElseThrow(() -> new net.rdlultra.shared.domain.DomainException.NotFound("Report", code));
    }
}
