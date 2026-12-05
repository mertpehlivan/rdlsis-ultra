package net.rdlultra.analytics;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Independent oracle for the catalogue-completion metrics (istatistik.md §6.0). Like {@link Oracle} it reads the
 * DOMAIN tables only (never f_* facts, never engine code) and recomputes each definition in plain Java, reusing
 * only the oracle's own attribution helpers.
 */
final class OracleCatalogue {

    final Oracle o;
    final String country;
    final Map<UUID, List<String>> keywords = new HashMap<>();
    final Map<UUID, List<String>> countries = new HashMap<>();
    final Map<UUID, Map<Integer, Integer>> wosYears = new HashMap<>();
    final Map<UUID, Map<Integer, Integer>> oaYears = new HashMap<>();
    final Map<UUID, List<Object[]>> degrees = new HashMap<>(); // {level sort, country, year}
    final Map<UUID, Set<String>> languages = new HashMap<>();
    final Map<UUID, List<Object[]>> appointments = new HashMap<>(); // {position, start, end}
    final Map<UUID, Map<String, Object>> recX = new HashMap<>();
    final Map<String, BigDecimal> rates = new HashMap<>(); // CUR|year → rate into TRY
    final Map<String, String> programmeRor = new HashMap<>();

    OracleCatalogue(Oracle o, JdbcTemplate jdbc) {
        this.o = o;
        this.country = jdbc.queryForList("SELECT country_code FROM institution_settings", String.class).stream().findFirst()
                .map(s -> s.strip().toUpperCase(Locale.ROOT)).orElse("TR");
        jdbc.query("SELECT id, keywords, countries FROM publication WHERE deleted_at IS NULL", rs -> {
            UUID id = rs.getObject(1, UUID.class);
            List<String> kw = new ArrayList<>();
            for (Object k : (Object[]) rs.getArray(2).getArray()) {
                String n = String.valueOf(k).toLowerCase(Locale.ROOT).strip().replaceAll("\\s+", " ");
                if (!n.isEmpty() && !kw.contains(n)) {
                    kw.add(n);
                }
            }
            keywords.put(id, kw);
            if (rs.getArray(3) != null) {
                List<String> c = new ArrayList<>();
                for (Object k : (Object[]) rs.getArray(3).getArray()) {
                    String v = String.valueOf(k).strip().toUpperCase(Locale.ROOT);
                    if (v.matches("[A-Z]{2}") && !c.contains(v)) {
                        c.add(v);
                    }
                }
                if (!c.isEmpty()) {
                    countries.put(id, c);
                }
            }
        });
        // yearly series counts only while the source record is active and never in a future year
        jdbc.query("""
                SELECT y.publication_id, y.source, y.year, y.citations FROM publication_citation_year y
                JOIN publication_source_metric m ON m.publication_id = y.publication_id AND m.source = y.source WHERE m.active""", rs -> {
            if (rs.getInt(3) > LocalDate.now(java.time.ZoneOffset.UTC).getYear()) {
                return;
            }
            Map<UUID, Map<Integer, Integer>> target = "WOS".equals(rs.getString(2)) ? wosYears : "OPENALEX".equals(rs.getString(2)) ? oaYears : null;
            if (target != null) {
                target.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashMap<>()).put(rs.getInt(3), rs.getInt(4));
            }
        });
        jdbc.query("""
                SELECT d.person_id, coalesce(r.sort_order, 0), d.country_code, d.year, d.id FROM degree d
                LEFT JOIN ref_item r ON r.list_code = 'degree_level' AND r.code = d.level_code AND r.deleted_at IS NULL
                WHERE d.deleted_at IS NULL""", rs -> {
            degrees.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(new Object[]{rs.getInt(2),
                    rs.getString(3) == null ? null : rs.getString(3).toUpperCase(Locale.ROOT), rs.getObject(4) == null ? null : rs.getInt(4),
                    rs.getObject(5, UUID.class).toString()});
        });
        jdbc.query("SELECT person_id, language_code, native, reading, writing, speaking, listening, exam_code FROM language_skill "
                + "WHERE deleted_at IS NULL", rs -> {
            if (rs.getBoolean(3)) {
                return;
            }
            String best = null;
            for (int i = 4; i <= 7; i++) {
                String v = rs.getString(i);
                if (v != null && (best == null || v.compareTo(best) > 0)) {
                    best = v;
                }
            }
            if ((best != null && best.compareTo("B2") >= 0) || rs.getString(8) != null) {
                languages.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashSet<>()).add(rs.getString(2));
            }
        });
        jdbc.query("SELECT person_id, position_code, start_date, end_date FROM admin_appointment WHERE deleted_at IS NULL", rs -> {
            appointments.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(new Object[]{rs.getString(2),
                    rs.getDate(3).toLocalDate(), rs.getDate(4) == null ? null : rs.getDate(4).toLocalDate()});
        });
        jdbc.query("""
                SELECT id, record_type_code, funder, funder_ror, programme_code, grantor, extra::text, country_code, sdgs, internal_student,
                  role_code, scope_code FROM cv_record WHERE deleted_at IS NULL""", rs -> {
            Map<String, Object> m = new HashMap<>();
            m.put("type", rs.getString(2));
            m.put("funder", rs.getString(3));
            m.put("funderRor", rs.getString(4));
            m.put("programme", rs.getString(5));
            m.put("grantor", rs.getString(6));
            m.put("extra", net.rdlultra.shared.json.Json.read(rs.getString(7), Map.class));
            m.put("country", rs.getString(8));
            List<Integer> sdgs = new ArrayList<>();
            for (Object v : (Object[]) rs.getArray(9).getArray()) {
                sdgs.add(((Number) v).intValue());
            }
            m.put("sdgs", sdgs);
            m.put("internal", rs.getObject(10));
            m.put("scope", rs.getString(12));
            recX.put(rs.getObject(1, UUID.class), m);
        });
        jdbc.query("SELECT currency, year, rate FROM exchange_rate WHERE base_currency = 'TRY' AND deleted_at IS NULL", rs -> {
            rates.put(rs.getString(1).strip() + "|" + rs.getInt(2), rs.getBigDecimal(3));
        });
        jdbc.query("SELECT code, meta->>'ror' FROM ref_item WHERE list_code = 'funding_programme' AND deleted_at IS NULL", rs -> {
            if (rs.getString(2) != null) {
                programmeRor.put(rs.getString(1), rs.getString(2));
            }
        });
    }

    // ------------------------------------------------------------------ works

    private Map<UUID, BigDecimal> e1(UUID scope, Integer from, Integer to, String set) {
        return o.works(scope, from, to, set, false, false, p -> true);
    }

    Map<String, Long> keywords(UUID scope, Integer from, Integer to) {
        Map<String, Long> out = new TreeMap<>();
        for (UUID w : e1(scope, from, to, "E1").keySet()) {
            for (String k : keywords.getOrDefault(w, List.of())) {
                out.merge(k.length() > 200 ? k.substring(0, 200) : k, 1L, Long::sum);
            }
        }
        return out;
    }

    /** {international, known, works} (OpenAlex countries). */
    long[] international(UUID scope, Integer from, Integer to) {
        long intl = 0;
        long known = 0;
        Map<UUID, BigDecimal> ws = e1(scope, from, to, "E1");
        for (UUID w : ws.keySet()) {
            List<String> c = countries.get(w);
            if (c == null) {
                continue;
            }
            known++;
            if (c.stream().anyMatch(x -> !x.equals(country))) {
                intl++;
            }
        }
        return new long[]{intl, known, ws.size()};
    }

    Map<String, Long> partnerCountries(UUID scope, Integer from, Integer to) {
        Map<String, Long> out = new TreeMap<>();
        for (UUID w : e1(scope, from, to, "E1").keySet()) {
            for (String c : countries.getOrDefault(w, List.of())) {
                if (!c.equals(country)) {
                    out.merge(c, 1L, Long::sum);
                }
            }
        }
        return out;
    }

    /** {Σ window citations, covered works, all works} for cit.window3y. */
    long[] window3y(UUID scope, Integer from, Integer to, String source) {
        int current = LocalDate.now(java.time.ZoneOffset.UTC).getYear();
        long sum = 0;
        long covered = 0;
        Map<UUID, BigDecimal> ws = e1(scope, from, to, "E1");
        for (UUID w : ws.keySet()) {
            Oracle.Pub p = o.pubs.get(w);
            Integer cit = o.citations(p, source);
            Map<Integer, Integer> series = ("WOS".equals(source) ? wosYears : oaYears).get(w);
            if (p.year() == null || p.year() + 2 >= current || cit == null || (cit != 0 && series == null)) {
                continue;
            }
            covered++;
            for (int y = p.year(); y <= p.year() + 2; y++) {
                sum += series == null ? 0 : series.getOrDefault(y, 0);
            }
        }
        return new long[]{sum, covered, ws.size()};
    }

    /** {cited, covered} for cit.citedShare. */
    long[] cited(UUID scope, Integer from, Integer to, String source) {
        long cited = 0;
        long covered = 0;
        for (UUID w : e1(scope, from, to, "E1").keySet()) {
            Integer c = o.citations(o.pubs.get(w), source);
            if (c != null) {
                covered++;
                if (c > 0) {
                    cited++;
                }
            }
        }
        return new long[]{cited, covered};
    }

    /** Citations of each person's works in the set (primary attribution in scope, whole counting). */
    Map<UUID, Long> personCitations(UUID scope, Integer from, Integer to, String source) {
        Map<UUID, Long> out = new HashMap<>();
        for (Oracle.Pub p : o.pubs.values()) {
            if (!o.eligible(p) || (from != null && (p.year() == null || p.year() < from || p.year() > to))) {
                continue;
            }
            Set<UUID> persons = new HashSet<>();
            for (Oracle.Row r : o.setRows(p, "E1")) {
                if (r.primary() && (scope == null || o.within(r.unit(), scope))) {
                    persons.add(r.person());
                }
            }
            Integer c = o.citations(p, source);
            for (UUID person : persons) {
                out.merge(person, c == null ? 0L : c, Long::sum);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ staff

    private LocalDate ref(int year) {
        LocalDate d = LocalDate.of(year, 12, 31);
        return d.isAfter(o.today) ? o.today : d;
    }

    /** Academic staff on the reference date, with their primary membership. */
    private List<UUID> academic(UUID scope, int year) {
        LocalDate ref = ref(year);
        List<UUID> out = new ArrayList<>();
        for (UUID p : o.persons.keySet()) {
            if ("LEFT".equals(o.persons.get(p)[0]) && ref.equals(o.today)) {
                continue;
            }
            Oracle.Aff a = o.primaryOn(p, ref);
            if (a != null && o.academicPosition.getOrDefault(a.position(), false) && o.within(o.successor(a.unit()), scope)) {
                out.add(p);
            }
        }
        return out;
    }

    /** ABROAD / DOMESTIC / UNKNOWN of the highest degree obtained by the reference year. */
    Map<String, Long> abroad(UUID scope, int year) {
        Map<String, Long> out = new TreeMap<>();
        for (UUID p : academic(scope, year)) {
            Object[] best = null;
            for (Object[] d : degrees.getOrDefault(p, List.of())) {
                if (d[2] != null && (Integer) d[2] > year) {
                    continue;
                }
                if (best == null || (Integer) d[0] > (Integer) best[0]
                        || (Objects.equals(d[0], best[0]) && cmpYearDesc(d, best) < 0)) {
                    best = d;
                }
            }
            String b = best == null || best[1] == null ? "UNKNOWN" : best[1].equals(country) ? "DOMESTIC" : "ABROAD";
            out.merge(b, 1L, Long::sum);
        }
        return out;
    }

    private static int cmpYearDesc(Object[] a, Object[] b) {
        Integer ya = (Integer) a[2];
        Integer yb = (Integer) b[2];
        if (!Objects.equals(ya, yb)) {
            if (ya == null) {
                return 1;
            }
            if (yb == null) {
                return -1;
            }
            return Integer.compare(yb, ya);
        }
        return ((String) a[3]).compareTo((String) b[3]);
    }

    Map<String, Long> languages(UUID scope, int year) {
        Map<String, Long> out = new TreeMap<>();
        for (UUID p : academic(scope, year)) {
            languages.getOrDefault(p, Set.of()).forEach(l -> out.merge(l, 1L, Long::sum));
        }
        return out;
    }

    /** Gender (F/M/UNKNOWN) of people with an appointment on the reference date and a primary membership in scope. */
    Map<String, Long> managersByGender(UUID scope, int year) {
        LocalDate ref = ref(year);
        Map<String, Long> out = new TreeMap<>();
        for (UUID p : appointments.keySet()) {
            if (!o.persons.containsKey(p) || ("LEFT".equals(o.persons.get(p)[0]) && ref.equals(o.today))) {
                continue;
            }
            boolean active = appointments.get(p).stream().anyMatch(a -> !((LocalDate) a[1]).isAfter(ref)
                    && (a[2] == null || !((LocalDate) a[2]).isBefore(ref)));
            Oracle.Aff a = o.primaryOn(p, ref);
            if (active && a != null && o.within(o.successor(a.unit()), scope)) {
                String g = o.persons.get(p)[1];
                out.merge(g == null ? "UNKNOWN" : g, 1L, Long::sum);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ records

    private List<Oracle.Rec> activeProjects(UUID scope, int y) {
        return o.records("PROJECT", scope, r -> {
            LocalDate s = Oracle.date(r.start(), false);
            if (o.cancelled(r) || s == null) {
                return false;
            }
            LocalDate e = Oracle.date(r.end(), true);
            if (e == null) {
                e = "core:completed".equals(r.status()) ? s : LocalDate.MAX;
            }
            return !s.isAfter(LocalDate.of(y, 12, 31)) && !e.isBefore(LocalDate.of(y, 1, 1));
        });
    }

    private List<Oracle.Rec> activeActivities(UUID scope, int y) {
        return o.records("ACTIVITY", scope, r -> {
            LocalDate s = Oracle.date(r.start(), false) != null ? Oracle.date(r.start(), false) : Oracle.date(r.event(), false);
            if (s == null) {
                return false;
            }
            LocalDate e = r.end() != null ? Oracle.date(r.end(), true) : r.ongoing() ? LocalDate.MAX : s;
            return !s.isAfter(LocalDate.of(y, 12, 31)) && !e.isBefore(LocalDate.of(y, 1, 1));
        });
    }

    String funderKey(UUID id) {
        Map<String, Object> x = recX.get(id);
        String ror = norm((String) x.get("funderRor"));
        if (ror == null && x.get("programme") != null) {
            ror = norm(programmeRor.get((String) x.get("programme")));
        }
        if (ror != null) {
            return "ror:" + ror.replaceFirst("^https?://ror\\.org/", "");
        }
        String name = norm((String) x.get("funder"));
        if (name != null) {
            return "name:" + name;
        }
        return x.get("programme") == null ? "UNKNOWN" : "programme:" + x.get("programme");
    }

    private static String norm(String s) {
        if (s == null) {
            return null;
        }
        String n = s.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return n.isEmpty() ? null : n;
    }

    Map<String, Long> projectsByFunder(UUID scope, int y) {
        Map<String, Long> out = new TreeMap<>();
        activeProjects(scope, y).forEach(r -> out.merge(funderKey(r.id()), 1L, Long::sum));
        return out;
    }

    @SuppressWarnings("unchecked")
    Map<String, Long> projectsByCollaboration(UUID scope, int y) {
        Map<String, Long> out = new TreeMap<>();
        for (Oracle.Rec r : activeProjects(scope, y)) {
            Object ps = ((Map<String, Object>) recX.get(r.id()).get("extra")).get("partners");
            List<Map<String, Object>> partners = ps instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
            Set<String> cs = new HashSet<>();
            partners.forEach(p -> {
                Object c = p.get("country");
                if (c != null && String.valueOf(c).matches("[A-Za-z]{2}")) {
                    cs.add(String.valueOf(c).toUpperCase(Locale.ROOT));
                }
            });
            String k = partners.isEmpty() ? "NONE" : cs.stream().anyMatch(c -> !c.equals(country)) ? "INTERNATIONAL"
                    : !cs.isEmpty() ? "NATIONAL" : "UNKNOWN_COUNTRY";
            out.merge(k, 1L, Long::sum);
        }
        return out;
    }

    Map<String, Long> activitiesByCountry(UUID scope, int y) {
        Map<String, Long> out = new TreeMap<>();
        activeActivities(scope, y).forEach(r -> {
            Object c = recX.get(r.id()).get("country");
            out.merge(c == null ? "UNKNOWN" : String.valueOf(c), 1L, Long::sum);
        });
        return out;
    }

    Map<String, Long> activitiesBySdg(UUID scope, int y) {
        Map<String, Long> out = new TreeMap<>();
        for (Oracle.Rec r : activeActivities(scope, y)) {
            @SuppressWarnings("unchecked")
            List<Integer> s = (List<Integer>) recX.get(r.id()).get("sdgs");
            s.forEach(v -> out.merge(String.valueOf(v), 1L, Long::sum));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    Map<String, Long> awardsByGrantor(UUID scope, int y) {
        Map<String, Long> out = new TreeMap<>();
        for (Oracle.Rec r : o.records("AWARD", scope, rr -> Objects.equals(Oracle.year(Oracle.date(rr.event() != null ? rr.event() : rr.start(),
                false)), y))) {
            Map<String, Object> x = recX.get(r.id());
            Object body = ((Map<String, Object>) x.get("extra")).get("awarding_body");
            String k = body != null && !String.valueOf(body).isBlank() ? "body:" + String.valueOf(body).strip()
                    : norm((String) x.get("grantor")) == null ? "UNKNOWN" : "name:" + norm((String) x.get("grantor"));
            out.merge(k, 1L, Long::sum);
        }
        return out;
    }

    Map<String, Long> supervisionsByOrigin(UUID scope, int y) {
        Map<String, Long> out = new TreeMap<>();
        for (Oracle.Rec r : o.records("SUPERVISION", scope, rr -> rr.subType() != null && o.main(rr) && rr.end() != null && !rr.ongoing()
                && !o.cancelled(rr) && Objects.equals(Oracle.year(Oracle.date(rr.end(), true)), y))) {
            Object v = recX.get(r.id()).get("internal");
            out.merge(v == null ? "UNKNOWN" : Boolean.TRUE.equals(v) ? "INTERNAL" : "EXTERNAL", 1L, Long::sum);
        }
        return out;
    }

    long inventors(UUID scope, int y) {
        Set<UUID> people = new HashSet<>();
        for (Oracle.Rec r : o.records("INTELLECTUAL_PROPERTY", scope, rr -> Objects.equals(Oracle.year(Oracle.date(rr.registration(), false)), y))) {
            o.memberUnits(r).forEach((p, u) -> {
                if (o.within(u, scope)) {
                    people.add(p);
                }
            });
        }
        return people.size();
    }

    /** Per currency: {amount, converted, unconverted} of scholarships by award year. */
    Map<String, BigDecimal[]> scholarships(UUID scope, int y) {
        Map<String, BigDecimal[]> out = new TreeMap<>();
        for (Oracle.Rec r : o.records("AWARD", scope, rr -> "core:scholarship".equals(recX.get(rr.id()).get("type"))
                && Objects.equals(Oracle.year(Oracle.date(rr.event() != null ? rr.event() : rr.start(), false)), y))) {
            add(out, r, y);
        }
        return out;
    }

    /** Per currency: {amount, converted, unconverted} of projects started in year y (start-year rates). */
    Map<String, BigDecimal[]> budgetConverted(UUID scope, int y) {
        Map<String, BigDecimal[]> out = new TreeMap<>();
        for (Oracle.Rec r : o.records("PROJECT", scope, rr -> !o.cancelled(rr) && Objects.equals(Oracle.year(Oracle.date(rr.start(), false)), y))) {
            add(out, r, y);
        }
        return out;
    }

    private void add(Map<String, BigDecimal[]> out, Oracle.Rec r, int y) {
        if (r.amount() == null || r.currency() == null) {
            return;
        }
        BigDecimal[] t = out.computeIfAbsent(r.currency().strip(), k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
        t[0] = t[0].add(r.amount());
        BigDecimal rate = "TRY".equals(r.currency()) ? BigDecimal.ONE : rates.get(r.currency().strip() + "|" + y);
        if (rate == null) {
            t[2] = t[2].add(r.amount());
        } else {
            t[1] = t[1].add(r.amount().multiply(rate).setScale(2, RoundingMode.HALF_UP));
        }
    }

    /** Annual teaching value per person and academic year (mean of autumn and spring sums). */
    Map<String, BigDecimal> teachingAnnual(UUID scope, String academicYear) {
        Map<UUID, BigDecimal[]> load = new HashMap<>();
        for (Oracle.Rec r : o.recs.values()) {
            if (!r.kind().equals("TEACHING") || !academicYear.equals(r.academicYear()) || !o.members.containsKey(r.id())) {
                continue;
            }
            o.memberUnits(r).forEach((p, u) -> {
                if (!o.within(u, scope)) {
                    return;
                }
                BigDecimal h = (r.theory() == null ? BigDecimal.ZERO : r.theory()).add(r.practice() == null ? BigDecimal.ZERO : r.practice());
                BigDecimal[] t = load.computeIfAbsent(p, k -> new BigDecimal[]{null, null});
                if ("core:fall".equals(r.semester())) {
                    t[0] = (t[0] == null ? BigDecimal.ZERO : t[0]).add(h);
                } else if ("core:spring".equals(r.semester())) {
                    t[1] = (t[1] == null ? BigDecimal.ZERO : t[1]).add(h);
                }
            });
        }
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        load.forEach((p, t) -> {
            int n = (t[0] == null ? 0 : 1) + (t[1] == null ? 0 : 1);
            if (n > 0) {
                BigDecimal sum = (t[0] == null ? BigDecimal.ZERO : t[0]).add(t[1] == null ? BigDecimal.ZERO : t[1]);
                out.put(p.toString(), sum.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_UP));
            }
        });
        return out;
    }

    static List<Map.Entry<String, Long>> top(Map<String, Long> m, int n) {
        return m.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry.comparingByKey())).limit(n).toList();
    }
}
