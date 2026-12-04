package net.rdlultra.analytics.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.json.Json;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * RDL Newton composite (istatistik.md §7.1, K27). An internal evaluation indicator — never an official
 * score — computed from the fact tables with reference codes (no substring classification), citations
 * from the institution source only (never summed across sources). Weights are admin-edited and can only
 * be published when they sum to 1. Every computation is stored with its inputs.
 * Visibility: the individual score is S3 (only the person); managers get an anonymous distribution.
 */
@Service
class NewtonService {

    static final List<String> COMPONENTS = List.of("education", "publication", "project", "invention", "reputation");
    /**
     * Optional component: budget of the projects the person leads (principal investigator, started in the window),
     * converted into the base currency with the start year's exchange rate; currencies without a rate stay out of
     * the score and are listed in the inputs (never guessed). Weight 0 when the configuration omits it.
     */
    static final String BUDGET = "budget";
    static final String NOTICE_TR = "Kurum içi değerlendirme göstergesidir, resmî puan değildir.";
    static final String NOTICE_EN = "Internal evaluation indicator; not an official score.";
    static final String NOTICE_AZ = "Təşkilatdaxili qiymətləndirmə göstəricisidir; rəsmi qiymət deyildir.";
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    record Config(UUID id, int versionNo, String status, Map<String, Double> weights, Map<String, Double> thresholds,
                  String normalization, int windowYears) {
    }

    private final JdbcTemplate jdbc;
    private final AnalyticsSettings settings;
    private final AuditLog audit;
    private final Clock clock;

    NewtonService(JdbcTemplate jdbc, AnalyticsSettings settings, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ configuration

    List<Config> configs() {
        return jdbc.query("SELECT id, version_no, status, weights::text, thresholds::text, normalization, window_years "
                + "FROM analytics_newton_config ORDER BY version_no DESC", (rs, i) -> new Config(rs.getObject(1, UUID.class),
                rs.getInt(2), rs.getString(3), doubles(rs.getString(4)), doubles(rs.getString(5)), rs.getString(6), rs.getInt(7)));
    }

    Optional<Config> published() {
        return configs().stream().filter(c -> "PUBLISHED".equals(c.status())).findFirst();
    }

    @Transactional
    Config createDraft(Map<String, Double> weights, Map<String, Double> thresholds, String normalization, Integer window, UUID actor) {
        validateShape(weights, thresholds, normalization, window);
        Integer next = jdbc.queryForObject("SELECT coalesce(max(version_no), 0) + 1 FROM analytics_newton_config", Integer.class);
        UUID id = Ids.newId();
        jdbc.update("""
                INSERT INTO analytics_newton_config (id, version_no, status, weights, thresholds, normalization, window_years, created_at, created_by)
                VALUES (?, ?, 'DRAFT', ?::jsonb, ?::jsonb, ?, ?, ?, ?)""", id, next, Json.write(weights), Json.write(thresholds),
                normalization, window, Timestamp.from(Instant.now(clock)), actor);
        audit.record(AuditEntry.of("newton.config.draft", "NewtonConfig", id).withChanges(Map.of("weights", weights)));
        return configs().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    /** Publication is refused unless the weights sum to exactly 1 (§7.1). */
    @Transactional
    Config publish(UUID id, UUID actor) {
        Config c = configs().stream().filter(x -> x.id().equals(id)).findFirst()
                .orElseThrow(() -> new DomainException.NotFound("NewtonConfig", id));
        if (!"DRAFT".equals(c.status())) {
            throw new DomainException.Conflict("not_a_draft", c.status());
        }
        BigDecimal sum = c.weights().values().stream().map(BigDecimal::valueOf).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.subtract(BigDecimal.ONE).abs().compareTo(new BigDecimal("0.000001")) > 0) {
            throw new DomainException.Invalid("weights_must_sum_to_one", sum.toPlainString());
        }
        jdbc.update("UPDATE analytics_newton_config SET status = 'RETIRED' WHERE status = 'PUBLISHED'");
        jdbc.update("UPDATE analytics_newton_config SET status = 'PUBLISHED', published_at = ?, published_by = ? WHERE id = ?",
                Timestamp.from(Instant.now(clock)), actor, id);
        audit.record(AuditEntry.of("newton.config.publish", "NewtonConfig", id).withChanges(Map.of("weights", c.weights())));
        return configs().stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
    }

    private static void validateShape(Map<String, Double> w, Map<String, Double> t, String norm, Integer window) {
        Set<String> optional = new java.util.HashSet<>(w == null ? Set.of() : w.keySet());
        optional.removeAll(COMPONENTS);
        if (w == null || t == null || !w.keySet().containsAll(COMPONENTS) || !t.keySet().equals(w.keySet())
                || !Set.of(BUDGET).containsAll(optional)) {
            throw new DomainException.Invalid("invalid_components", String.join(",", COMPONENTS) + " [+" + BUDGET + "]");
        }
        for (String k : w.keySet()) {
            if (w.get(k) == null || w.get(k) < 0 || w.get(k) > 1 || t.get(k) == null || t.get(k) <= 0) {
                throw new DomainException.Invalid("invalid_weight_or_threshold", k);
            }
        }
        if (!Set.of("LINEAR", "LOG").contains(norm)) {
            throw new DomainException.Invalid("invalid_normalization", String.valueOf(norm));
        }
        if (window == null || window < 1 || window > 50) {
            throw new DomainException.Invalid("invalid_window", String.valueOf(window));
        }
    }

    // ------------------------------------------------------------------ computation

    /** Raw component inputs per person, from the facts (live). */
    Map<UUID, Map<String, Object>> inputs(People people, int windowYears) {
        int from = LocalDate.now(clock).getYear() - windowYears + 1;
        String src = settings.get().citationSource();
        String qsrc = settings.get().quartileSource();
        Map<UUID, Map<String, Object>> out = new HashMap<>();
        String arr = Projector.array(people.ids());
        people.ids().forEach(id -> {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String k : List.of("graduatedWeighted", "works", "q1q2", "projectsWeighted", "ipWeighted", "hIndex", "awards")) {
                m.put(k, BigDecimal.ZERO);
            }
            out.put(id, m);
        });
        fill(out, "graduatedWeighted", """
                SELECT fm.person_id, sum(CASE WHEN coalesce((dl.meta->>'doctoral')::boolean, false)
                    OR coalesce((dl.meta->>'doctoralEquivalent')::boolean, false) THEN 2 ELSE 1 END)
                FROM f_record_member fm JOIN f_record r ON r.record_id = fm.record_id
                LEFT JOIN ref_item dl ON dl.list_code = 'degree_level' AND dl.code = r.sub_type AND dl.deleted_at IS NULL
                WHERE r.eligible AND r.core_kind = 'SUPERVISION' AND r.sub_type IS NOT NULL AND r.advisor_main
                  AND r.end_date IS NOT NULL AND NOT r.ongoing AND NOT r.cancelled AND extract(year FROM r.end_date) >= ?
                  AND fm.person_id = ANY(?::uuid[]) GROUP BY fm.person_id""", from, arr);
        fill(out, "works", """
                SELECT a.person_id, count(DISTINCT a.work_id) FROM f_work_author a JOIN f_work w ON w.work_id = a.work_id
                WHERE w.eligible AND w.year >= ? AND a.person_id = ANY(?::uuid[]) GROUP BY a.person_id""", from, arr);
        fill(out, "q1q2", """
                SELECT a.person_id, count(DISTINCT a.work_id) FROM f_work_author a JOIN f_work w ON w.work_id = a.work_id
                JOIN f_work_quartile q ON q.work_id = a.work_id AND q.source = ? AND q.quartile IN ('Q1', 'Q2')
                WHERE w.eligible AND w.journal_article AND w.year >= ? AND a.person_id = ANY(?::uuid[]) GROUP BY a.person_id""",
                qsrc, from, arr);
        fill(out, "projectsWeighted", """
                SELECT fm.person_id, sum(CASE WHEN coalesce(fm.role, r.role_code) = 'core:principal_investigator' THEN 2 ELSE 1 END)
                FROM f_record_member fm JOIN f_record r ON r.record_id = fm.record_id
                WHERE r.eligible AND r.core_kind = 'PROJECT' AND NOT r.cancelled AND r.start_date IS NOT NULL
                  AND r.start_date <= current_date AND coalesce(r.end_date, 'infinity'::date) >= make_date(?, 1, 1)
                  AND fm.person_id = ANY(?::uuid[]) GROUP BY fm.person_id""", from, arr);
        fill(out, "ipWeighted", """
                SELECT fm.person_id, sum(CASE WHEN r.registration_date IS NOT NULL AND extract(year FROM r.registration_date) >= ? THEN 1
                    WHEN r.application_date IS NOT NULL AND extract(year FROM r.application_date) >= ? THEN 0.5 ELSE 0 END)
                FROM f_record_member fm JOIN f_record r ON r.record_id = fm.record_id
                WHERE r.eligible AND r.core_kind = 'INTELLECTUAL_PROPERTY' AND fm.person_id = ANY(?::uuid[]) GROUP BY fm.person_id""",
                from, from, arr);
        fill(out, "hIndex", """
                WITH c AS (SELECT a.person_id, cc.citations, row_number() OVER (PARTITION BY a.person_id ORDER BY cc.citations DESC) AS rk
                           FROM (SELECT DISTINCT person_id, work_id FROM f_work_author WHERE person_id = ANY(?::uuid[])) a
                           JOIN f_work w ON w.work_id = a.work_id AND w.eligible
                           JOIN f_work_citation cc ON cc.work_id = a.work_id AND cc.source = ?)
                SELECT person_id, coalesce(max(rk) FILTER (WHERE citations >= rk), 0) FROM c GROUP BY person_id""", arr, src);
        budget(out, from, arr);
        fill(out, "awards", """
                SELECT fm.person_id, count(DISTINCT r.record_id) FROM f_record_member fm JOIN f_record r ON r.record_id = fm.record_id
                WHERE r.eligible AND r.core_kind = 'AWARD' AND extract(year FROM coalesce(r.event_date, r.start_date)) >= ?
                  AND fm.person_id = ANY(?::uuid[]) GROUP BY fm.person_id""", from, arr);
        return out;
    }

    /** Converted budget of led projects started in the window (§7.1: "kurla TRY karşılığı"). */
    private void budget(Map<UUID, Map<String, Object>> out, int from, String arr) {
        String base = settings.get().baseCurrency();
        Map<String, ExchangeRates.Rate> rates = ExchangeRates.rates(jdbc, base);
        Map<UUID, List<Map<String, Object>>> amounts = new HashMap<>();
        jdbc.query("""
                SELECT fm.person_id, r.currency, extract(year FROM r.start_date)::int, sum(r.amount)
                FROM f_record_member fm JOIN f_record r ON r.record_id = fm.record_id
                WHERE r.eligible AND r.core_kind = 'PROJECT' AND NOT r.cancelled AND r.amount IS NOT NULL AND r.currency IS NOT NULL
                  AND r.start_date IS NOT NULL AND extract(year FROM r.start_date) >= ?
                  AND coalesce(fm.role, r.role_code) = 'core:principal_investigator' AND fm.person_id = ANY(?::uuid[])
                GROUP BY 1, 2, 3""", rs -> {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("currency", rs.getString(2).strip());
            a.put("year", rs.getInt(3));
            a.put("amount", rs.getBigDecimal(4));
            amounts.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(a);
        }, from, arr);
        out.forEach((p, m) -> {
            ExchangeRates.Conversion c = ExchangeRates.convert(amounts.getOrDefault(p, List.of()), rates, base);
            m.put("budgetConverted", c.totalConverted());
            m.put("budgetCurrency", base);
            Map<String, Object> unconverted = new LinkedHashMap<>();
            c.byCurrency().values().stream().filter(t -> t.unconverted().signum() > 0)
                    .forEach(t -> unconverted.put(t.currency(), t.unconverted()));
            m.put("budgetUnconverted", unconverted);
        });
    }

    /** Identity of the population passed to {@link #inputs}. */
    record People(List<UUID> ids) {
    }

    private void fill(Map<UUID, Map<String, Object>> out, String key, String sql, Object... args) {
        jdbc.query(sql, rs -> {
            Map<String, Object> m = out.get(rs.getObject(1, UUID.class));
            if (m != null) {
                m.put(key, rs.getBigDecimal(2) == null ? BigDecimal.ZERO : rs.getBigDecimal(2));
            }
        }, args);
    }

    static Map<String, BigDecimal> raw(Map<String, Object> in) {
        Map<String, BigDecimal> r = new LinkedHashMap<>();
        r.put("education", Defs.dec(in.get("graduatedWeighted")));
        r.put("publication", Defs.dec(in.get("works")).add(Defs.dec(in.get("q1q2"))));
        r.put("project", Defs.dec(in.get("projectsWeighted")));
        r.put("invention", Defs.dec(in.get("ipWeighted")));
        r.put("reputation", Defs.dec(in.get("hIndex")).add(Defs.dec(in.get("awards"))));
        r.put(BUDGET, Defs.dec(in.get("budgetConverted")));
        return r;
    }

    static double normalize(double v, double threshold, String mode) {
        if (v <= 0) {
            return 0;
        }
        double n = "LOG".equals(mode) ? Math.log1p(v) / Math.log1p(threshold) : v / threshold;
        return Math.min(1.0, n);
    }

    @Transactional
    int recomputeAll() {
        Optional<Config> cfg = published();
        if (cfg.isEmpty()) {
            return 0;
        }
        Config c = cfg.get();
        List<UUID> people = jdbc.queryForList("SELECT person_id FROM f_data_quality WHERE academic AND active", UUID.class);
        Map<UUID, Map<String, Object>> in = inputs(new People(people), c.windowYears());
        Timestamp now = Timestamp.from(Instant.now(clock));
        List<Object[]> batch = new ArrayList<>();
        for (UUID p : people) {
            Map<String, BigDecimal> raw = raw(in.get(p));
            Map<String, Object> components = new LinkedHashMap<>();
            double score = 0;
            for (String k : c.weights().keySet()) {
                double n = normalize(raw.get(k).doubleValue(), c.thresholds().get(k), c.normalization());
                score += c.weights().get(k) * n;
                components.put(k, Map.of("raw", raw.get(k), "normalized", round(n), "weight", c.weights().get(k),
                        "threshold", c.thresholds().get(k)));
            }
            components.put("inputs", in.get(p));
            components.put("windowYears", c.windowYears());
            components.put("citationSource", settings.get().citationSource());
            batch.add(new Object[]{Ids.newId(), p, c.id(), now, BigDecimal.valueOf(score * 100).setScale(4, RoundingMode.HALF_UP),
                    Json.write(components)});
        }
        jdbc.batchUpdate("INSERT INTO analytics_newton_score (id, person_id, config_id, computed_at, score, components) "
                + "VALUES (?, ?, ?, ?, ?, ?::jsonb)", batch);
        return batch.size();
    }

    private static BigDecimal round(double d) {
        return BigDecimal.valueOf(d).setScale(4, RoundingMode.HALF_UP);
    }

    /** Latest score of the person (S3: only for the person themself). */
    Optional<Map<String, Object>> latestOf(UUID personId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT s.score, s.computed_at AS "computedAt", s.components::text AS components, c.version_no AS "configVersion"
                FROM analytics_newton_score s JOIN analytics_newton_config c ON c.id = s.config_id AND c.status = 'PUBLISHED'
                WHERE s.person_id = ? ORDER BY s.computed_at DESC LIMIT 1""", personId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> r = new LinkedHashMap<>(rows.getFirst());
        r.put("components", Json.read((String) r.get("components"), MAP));
        r.put("notice", Map.of("tr", NOTICE_TR, "en", NOTICE_EN, "az", NOTICE_AZ));
        return Optional.of(r);
    }

    /**
     * Anonymous distribution of the latest scores of people whose current unit is in the scope paths
     * (null = institution). No identifiers, no ranks; hidden below k (at least 10); histogram buckets of
     * at least 5 people.
     */
    Map<String, Object> distribution(List<String> scopePaths, int k) {
        String cond = scopePaths == null ? "" : " AND d.cur_unit_path <@ " + Sql.ltreeArray(scopePaths);
        List<BigDecimal> scores = jdbc.queryForList("""
                SELECT DISTINCT ON (s.person_id) s.score FROM analytics_newton_score s
                JOIN analytics_newton_config c ON c.id = s.config_id AND c.status = 'PUBLISHED'
                JOIN f_data_quality d ON d.person_id = s.person_id AND d.academic AND d.active
                WHERE true""" + cond + " ORDER BY s.person_id, s.computed_at DESC", BigDecimal.class);
        return Distribution.of(scores.stream().map(BigDecimal::doubleValue).toList(), Math.max(10, k), 0, 100, 10);
    }

    private static Map<String, Double> doubles(String json) {
        Map<String, Object> m = Json.read(json, MAP);
        Map<String, Double> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, v instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(v))));
        return out;
    }
}
