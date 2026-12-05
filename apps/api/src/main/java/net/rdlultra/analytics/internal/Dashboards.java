package net.rdlultra.analytics.internal;

import net.rdlultra.access.Permission;
import net.rdlultra.shared.domain.LocalizedText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Dashboard definitions P01–P20 (istatistik-roller-panolar.md §5) and their visibility rules
 * (§4.2): a dashboard is visible with its {@code stats.dashboard.pNN.view} atom, named (level A) with
 * {@code stats.dashboard.pNN.named} plus stats.level.named; metric availability inside a dashboard is
 * filtered by the same class rules the query engine enforces (the engine also refuses metrics that sit
 * on no dashboard the caller may open).
 */
final class Dashboards {

    /**
     * @param requires permissions needed to see the dashboard at all
     * @param widgets  non-metric widgets (e.g. anonymous distribution, targets)
     * @param gap      content of the spec not implemented yet (shown to clients, never silently empty)
     */
    record Def(String id, LocalizedText title, Set<Permission> requires, List<String> metrics, List<String> widgets, String gap) {
    }

    static final List<Def> ALL = List.of(
            d("P01", "Genel bakış", "Overview", "Ümumi baxış", Set.of(),
                    List.of("pub.count", "pub.count.indexed", "q.q1q2.share", "cit.toWorks", "prj.active", "prj.budget.byCurrency",
                            "ip.grants", "sup.graduated", "staff.academic", "dq.identifierCoverage", "pub.byUnit",
                            "pub.trend.byType", "teach.weeklyLoad.mean"), List.of("targets"), null),
            d("P02", "Yayınlar", "Publications", "Nəşrlər", Set.of(),
                    List.of("pub.count", "pub.count.indexed", "pub.perStaff", "pub.share.articles", "dq.unknownYear",
                            "pub.trend.byType", "pub.count.byType", "pub.byLanguage", "pub.authorship.position",
                            "pub.multiAuthor.share", "pub.byTitle", "pub.byUnit", "pub.perStaff.byUnit", "pub.byVenue",
                            "pub.avgPerYear", "pub.peak", "idx.wosCore.count", "idx.scopus.count", "idx.trdizin.count",
                            "idx.aak.count", "pub.keywords", "pub.byResearcher"), List.of(),
                    "pub.researchAreas is not implemented: research areas (WoS categories / OpenAlex topics) are not stored per work yet"),
            d("P03", "Atıf ve etki", "Citations and impact", "İstinadlar və təsir", Set.of(),
                    List.of("cit.toWorks", "cit.receivedInYear", "cit.perWork", "cit.hIndex.institution", "impact.fwci.median",
                            "impact.fwci.aboveOne", "impact.fwci.mean", "impact.top10.share", "cit.cohortByPubYear",
                            "cit.sourceComparison", "cit.topWorks", "cit.window3y", "cit.citedShare", "cit.topResearchers", "cit.perStaff",
                            "cit.selfExcluded"), List.of(), null),
            d("P04", "Kalite (çeyreklik ve indeks)", "Quality (quartiles and indexes)", "Keyfiyyət (kvartillər və indekslər)", Set.of(),
                    List.of("q.distribution", "q.q1q2.share", "q.proxyYear.share", "idx.distribution", "idx.wosCore.count",
                            "idx.scopus.count", "idx.trdizin.count", "idx.aak.count"), List.of(), null),
            d("P05", "Açık bilim", "Open science", "Açıq elm", Set.of(), List.of("oa.share", "oa.byStatus"), List.of(),
                    "full-text and licence indicators are not implemented"),
            d("P06", "İş birliği", "Collaboration", "Əməkdaşlıq", Set.of(),
                    List.of("collab.international.share", "collab.countries", "prj.collaboration", "act.byCountry"), List.of(),
                    "collab.domesticInstitutions and collab.coAuthorNetwork are not implemented: MAW delivers no structured "
                            + "institution identifiers (ROR) per author (maw-metrik-semantigi.md §8 request 13)"),
            d("P07", "Kadro", "Staff", "Heyət", Set.of(),
                    List.of("staff.academic", "staff.academic.byTitle", "staff.byPosition", "staff.byUnit", "staff.gender",
                            "staff.age", "staff.ageByTitle", "staff.identifierCoverage", "dq.staleProfiles", "staff.educationAbroad",
                            "staff.gender.managers", "staff.languages"), List.of(), null),
            d("P08", "Projeler ve fonlar", "Projects and funding", "Layihələr və maliyyə", Set.of(),
                    List.of("prj.started", "prj.active", "prj.completed", "prj.cancelled", "prj.byFunderClass", "prj.byRole",
                            "prj.perStaff", "prj.budget.byCurrency", "sdg.projects", "prj.byFunder", "prj.budget.tryEquivalent",
                            "prj.collaboration"), List.of(), null),
            d("P09", "Fikri mülkiyet", "Intellectual property", "Əqli mülkiyyət", Set.of(),
                    List.of("ip.applications", "ip.grants", "ip.byType", "ip.byOffice", "ip.total", "ip.inventors"), List.of(), null),
            d("P10", "Bilimsel faaliyetler", "Scholarly activities", "Elmi fəaliyyətlər", Set.of(),
                    List.of("act.total", "act.byGroup", "act.byType", "act.trend", "act.perStaff", "act.byCountry",
                            "act.topContributors"), List.of(), null),
            d("P11", "Ödüller ve başarılar", "Awards", "Mükafatlar", Set.of(),
                    List.of("award.count", "award.count.byType", "award.byScope", "award.byGrantor",
                            "scholarship.amount.byCurrency"), List.of(), null),
            d("P12", "Ders yükü", "Teaching load", "Dərs yükü", Set.of(Permission.STATS_CLASS_S1),
                    List.of("teach.weeklyLoad.mean", "teach.courses", "teach.table"), List.of(), null),
            d("P13", "Tez danışmanlığı", "Thesis supervision", "Dissertasiya rəhbərliyi", Set.of(),
                    List.of("sup.graduated", "sup.graduated.co", "sup.ongoing", "sup.byDegree", "sup.internal", "sup.topAdvisors"),
                    List.of(), null),
            d("P14", "Sürdürülebilirlik (SDG)", "Sustainability (SDG)", "Davamlı inkişaf (DİM)", Set.of(),
                    List.of("sdg.works", "sdg.coverage", "sdg.projects", "sdg.activities"), List.of(), null),
            d("P15", "Birim karşılaştırma", "Unit comparison", "Bölmələrin müqayisəsi", Set.of(),
                    List.of("pub.byUnit", "pub.perStaff.byUnit", "cit.toWorks", "q.q1q2.share", "prj.active", "act.total"),
                    List.of("outOfScopeS0"), null),
            d("P16", "Resmî göstergeler", "Official indicators", "Rəsmi göstəricilər", Set.of(Permission.REPORTS_RUN),
                    List.of(), List.of("officialReports"),
                    "manual entry forms for indicators Ultra cannot compute (budget shares, TGB) are not implemented"),
            d("P17", "Veri kalitesi", "Data quality", "Məlumat keyfiyyəti", Set.of(Permission.STATS_CLASS_S1),
                    List.of("dq.identifierCoverage", "dq.unknownYear", "dq.pendingInbox", "dq.duplicateSuspects",
                            "dq.unmatchedAffiliation", "dq.removedAtSource", "dq.retracted", "dq.manualSourceData", "dq.staleProfiles",
                            "dq.mawReconciliation"), List.of(), "the weighted data-quality score is not implemented"),
            d("P18", "Performans dağılımı (anonim)", "Performance distribution (anonymous)", "Performans bölgüsü (anonim)",
                    Set.of(), List.of(), List.of("newtonDistribution"), null),
            d("P19", "Araştırmacı tablosu", "Researcher table", "Tədqiqatçı cədvəli", Set.of(Permission.STATS_NAMED),
                    List.of("staff.table", "pub.byResearcher", "cit.topResearchers"), List.of(), null),
            d("P20", "Hedef izleme", "Target tracking", "Hədəflərin izlənməsi", Set.of(), List.of(), List.of("targets"), null));

    private Dashboards() {
    }

    private static Def d(String id, String tr, String en, String az, Set<Permission> requires, List<String> metrics,
                         List<String> widgets, String gap) {
        return new Def(id, LocalizedText.of(tr, en, az), requires, metrics, widgets, gap);
    }

    static List<String> placementOf(String metric) {
        List<String> out = new ArrayList<>();
        for (Def d : ALL) {
            if (d.metrics().contains(metric)) {
                out.add(d.id());
            }
        }
        return out;
    }

    /** Dashboards the caller may open, with only the metrics the caller may query. */
    static List<Map<String, Object>> visible(StatsAccess.Caller caller, MetricRegistry registry, String locale) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!caller.has(Permission.STATS_VIEW)) {
            return out;
        }
        for (Def d : ALL) {
            if (!caller.has(Permission.dashboardView(d.id())) || !d.requires().stream().allMatch(caller::has)) {
                continue;
            }
            String level = caller.has(Permission.STATS_NAMED) && caller.has(Permission.dashboardNamed(d.id())) ? "A" : "T";
            List<Map<String, Object>> metrics = new ArrayList<>();
            for (String code : d.metrics()) {
                Metric m = registry.find(code).orElse(null);
                if (m == null || !QueryEngine.classAllowedSomewhere(caller, m.def())) {
                    continue;
                }
                MetricRegistry.Meta meta = registry.meta(code);
                if (meta.hidden()) {
                    continue;
                }
                Map<String, Object> mm = new LinkedHashMap<>();
                mm.put("code", code);
                mm.put("label", meta.labels().resolve(locale));
                mm.put("dataClass", m.def().cls().name());
                metrics.add(mm);
            }
            List<String> widgets = new ArrayList<>(d.widgets());
            if (widgets.contains("outOfScopeS0") && !caller.has(Permission.STATS_COMPARE_OUT_OF_SCOPE)) {
                widgets.remove("outOfScopeS0");
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.id());
            m.put("title", d.title().resolve(locale));
            m.put("level", level);
            m.put("metrics", metrics);
            m.put("widgets", widgets);
            m.put("canManageTargets", d.widgets().contains("targets") && caller.has(Permission.STATS_TARGETS_MANAGE));
            if (d.gap() != null) {
                m.put("notImplemented", d.gap());
            }
            out.add(m);
        }
        return out;
    }
}
