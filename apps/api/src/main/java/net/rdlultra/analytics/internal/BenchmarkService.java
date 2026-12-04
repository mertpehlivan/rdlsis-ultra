package net.rdlultra.analytics.internal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Individual peer benchmark (istatistik.md §7.2). The person's own position (S3) is returned only to
 * the person; no endpoint returns another person's value, percentile or category. Peer groups:
 * department, faculty, institution; research assistants are compared only with research assistants,
 * everyone else without them. Hidden below k (at least 10).
 */
@Service
class BenchmarkService {

    static final String RA = "core:research_assistant";
    static final List<String> INDICATORS = List.of("publications5y", "q1q2_5y", "citations", "hIndex", "projects5y");

    private final JdbcTemplate jdbc;
    private final AnalyticsSettings settings;
    private final Clock clock;

    BenchmarkService(JdbcTemplate jdbc, AnalyticsSettings settings, Clock clock) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.clock = clock;
    }

    /** Indicator values of every active academic person (internal; never exposed per person except to themself). */
    private Map<UUID, Map<String, Double>> values(String src, String qsrc, int from) {
        Map<UUID, Map<String, Double>> out = new HashMap<>();
        for (UUID id : jdbc.queryForList("SELECT person_id FROM f_data_quality WHERE academic AND active", UUID.class)) {
            Map<String, Double> m = new LinkedHashMap<>();
            INDICATORS.forEach(i -> m.put(i, 0.0));
            out.put(id, m);
        }
        put(out, "publications5y", """
                SELECT a.person_id, count(DISTINCT a.work_id) FROM f_work_author a JOIN f_work w ON w.work_id = a.work_id
                WHERE w.eligible AND w.year >= ? GROUP BY a.person_id""", from);
        put(out, "q1q2_5y", """
                SELECT a.person_id, count(DISTINCT a.work_id) FROM f_work_author a JOIN f_work w ON w.work_id = a.work_id
                JOIN f_work_quartile q ON q.work_id = a.work_id AND q.source = ? AND q.quartile IN ('Q1', 'Q2')
                WHERE w.eligible AND w.journal_article AND w.year >= ? GROUP BY a.person_id""", qsrc, from);
        put(out, "citations", """
                SELECT a.person_id, sum(cc.citations) FROM (SELECT DISTINCT person_id, work_id FROM f_work_author) a
                JOIN f_work w ON w.work_id = a.work_id AND w.eligible
                JOIN f_work_citation cc ON cc.work_id = a.work_id AND cc.source = ? GROUP BY a.person_id""", src);
        put(out, "hIndex", """
                WITH c AS (SELECT a.person_id, cc.citations, row_number() OVER (PARTITION BY a.person_id ORDER BY cc.citations DESC) AS rk
                           FROM (SELECT DISTINCT person_id, work_id FROM f_work_author) a
                           JOIN f_work w ON w.work_id = a.work_id AND w.eligible
                           JOIN f_work_citation cc ON cc.work_id = a.work_id AND cc.source = ?)
                SELECT person_id, coalesce(max(rk) FILTER (WHERE citations >= rk), 0) FROM c GROUP BY person_id""", src);
        put(out, "projects5y", """
                SELECT fm.person_id, count(DISTINCT r.record_id) FROM f_record_member fm JOIN f_record r ON r.record_id = fm.record_id
                WHERE r.eligible AND r.core_kind = 'PROJECT' AND NOT r.cancelled AND r.start_date IS NOT NULL
                  AND r.start_date <= current_date AND coalesce(r.end_date, 'infinity'::date) >= make_date(?, 1, 1)
                GROUP BY fm.person_id""", from);
        return out;
    }

    private void put(Map<UUID, Map<String, Double>> out, String key, String sql, Object... args) {
        jdbc.query(sql, rs -> {
            Map<String, Double> m = out.get(rs.getObject(1, UUID.class));
            if (m != null) {
                m.put(key, rs.getDouble(2));
            }
        }, args);
    }

    /** Position of the person in each peer group, for each core indicator. */
    Map<String, Object> positionOf(UUID personId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("notice", Map.of("tr", "Konumunuz yalnız size gösterilir. Dergi düzeyi göstergeler bireysel değerlendirmede tek ölçüt değildir (DORA).",
                "en", "Your position is shown only to you. Journal-level indicators are not a sole criterion for individual assessment (DORA)."));
        List<Map<String, Object>> me = jdbc.queryForList("""
                SELECT d.cur_unit_path::text AS path, pp.staff_position FROM f_data_quality d
                LEFT JOIN f_person_period pp ON pp.person_id = d.person_id AND pp.year = extract(year FROM current_date)
                WHERE d.person_id = ? AND d.academic AND d.active AND d.cur_unit_path IS NOT NULL""", personId);
        if (me.isEmpty()) {
            out.put("available", false);
            out.put("reason", "not_active_academic_staff");
            return out;
        }
        String path = (String) me.getFirst().get("path");
        boolean ra = RA.equals(me.getFirst().get("staff_position"));
        AnalyticsSettings.Values s = settings.get();
        int k = Math.max(10, s.kThreshold());
        int from = LocalDate.now(clock).getYear() - 4;
        Map<UUID, Map<String, Double>> values = values(s.citationSource(), s.quartileSource(), from);
        Map<UUID, String[]> people = new HashMap<>();
        jdbc.query("""
                SELECT d.person_id, d.cur_unit_path::text, pp.staff_position FROM f_data_quality d
                LEFT JOIN f_person_period pp ON pp.person_id = d.person_id AND pp.year = extract(year FROM current_date)
                WHERE d.academic AND d.active AND d.cur_unit_path IS NOT NULL""", rs -> {
            people.put(rs.getObject(1, UUID.class), new String[]{rs.getString(2), rs.getString(3)});
        });
        String[] labels = path.split("\\.");
        Map<String, String> groups = new LinkedHashMap<>();
        groups.put("department", path);
        if (labels.length >= 2) {
            groups.putIfAbsent("faculty", labels[0] + "." + labels[1]);
        }
        groups.put("institution", labels[0]);
        List<Map<String, Object>> rows = new ArrayList<>();
        String lastPath = null;
        for (Map.Entry<String, String> g : groups.entrySet()) {
            if (g.getValue().equals(lastPath)) {
                continue;
            }
            lastPath = g.getValue();
            List<UUID> peers = new ArrayList<>();
            for (Map.Entry<UUID, String[]> p : people.entrySet()) {
                String pp = p.getValue()[0];
                boolean inGroup = pp.equals(g.getValue()) || pp.startsWith(g.getValue() + ".");
                boolean peerRa = RA.equals(p.getValue()[1]);
                if (inGroup && peerRa == ra) {
                    peers.add(p.getKey());
                }
            }
            for (String ind : INDICATORS) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("group", g.getKey());
                r.put("indicator", ind);
                if (peers.size() < k) {
                    r.put("suppressed", true);
                    r.put("reason", "group_below_k");
                    rows.add(r);
                    continue;
                }
                List<Double> vals = new ArrayList<>(peers.stream().map(p -> values.get(p).get(ind)).toList());
                vals.sort(Double::compareTo);
                double mine = values.getOrDefault(personId, Map.of()).getOrDefault(ind, 0.0);
                double median = Distribution.quantile(vals, 0.5);
                double p25 = Distribution.quantile(vals, 0.25);
                double p90 = Distribution.quantile(vals, 0.9);
                r.put("value", mine);
                r.put("peers", peers.size());
                r.put("median", Distribution.round(median));
                r.put("percentile", Distribution.round(Distribution.percentile(vals, mine)));
                r.put("category", category(mine, median, p25, p90));
                rows.add(r);
            }
        }
        out.put("available", true);
        out.put("peerRule", ra ? "research_assistants_only" : "excluding_research_assistants");
        out.put("positions", rows);
        return out;
    }

    /** Median-based categories (§7.2): TOP / ABOVE / TYPICAL / BELOW / COMMON_ZERO. */
    static String category(double v, double median, double p25, double p90) {
        if (v == 0 && median == 0) {
            return "COMMON_ZERO";
        }
        if (v >= p90 && v > median) {
            return "TOP";
        }
        if (v > median) {
            return "ABOVE";
        }
        if (v >= p25) {
            return "TYPICAL";
        }
        return "BELOW";
    }
}
