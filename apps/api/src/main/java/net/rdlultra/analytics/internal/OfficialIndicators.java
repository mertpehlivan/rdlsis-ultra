package net.rdlultra.analytics.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Indicator templates of the official reports (mevzuat.md §1): YÖK ÜİDR B/C indicators (2023 code book) for
 * R-RSM-01 and YÖKAK KİDR Annex 4 (guide v3.2.1) for R-RSM-04. Every Ultra-computed indicator is one registry
 * metric with fixed filters and options — the template only says which metric, which filter and which field of
 * the result is the indicator (no report-specific arithmetic). Indicators Ultra cannot compute are listed with
 * their status (manual entry / not available) and the reason, never silently omitted. Templates are versioned
 * here in code ({@link #UIDR_VERSION}, {@link #KIDR_VERSION}); each year's official book must be checked (D1, D2).
 */
final class OfficialIndicators {

    static final String UIDR_VERSION = "ÜİDR 2023 kod kitabı (2022 verisi)";
    static final String KIDR_VERSION = "YÖKAK KİDR Hazırlama Kılavuzu v3.2.1 (24.01.2025), Ek-4";

    enum Status { ULTRA, MANUAL, NOT_AVAILABLE }

    /**
     * @param from      first year as an offset from the report year Y (e.g. -4 = five-year window)
     * @param pickDim   when set, the indicator is the row whose {@code pickDim} equals {@code pickValue}
     * @param field     result field ({@code value}, another row field, or {@code meta.<key>})
     */
    record Indicator(String code, String tr, String en, String az, Status status, String metric, int from, int to,
                     Map<String, Object> filters, Map<String, Object> options, String pickDim, String pickValue, String field,
                     String note) {
    }

    private OfficialIndicators() {
    }

    private static final List<String> ARTICLE_REVIEW = List.of("core:article", "core:review");
    private static final List<String> WOS_UIDR = List.of("wos:sci_e", "wos:ssci", "wos:ahci", "wos:esci");
    private static final List<String> WOS_SSA = List.of("wos:sci_e", "wos:ssci", "wos:ahci");
    private static final List<String> EXTERNAL_FUNDING = List.of("tubitak", "eu", "industry", "international_other", "national_other");

    static Indicator ultra(String code, String tr, String en, String az, String metric, int from, Map<String, Object> filters,
                           Map<String, Object> options, String pickDim, String pickValue, String field, String note) {
        return new Indicator(code, tr, en, az, Status.ULTRA, metric, from, 0, filters, options, pickDim, pickValue, field, note);
    }

    static Indicator none(String code, String tr, String en, String az, Status status, String note) {
        return new Indicator(code, tr, en, az, status, null, 0, 0, Map.of(), Map.of(), null, null, null, note);
    }

    static Map<String, Object> f(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static final Map<String, Object> E2 = Map.of("set", "E2");

    static final List<Indicator> UIDR = List.of(
            ultra("B.1", "Öğretim elemanı başına ulusal hakemli (TR Dizin) yayın (makale + derleme)",
                    "National peer-reviewed (TR Dizin) publications per academic staff (articles + reviews)",
                    "Akademik heyət üzvünə düşən milli resenziyalı (TR Dizin) nəşr", "pub.perStaff", 0,
                    f("index", List.of("tr:trdizin"), "type", ARTICLE_REVIEW), E2, "year", null, "value", null),
            ultra("B.2.1", "Öğretim elemanı başına WoS indeksli yayın (SCI-E/SSCI/AHCI + ESCI; makale, derleme, kitap bölümü)",
                    "WoS-indexed publications per academic staff (SCI-E/SSCI/AHCI + ESCI; article, review, book chapter)",
                    "Heyət üzvünə düşən WoS indeksli nəşr", "pub.perStaff", 0,
                    f("index", WOS_UIDR, "type", List.of("core:article", "core:review", "core:book_chapter")), E2, "year", null, "value", null),
            none("B.2.2", "Ulusal iş birliği oranı", "National collaboration rate", "Milli əməkdaşlıq payı", Status.NOT_AVAILABLE,
                    "Yazar başına yapısal kurum kimliği (ROR) MAW'da yok; serbest metin adres ayrıştırılmaz (maw-metrik §8 talep 13)."),
            ultra("B.3.1", "En çok atıf alan %10'daki yayın sayısı (5 yıl)", "Publications in the top 10% most cited (5 years)",
                    "Ən çox istinad edilən 10%-dəki nəşrlər (5 il)", "impact.top10.share", -4, Map.of(), E2, null, null, "top",
                    "OpenAlex atıf yüzdeliği vekil olarak kullanıldı (InCites değil); kapsama oranı satırda."),
            ultra("B.3.2", "Atıf almış yayın oranı (5 yıl)", "Share of cited publications (5 years)", "İstinad alan nəşrlərin payı (5 il)",
                    "cit.citedShare", -4, f("index", WOS_UIDR), f("set", "E2", "citationSource", "WOS"), null, null, "value",
                    "Öz-atıflar düşülmemiştir (kaynak sağlamıyor): yaklaşık değer."),
            ultra("B.3.3", "Ulusal veritabanlarındaki atıflar (TR Dizin, 5 yıl)", "Citations in national databases (TR Dizin, 5 years)",
                    "Milli bazalarda istinadlar (TR Dizin)", "cit.toWorks", -4, Map.of(), f("set", "E2", "citationSource", "TRDIZIN"),
                    null, null, "value", "YÖKSİS atıfları dahil değildir."),
            ultra("B.4", "Açık erişim oranı", "Open access share", "Açıq giriş payı", "oa.share", 0, Map.of(), E2, null, null, "value",
                    "Açık erişim durumu bilinen eserler arasında; kapsama satırda."),
            ultra("B.5.1a", "Patent başvurusu", "Patent applications", "Patent müraciətləri", "ip.applications", 0,
                    f("subType", List.of("core:patent")), Map.of(), null, null, "value", null),
            ultra("B.5.1b", "Patent tescili", "Patents granted", "Patent qeydiyyatı", "ip.grants", 0,
                    f("subType", List.of("core:patent")), Map.of(), null, null, "value", null),
            ultra("B.5.2a", "Faydalı model başvurusu", "Utility model applications", "Faydalı model müraciətləri", "ip.applications", 0,
                    f("subType", List.of("core:utility_model")), Map.of(), null, null, "value", null),
            ultra("B.5.2b", "Faydalı model tescili", "Utility models granted", "Faydalı model qeydiyyatı", "ip.grants", 0,
                    f("subType", List.of("core:utility_model")), Map.of(), null, null, "value", null),
            ultra("B.5.3a", "Endüstriyel tasarım başvurusu", "Industrial design applications", "Sənaye dizaynı müraciətləri", "ip.applications", 0,
                    f("subType", List.of("core:industrial_design")), Map.of(), null, null, "value", null),
            ultra("B.5.3b", "Endüstriyel tasarım tescili", "Industrial designs granted", "Sənaye dizaynı qeydiyyatı", "ip.grants", 0,
                    f("subType", List.of("core:industrial_design")), Map.of(), null, null, "value", null),
            ultra("B.6", "Bilim, teşvik ve sanat ödülleri (Cumhurbaşkanlığı, YÖK, TÜBİTAK, TÜBA, TÜSEB)",
                    "Science and arts awards (Presidency, YÖK, TÜBİTAK, TÜBA, TÜSEB)", "Elm və incəsənət mükafatları", "award.count", 0,
                    f("recordType", List.of("core:award"), "grantor", List.of("body:tr:presidency", "body:tr:yok", "body:tr:tubitak",
                            "body:tr:tuba", "body:tr:tuseb")), Map.of(), null, null, "value",
                    "Yalnız veren kuruluşu listeden seçilmiş ödüller sayılır (awarding_body kodu)."),
            ultra("B.7", "Düzenlenen uluslararası sempozyum ve sergiler", "International symposia and exhibitions organised",
                    "Təşkil edilən beynəlxalq simpozium və sərgilər", "act.total", 0,
                    f("recordType", List.of("core:event_organisation", "core:exhibition"), "scope", List.of("core:international")),
                    Map.of(), null, null, "value", null),
            ultra("B.8", "YÖK bursiyerleri", "YÖK scholarship holders", "YÖK təqaüdçüləri", "award.count", 0,
                    f("recordType", List.of("core:scholarship"), "grantor", List.of("body:tr:yok")), Map.of(), null, null, "value",
                    "Burs kaydı (core:scholarship) ve veren kuruluş kodu YÖK olanlar."),
            ultra("B.9", "TÜBİTAK BİDEB bursları", "TÜBİTAK BİDEB fellowships", "TÜBİTAK BİDEB təqaüdləri", "award.count", 0,
                    f("recordType", List.of("core:scholarship"), "grantor", List.of("body:tr:tubitak_bideb")), Map.of(), null, null, "value", null),
            ultra("B.10", "TÜBİTAK projeleri (yürütülen)", "TÜBİTAK projects (active)", "TÜBİTAK layihələri", "prj.active", 0,
                    f("funderClass", List.of("tubitak")), Map.of(), null, null, "value", "Program kodları destek programı referans listesinden."),
            ultra("B.11", "Diğer ulusal/uluslararası Ar-Ge projeleri (BAP ve TÜBİTAK hariç)", "Other national/international R&D projects (excl. BAP, TÜBİTAK)",
                    "Digər Ar-Ge layihələri", "prj.active", 0, f("funderClass", List.of("eu", "industry", "international_other", "national_other")),
                    Map.of(), null, null, "value", "En az 9 ay süre koşulu uygulanmamıştır."),
            none("B.14–B.17", "Bütçe payları, sanayi, TGB ve doktora sonrası", "Budget shares, industry, technoparks, postdocs",
                    "Büdcə payları, sənaye, texnoparklar", Status.MANUAL, "Kurum verisi; elle giriş formu (P16) henüz yok."),
            ultra("C.5", "Uluslararası fonlu projeler", "Internationally funded projects", "Beynəlxalq maliyyələşən layihələr", "prj.active", 0,
                    f("funderClass", List.of("eu", "international_other")), Map.of(), null, null, "value", null),
            ultra("C.6", "Yabancı kurumlarla ortak projeler", "Projects with foreign partners", "Xarici tərəfdaşlı layihələr", "prj.collaboration", 0,
                    Map.of(), Map.of(), "collaboration", "INTERNATIONAL", "value", "Ortak ülkesi proje formundaki yapısal alandan."),
            ultra("C.7", "Uluslararası iş birliği oranı", "International collaboration share", "Beynəlxalq əməkdaşlıq payı",
                    "collab.international.share", 0, Map.of(), E2, null, null, "value", "Kaynak yalnız OpenAlex; kapsama oranı satırda."));

    static final List<Indicator> KIDR = List.of(
            ultra("4.1", "SCI/SSCI/AHCI makale ve derleme sayısı", "SCI/SSCI/AHCI articles and reviews", "SCI/SSCI/AHCI məqalə və icmallar",
                    "pub.count", 0, f("index", WOS_SSA, "type", ARTICLE_REVIEW), E2, null, null, "value", null),
            ultra("4.2", "Öğretim elemanı başına SCI/SSCI/AHCI makale ve derleme", "SCI/SSCI/AHCI articles and reviews per academic staff",
                    "Heyət üzvünə düşən SCI/SSCI/AHCI məqalə", "pub.perStaff", 0, f("index", WOS_SSA, "type", ARTICLE_REVIEW), E2,
                    "year", null, "value", "Payda: 31 Aralık akademik kadrosu (öğretim elemanı)."),
            ultra("4.3", "Son 3 yılın yayınlarına yapılan ortalama atıf (WoS)", "Mean citations of the last 3 years' publications (WoS)",
                    "Son 3 ilin nəşrlərinə orta istinad (WoS)", "cit.perWork", -2, Map.of(), f("set", "E2", "citationSource", "WOS"),
                    null, null, "value", "Eser başına atıf; sabit pencere için cit.window3y ayrıca panoda."),
            ultra("4.4", "Öğretim elemanı başına atıf (WoS, son 3 yıl yayınları)", "Citations per academic staff (WoS, last 3 years' publications)",
                    "Heyət üzvünə düşən istinad", "cit.perStaff", -2, Map.of(), f("set", "E2", "citationSource", "WOS"), null, null,
                    "value", "Pay: 3 yıllık eserlere atıf; payda: rapor yılının 31 Aralık kadrosu."),
            ultra("4.5", "Q1 dergilerde yayın sayısı", "Publications in Q1 journals", "Q1 jurnallarda nəşrlər", "q.distribution", 0, Map.of(), E2,
                    "quartile", "Q1", "value", "Çeyreklik kaynağı kurum ayarı (SJR varsayılan); payda dergi makaleleri."),
            ultra("4.6", "Q1 yayın oranı", "Share of Q1 publications", "Q1 nəşrlərin payı", "q.distribution", 0, Map.of(), E2,
                    "quartile", "Q1", "share", null),
            ultra("4.7", "Scopus indeksli yayın sayısı", "Scopus-indexed publications", "Scopus indeksli nəşrlər", "idx.scopus.count", 0,
                    Map.of(), E2, null, null, "value", null),
            ultra("4.8", "Öğretim elemanı başına Scopus yayını", "Scopus publications per academic staff", "Heyət üzvünə düşən Scopus nəşri",
                    "pub.perStaff", 0, f("index", List.of("core:scopus")), E2, "year", null, "value", null),
            ultra("4.9", "Alan ağırlıklı atıf endeksi (FWCI, ortalama)", "Field-weighted citation impact (mean)", "Sahə üzrə çəkili istinad indeksi",
                    "impact.fwci.mean", 0, Map.of(), E2, null, null, "value", "MAW/OpenAlex FWCI vekil olarak; kapsama < %50 ise gizlenir."),
            ultra("4.10", "Uluslararası iş birliğiyle yapılan yayın sayısı", "Internationally co-authored publications",
                    "Beynəlxalq əməkdaşlıqla nəşrlər", "collab.international.share", 0, Map.of(), E2, null, null, "international",
                    "Kaynak yalnız OpenAlex."),
            ultra("4.11", "Uluslararası iş birliği oranı", "International collaboration share", "Beynəlxalq əməkdaşlıq payı",
                    "collab.international.share", 0, Map.of(), E2, null, null, "value", "Kaynak yalnız OpenAlex; kapsama satırda."),
            none("4.12/4.13", "Üniversite–sanayi ortak yayınları", "University–industry co-publications", "Universitet–sənaye birgə nəşrləri",
                    Status.NOT_AVAILABLE, "Sanayi adresi eşleşmesi için yapısal kurum verisi yok."),
            ultra("4.14", "En çok atıf alan %10'daki yayın sayısı", "Publications in the top 10% most cited", "Ən çox istinad edilən 10%",
                    "impact.top10.share", 0, Map.of(), E2, null, null, "top", "OpenAlex yüzdeliği vekil olarak."),
            ultra("4.15", "En çok atıf alan %10'daki yayın oranı", "Share in the top 10% most cited", "Ən çox istinad edilən 10%-in payı",
                    "impact.top10.share", 0, Map.of(), E2, null, null, "value", "OpenAlex yüzdeliği vekil olarak."),
            none("4.16/4.17", "İlk %10'luk dergilerdeki yayınlar", "Publications in top 10% journals", "Ən yaxşı 10% jurnallarda nəşrlər",
                    Status.NOT_AVAILABLE, "Dergi yüzdeliği (SJR/CiteScore percentile) eser düzeyinde saklanmıyor."),
            ultra("4.18", "Tamamlanan dış kaynaklı projeler (BAP hariç)", "Completed externally funded projects (excl. BAP)",
                    "Tamamlanan xarici maliyyəli layihələr", "prj.completed", 0, f("funderClass", EXTERNAL_FUNDING), Map.of(), null, null,
                    "value", null),
            none("4.19", "Öğretim üyesi başına tamamlanan dış kaynaklı proje", "Completed external projects per faculty member",
                    "Müəllim başına tamamlanan layihə", Status.NOT_AVAILABLE, "Tamamlanan proje için kişi başı metrik sözlükte yok (prj.perStaff yürütülen projelere göredir)."),
            ultra("4.20", "Tamamlanan dış kaynaklı projelerin bütçesi (kurum para birimi karşılığı)", "Budget of completed external projects (base currency)",
                    "Layihə büdcəsi (əsas valyuta)", "prj.budget.tryEquivalent", 0, f("funderClass", EXTERNAL_FUNDING), Map.of(),
                    null, null, "meta.totalConverted", "Başlangıç yılı bütçeleri; kuru olmayan para birimleri ayrıca raporlanır; kurlar canlı tablodan."),
            ultra("4.21", "Sonuçlanan patent, faydalı model ve tasarımlar", "Patents, utility models and designs granted",
                    "Qeydiyyatdan keçmiş patentlər", "ip.grants", 0, Map.of(), Map.of(), null, null, "value", null),
            none("4.22", "Aktif teknoloji şirketleri", "Active technology companies", "Aktiv texnologiya şirkətləri", Status.NOT_AVAILABLE,
                    "Kayıt tipi yok."),
            ultra("4.23", "TÜBA/TÜBİTAK ödüllü öğretim üyesi ödülleri", "TÜBA/TÜBİTAK awards", "TÜBA/TÜBİTAK mükafatları", "award.count", 0,
                    f("recordType", List.of("core:award"), "grantor", List.of("body:tr:tuba", "body:tr:tubitak")), Map.of(), null, null,
                    "value", "Ödül kaydı sayısı (kişi sayısı değil)."),
            ultra("4.24", "Uluslararası ödüller", "International awards", "Beynəlxalq mükafatlar", "award.byScope", 0,
                    f("recordType", List.of("core:award")), Map.of(), "scope", "core:international", "value", null),
            ultra("4.25 (pay)", "Süren tezli yüksek lisans danışmanlığı", "Ongoing master's thesis supervision", "Davam edən magistr rəhbərliyi",
                    "sup.ongoing", 0, f("subType", List.of("core:master")), Map.of(), null, null, "value",
                    "Öğretim üyesi başına oran için payda: akademik kadro satırı."),
            ultra("4.26 (pay)", "Süren doktora danışmanlığı", "Ongoing doctoral supervision", "Davam edən doktorantura rəhbərliyi",
                    "sup.ongoing", 0, f("subType", List.of("core:doctorate")), Map.of(), null, null, "value", null),
            ultra("4.25/4.26 (payda)", "Akademik kadro (31 Aralık)", "Academic staff (31 December)", "Akademik heyət", "staff.academic", 0,
                    Map.of(), Map.of(), null, null, "value", null));

    /** Value of an indicator from a metric result. */
    @SuppressWarnings("unchecked")
    static Object pick(Indicator i, Map<String, Object> result, int year) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.getOrDefault("rows", List.of());
        if (i.field() != null && i.field().startsWith("meta.")) {
            return ((Map<String, Object>) result.getOrDefault("meta", Map.of())).get(i.field().substring(5));
        }
        Map<String, Object> row = null;
        if ("year".equals(i.pickDim())) {
            row = rows.stream().filter(r -> r.get("year") != null && ((Number) r.get("year")).intValue() == year).findFirst().orElse(null);
        } else if (i.pickDim() != null) {
            row = rows.stream().filter(r -> i.pickValue().equals(String.valueOf(r.get(i.pickDim())))).findFirst().orElse(null);
            if (row == null) {
                return 0;
            }
        } else if (!rows.isEmpty()) {
            row = rows.getFirst();
        }
        return row == null ? null : row.get(i.field());
    }

    /** Coverage of the picked row when the metric reports one. */
    @SuppressWarnings("unchecked")
    static Object coverage(Map<String, Object> result) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.getOrDefault("rows", List.of());
        Map<String, Object> meta = (Map<String, Object>) result.getOrDefault("meta", Map.of());
        if (meta.get("coverage") != null) {
            return meta.get("coverage");
        }
        return rows.size() == 1 ? rows.getFirst().get("coverage") : null;
    }

    static List<Indicator> of(ReportCatalog.Kind kind) {
        return kind == ReportCatalog.Kind.OFFICIAL_UIDR ? new ArrayList<>(UIDR) : new ArrayList<>(KIDR);
    }
}
