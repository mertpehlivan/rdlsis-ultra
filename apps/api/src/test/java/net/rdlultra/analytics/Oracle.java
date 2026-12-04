package net.rdlultra.analytics;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Independent accuracy oracle (istatistik.md §6.0). Reads the DOMAIN tables with plain SQL (never the
 * fact tables, never engine code) and recomputes the counting contract in straightforward Java:
 * eligibility, publication-year membership, primary unit, FTE shares, unit lineage, 1/n fractions,
 * citations per source, quartile buckets, staff on 31 December, record rules.
 */
final class Oracle {

    record Unit(UUID id, UUID parent, String path) {
    }

    record Aff(UUID id, UUID unit, String position, boolean primary, int fte, LocalDate start, LocalDate end) {
        boolean on(LocalDate d) {
            return !start.isAfter(d) && (end == null || !end.isBefore(d));
        }
    }

    record Contributor(int position, UUID person, boolean confirmed, boolean corresponding, String match) {
    }

    record Pub(UUID id, Integer year, String date, String type, boolean retractedFlag, String source, String visibility,
               String addressMatch, Integer authorCount, String oa, BigDecimal fwci, BigDecimal percentile, List<Integer> sdgs) {
    }

    record Member(UUID person, String role) {
    }

    record Rec(UUID id, String kind, String subType, String status, String start, String end, boolean ongoing, String event,
               String application, String registration, BigDecimal amount, String currency, String advisorRole,
               String academicYear, String semester, BigDecimal theory, BigDecimal practice, String visibility) {
    }

    /** One attribution row of an internal author. */
    record Row(UUID person, UUID unit, boolean primary, BigDecimal share, boolean inPeriod, String title) {
    }

    final LocalDate today = LocalDate.now(ZoneOffset.UTC);
    final Map<UUID, Unit> units = new HashMap<>();
    final Map<UUID, UUID> lineage = new HashMap<>();
    final Map<UUID, List<Aff>> affs = new HashMap<>();
    final Map<UUID, List<Object[]>> titles = new HashMap<>();
    final Map<UUID, String[]> persons = new HashMap<>(); // status, gender
    final Map<String, Boolean> academicPosition = new HashMap<>();
    final Set<String> journalTypes = new HashSet<>();
    final Map<String, Boolean> oaOpen = new HashMap<>();
    final Map<String, Boolean> supervisionMain = new HashMap<>();
    final Map<UUID, Pub> pubs = new LinkedHashMap<>();
    final Map<UUID, List<Contributor>> contributors = new HashMap<>();
    final Map<UUID, Map<String, Object[]>> metrics = new HashMap<>(); // source -> {citations, alt, active}
    final Map<UUID, Map<String, Object[]>> quartiles = new HashMap<>(); // source -> {best, proxy}
    final Map<UUID, Set<String>> indexes = new HashMap<>();
    final Set<UUID> retractedByRelation = new HashSet<>();
    final Map<UUID, Rec> recs = new LinkedHashMap<>();
    final Map<UUID, List<Member>> members = new HashMap<>();

    Oracle(JdbcTemplate jdbc) {
        jdbc.query("SELECT id, parent_id, path::text FROM org_unit WHERE deleted_at IS NULL", rs -> {
            units.put(rs.getObject(1, UUID.class), new Unit(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)));
        });
        jdbc.query("SELECT predecessor_id, successor_id FROM unit_lineage WHERE kind IN ('MERGE','RENAME','TRANSFER') "
                + "ORDER BY effective_date, created_at", rs -> {
            lineage.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
        });
        jdbc.query("SELECT id, person_id, unit_id, staff_position, is_primary, fte_percent, start_date, end_date FROM affiliation "
                + "WHERE deleted_at IS NULL", rs -> {
            affs.computeIfAbsent(rs.getObject(2, UUID.class), k -> new ArrayList<>()).add(new Aff(rs.getObject(1, UUID.class),
                    rs.getObject(3, UUID.class), rs.getString(4), rs.getBoolean(5), rs.getInt(6), rs.getDate(7).toLocalDate(),
                    rs.getDate(8) == null ? null : rs.getDate(8).toLocalDate()));
        });
        jdbc.query("SELECT person_id, title_code, conferred_on FROM academic_title_award WHERE deleted_at IS NULL", rs -> {
            titles.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                    .add(new Object[]{rs.getString(2), rs.getDate(3) == null ? LocalDate.MIN : rs.getDate(3).toLocalDate()}); // undated = oldest (Ş1)
        });
        jdbc.query("SELECT id, status, gender FROM person WHERE deleted_at IS NULL", rs -> {
            persons.put(rs.getObject(1, UUID.class), new String[]{rs.getString(2), rs.getString(3)});
        });
        jdbc.query("SELECT list_code, code, meta::text FROM ref_item WHERE deleted_at IS NULL", rs -> {
            String list = rs.getString(1);
            String meta = rs.getString(3);
            if (list.equals("staff_position")) {
                academicPosition.put(rs.getString(2), meta.contains("\"academic\": true") || meta.contains("\"academic\":true"));
            } else if (list.equals("open_access_status")) {
                oaOpen.put(rs.getString(2), meta.contains("\"open\": true") || meta.contains("\"open\":true"));
            } else if (list.equals("supervision_role")) {
                supervisionMain.put(rs.getString(2), meta.contains("\"main\": true") || meta.contains("\"main\":true"));
            } else if (list.equals("publication_type") && (meta.contains("\"journalArticle\": true") || meta.contains("\"journalArticle\":true"))) {
                journalTypes.add(rs.getString(2));
            }
        });
        jdbc.query("SELECT id, year, publication_date, publication_type, is_retracted, source, visibility, institution_address_match, "
                + "author_count, open_access, fwci, citation_percentile, sdgs FROM publication WHERE deleted_at IS NULL", rs -> {
            java.sql.Array arr = rs.getArray(13);
            List<Integer> sdgs = new ArrayList<>();
            for (Object o : (Object[]) arr.getArray()) {
                sdgs.add(((Number) o).intValue());
            }
            pubs.put(rs.getObject(1, UUID.class), new Pub(rs.getObject(1, UUID.class), rs.getObject(2) == null ? null : rs.getInt(2),
                    rs.getString(3), rs.getString(4), rs.getBoolean(5), rs.getString(6), rs.getString(7), rs.getString(8),
                    rs.getObject(9) == null ? null : rs.getInt(9), rs.getString(10), rs.getBigDecimal(11), rs.getBigDecimal(12), sdgs));
        });
        jdbc.query("SELECT publication_id, position, person_id, confirmed, is_corresponding, institution_match FROM publication_contributor", rs -> {
            contributors.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(new Contributor(rs.getInt(2),
                    rs.getObject(3, UUID.class), rs.getBoolean(4), rs.getBoolean(5), rs.getString(6)));
        });
        jdbc.query("SELECT publication_id, source, citations, citations_alt, active FROM publication_source_metric", rs -> {
            metrics.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashMap<>()).put(rs.getString(2),
                    new Object[]{rs.getObject(3) == null ? null : rs.getInt(3), rs.getObject(4) == null ? null : rs.getInt(4), rs.getBoolean(5)});
        });
        jdbc.query("SELECT publication_id, source, best_quartile, proxy_year FROM publication_quartile", rs -> {
            quartiles.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashMap<>()).put(rs.getString(2),
                    new Object[]{rs.getString(3), rs.getBoolean(4)});
        });
        jdbc.query("SELECT publication_id, index_code FROM publication_index", rs -> {
            indexes.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashSet<>()).add(rs.getString(2));
        });
        jdbc.query("SELECT to_id FROM publication_relation WHERE kind = 'RETRACTION_OF'", rs -> {
            retractedByRelation.add(rs.getObject(1, UUID.class));
        });
        jdbc.query("""
                SELECT id, core_kind, sub_type, status_code, period_start, period_end, period_ongoing, event_date, application_date,
                  registration_date, amount, currency, advisor_role, academic_year, semester_code, weekly_theory_hours,
                  weekly_practice_hours, visibility FROM cv_record WHERE deleted_at IS NULL""", rs -> {
            recs.put(rs.getObject(1, UUID.class), new Rec(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getString(6), rs.getBoolean(7), rs.getString(8), rs.getString(9), rs.getString(10),
                    rs.getBigDecimal(11), rs.getString(12), rs.getString(13), rs.getString(14), rs.getString(15), rs.getBigDecimal(16),
                    rs.getBigDecimal(17), rs.getString(18)));
        });
        jdbc.query("SELECT record_id, person_id, role, position FROM record_participant WHERE person_id IS NOT NULL AND confirmed "
                + "ORDER BY position", rs -> {
            List<Member> l = members.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>());
            UUID p = rs.getObject(2, UUID.class);
            if (l.stream().noneMatch(m -> m.person().equals(p))) {
                l.add(new Member(p, rs.getString(3)));
            }
        });
    }

    // ------------------------------------------------------------------ people and units

    UUID successor(UUID u) {
        UUID cur = u;
        for (int i = 0; i < 20 && lineage.containsKey(cur); i++) {
            cur = lineage.get(cur);
        }
        return cur;
    }

    boolean within(UUID unit, UUID scope) {
        if (scope == null) {
            return true;
        }
        if (unit == null) {
            return false;
        }
        String p = units.get(unit).path();
        String s = units.get(scope).path();
        return p.equals(s) || p.startsWith(s + ".");
    }

    /** Child of parent containing the unit, "DIRECT" or "UNASSIGNED". */
    String bucket(UUID unit, UUID parent) {
        if (unit == null) {
            return "UNASSIGNED";
        }
        if (unit.equals(parent)) {
            return "DIRECT";
        }
        UUID cur = unit;
        while (cur != null && !parent.equals(units.get(cur).parent())) {
            cur = units.get(cur).parent();
        }
        return cur == null ? "OUTSIDE" : cur.toString();
    }

    List<Aff> activeOn(UUID person, LocalDate d) {
        if (d == null) {
            return List.of();
        }
        return affs.getOrDefault(person, List.of()).stream().filter(a -> a.on(d)).toList();
    }

    Aff primaryOn(UUID person, LocalDate d) {
        return activeOn(person, d).stream().sorted(Comparator.comparing((Aff a) -> !a.primary())
                .thenComparing(a -> -a.fte()).thenComparing(Aff::start).thenComparing(Aff::id)).findFirst().orElse(null);
    }

    LocalDate refDate(UUID person, Integer year, String date) {
        if (year == null) {
            return null;
        }
        if (date != null && date.matches("\\d{4}-\\d{2}-\\d{2}")) {
            LocalDate d = LocalDate.parse(date);
            if (d.getYear() == year && !activeOn(person, d).isEmpty()) {
                return d;
            }
        }
        LocalDate jan1 = LocalDate.of(year, 1, 1);
        LocalDate dec31 = LocalDate.of(year, 12, 31);
        LocalDate best = null;
        for (Aff a : affs.getOrDefault(person, List.of())) {
            if (!a.start().isAfter(dec31) && (a.end() == null || !a.end().isBefore(jan1))) {
                LocalDate last = a.end() == null || a.end().isAfter(dec31) ? dec31 : a.end();
                if (best == null || last.isAfter(best)) {
                    best = last;
                }
            }
        }
        return best;
    }

    String titleOn(UUID person, LocalDate d) {
        return titles.getOrDefault(person, List.of()).stream().filter(t -> !((LocalDate) t[1]).isAfter(d))
                .max(Comparator.comparing(t -> (LocalDate) t[1])).map(t -> (String) t[0]).orElse(null);
    }

    UUID currentUnit(UUID person) {
        Aff a = primaryOn(person, today);
        return a == null ? null : successor(a.unit());
    }

    // ------------------------------------------------------------------ works

    boolean retracted(Pub p) {
        return p.retractedFlag() || retractedByRelation.contains(p.id());
    }

    boolean removed(Pub p) {
        Map<String, Object[]> m = metrics.getOrDefault(p.id(), Map.of());
        return !"MANUAL".equals(p.source()) && !m.isEmpty() && m.values().stream().noneMatch(x -> (Boolean) x[2]);
    }

    List<Contributor> internal(Pub p) {
        Map<UUID, Contributor> first = new LinkedHashMap<>();
        contributors.getOrDefault(p.id(), List.of()).stream().sorted(Comparator.comparingInt(Contributor::position))
                .filter(c -> c.person() != null && c.confirmed()).forEach(c -> first.putIfAbsent(c.person(), c));
        return new ArrayList<>(first.values());
    }

    boolean eligible(Pub p) {
        return !retracted(p) && !removed(p) && !internal(p).isEmpty();
    }

    boolean e2(Pub p) {
        return Set.of("MATCHED", "CONFIRMED").contains(p.addressMatch())
                || contributors.getOrDefault(p.id(), List.of()).stream().anyMatch(c -> Set.of("MATCHED", "CONFIRMED").contains(c.match()));
    }

    int n(Pub p) {
        return Math.max(1, Math.max(p.authorCount() == null ? 0 : p.authorCount(), contributors.getOrDefault(p.id(), List.of()).size()));
    }

    List<Row> rows(Pub p) {
        List<Row> out = new ArrayList<>();
        BigDecimal inv = BigDecimal.ONE.divide(BigDecimal.valueOf(n(p)), MathContext.DECIMAL64);
        for (Contributor c : internal(p)) {
            LocalDate d = refDate(c.person(), p.year(), p.date());
            List<Aff> active = activeOn(c.person(), d);
            Aff primary = primaryOn(c.person(), d);
            if (active.isEmpty()) {
                out.add(new Row(c.person(), null, true, inv, false, titleOn(c.person(), today)));
                continue;
            }
            int total = active.stream().mapToInt(Aff::fte).sum();
            for (Aff a : active) {
                out.add(new Row(c.person(), successor(a.unit()), a == primary,
                        inv.multiply(BigDecimal.valueOf(a.fte())).divide(BigDecimal.valueOf(total), MathContext.DECIMAL64), true,
                        titleOn(c.person(), d)));
            }
        }
        return out;
    }

    /** Attribution rows of a work under a work set, unit = attributed unit (null = unassigned). */
    List<Row> setRows(Pub p, String set) {
        List<Row> out = new ArrayList<>();
        for (Row r : rows(p)) {
            switch (set) {
                case "E1" -> {
                    if (r.inPeriod()) {
                        out.add(r);
                    }
                }
                case "E2" -> out.add(r.inPeriod() ? r : new Row(r.person(), null, r.primary(), r.share(), false, r.title()));
                default -> out.add(new Row(r.person(), currentUnit(r.person()), r.primary(), r.share(), r.inPeriod(), r.title()));
            }
        }
        if ("E2".equals(set) && !e2(p)) {
            return List.of();
        }
        return out;
    }

    /** Works counted for a scope with their value (1 for whole counting, Σ shares for fractional). */
    Map<UUID, BigDecimal> works(UUID scope, Integer from, Integer to, String set, boolean fractional, boolean publicOnly,
                                java.util.function.Predicate<Pub> filter) {
        Map<UUID, BigDecimal> out = new LinkedHashMap<>();
        for (Pub p : pubs.values()) {
            if (!eligible(p) || (publicOnly && !"PUBLIC".equals(p.visibility())) || !filter.test(p)) {
                continue;
            }
            if (from != null && (p.year() == null || p.year() < from || p.year() > to)) {
                continue;
            }
            BigDecimal v = BigDecimal.ZERO;
            boolean in = false;
            for (Row r : setRows(p, set)) {
                if (!fractional && !r.primary()) {
                    continue;
                }
                if (scope == null || within(r.unit(), scope)) {
                    in = true;
                    v = v.add(r.share());
                }
            }
            if (in) {
                out.put(p.id(), fractional ? v : BigDecimal.ONE);
            }
        }
        return out;
    }

    BigDecimal pubCount(UUID scope, Integer from, Integer to, String set, boolean fractional) {
        return works(scope, from, to, set, fractional, false, p -> true).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Buckets of the children of parent: whole = distinct works per bucket; fractional = Σ shares per bucket. */
    Map<String, BigDecimal> pubByUnit(UUID parent, Integer from, Integer to, boolean fractional) {
        Map<String, BigDecimal> out = new TreeMap<>();
        for (Pub p : pubs.values()) {
            if (!eligible(p) || (from != null && (p.year() == null || p.year() < from || p.year() > to))) {
                continue;
            }
            Map<String, BigDecimal> per = new HashMap<>();
            for (Row r : setRows(p, "E1")) {
                if (!fractional && !r.primary()) {
                    continue;
                }
                if (parent != null && !within(r.unit(), parent)) {
                    continue;
                }
                String b = bucket(r.unit(), parent);
                per.merge(b, fractional ? r.share() : BigDecimal.ONE, fractional ? BigDecimal::add : (a, c) -> BigDecimal.ONE);
            }
            per.forEach((k, v) -> out.merge(k, v, BigDecimal::add));
        }
        return out;
    }

    Integer citations(Pub p, String source) {
        Map<String, Object[]> m = metrics.getOrDefault(p.id(), Map.of());
        if ("WOS_ALL".equals(source)) {
            Object[] w = m.get("WOS");
            return w == null || !(Boolean) w[2] ? null : (Integer) w[1];
        }
        Object[] x = m.get(source);
        return x == null || !(Boolean) x[2] ? null : (Integer) x[0];
    }

    long citToWorks(UUID scope, Integer from, Integer to, String source) {
        long sum = 0;
        for (UUID id : works(scope, from, to, "E1", false, false, p -> true).keySet()) {
            Integer c = citations(pubs.get(id), source);
            sum += c == null ? 0 : c;
        }
        return sum;
    }

    long covered(UUID scope, Integer from, Integer to, String source) {
        return works(scope, from, to, "E1", false, false, p -> true).keySet().stream()
                .filter(id -> citations(pubs.get(id), source) != null).count();
    }

    int hIndex(UUID scope, Integer from, Integer to, String source) {
        List<Integer> c = new ArrayList<>();
        for (UUID id : works(scope, from, to, "E1", false, false, p -> true).keySet()) {
            Integer v = citations(pubs.get(id), source);
            if (v != null) {
                c.add(v);
            }
        }
        c.sort(Comparator.reverseOrder());
        int h = 0;
        for (int i = 0; i < c.size(); i++) {
            if (c.get(i) >= i + 1) {
                h = i + 1;
            }
        }
        return h;
    }

    Map<String, Long> quartiles(UUID scope, Integer from, Integer to, String source) {
        Map<String, Long> out = new TreeMap<>();
        for (UUID id : works(scope, from, to, "E1", false, false, p -> journalTypes.contains(p.type())).keySet()) {
            Object[] q = quartiles.getOrDefault(id, Map.of()).get(source);
            String b;
            if (q == null) {
                b = "NOT_IN_SOURCE";
            } else if (q[0] == null || ((String) q[0]).isBlank() || ((String) q[0]).strip().equals("-")) {
                b = "NONE";
            } else {
                String v = ((String) q[0]).strip().toUpperCase();
                b = Set.of("Q1", "Q2", "Q3", "Q4").contains(v) ? v : "UNCLASSIFIED";
            }
            out.merge(b, 1L, Long::sum);
        }
        return out;
    }

    long[] openAccess(UUID scope, Integer from, Integer to) {
        long open = 0;
        long known = 0;
        for (UUID id : works(scope, from, to, "E1", false, false, p -> true).keySet()) {
            String oa = pubs.get(id).oa();
            if (oa != null && oaOpen.containsKey(oa)) {
                known++;
                if (oaOpen.get(oa)) {
                    open++;
                }
            }
        }
        return new long[]{open, known};
    }

    // ------------------------------------------------------------------ staff

    long staffAcademic(UUID scope, int year) {
        LocalDate ref = LocalDate.of(year, 12, 31).isAfter(today) ? today : LocalDate.of(year, 12, 31);
        long n = 0;
        for (UUID p : persons.keySet()) {
            if ("LEFT".equals(persons.get(p)[0]) && ref.equals(today)) {
                continue;
            }
            Aff a = primaryOn(p, ref);
            if (a == null || !academicPosition.getOrDefault(a.position(), false)) {
                continue;
            }
            if (within(successor(a.unit()), scope)) {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ records

    static LocalDate date(String v, boolean upper) {
        if (v == null) {
            return null;
        }
        if (v.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return LocalDate.parse(v);
        }
        if (v.matches("\\d{4}-\\d{2}")) {
            YearMonth ym = YearMonth.parse(v);
            return upper ? ym.atEndOfMonth() : ym.atDay(1);
        }
        if (v.matches("\\d{4}")) {
            int y = Integer.parseInt(v);
            return upper ? LocalDate.of(y, 12, 31) : LocalDate.of(y, 1, 1);
        }
        return null;
    }

    LocalDate anchor(Rec r) {
        LocalDate d = date(r.start(), false);
        if (d == null) {
            d = date(r.event(), false);
        }
        if (d == null) {
            d = date(r.application(), false);
        }
        if (d == null) {
            d = date(r.registration(), false);
        }
        if (d == null && r.academicYear() != null) {
            int ay = Integer.parseInt(r.academicYear().substring(0, 4));
            d = "core:spring".equals(r.semester()) ? LocalDate.of(ay + 1, 3, 1)
                    : "core:summer".equals(r.semester()) ? LocalDate.of(ay + 1, 7, 1) : LocalDate.of(ay, 10, 1);
        }
        return d;
    }

    /** Units of the record's members on the anchor date (today's unit when none then). */
    Map<UUID, UUID> memberUnits(Rec r) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        LocalDate a = anchor(r);
        for (Member m : members.getOrDefault(r.id(), List.of())) {
            Aff af = primaryOn(m.person(), a);
            out.put(m.person(), af != null ? successor(af.unit()) : currentUnit(m.person()));
        }
        return out;
    }

    boolean recordIn(Rec r, UUID scope) {
        return memberUnits(r).values().stream().anyMatch(u -> within(u, scope));
    }

    List<Rec> records(String kind, UUID scope, java.util.function.Predicate<Rec> p) {
        return recs.values().stream().filter(r -> r.kind().equals(kind) && members.containsKey(r.id()) && p.test(r)
                && recordIn(r, scope)).toList();
    }

    static Integer year(LocalDate d) {
        return d == null ? null : d.getYear();
    }

    boolean cancelled(Rec r) {
        return "core:cancelled".equals(r.status());
    }

    long prjStarted(UUID scope, int y) {
        return records("PROJECT", scope, r -> !cancelled(r) && Objects.equals(year(date(r.start(), false)), y)).size();
    }

    long prjActive(UUID scope, int y) {
        return records("PROJECT", scope, r -> {
            LocalDate s = date(r.start(), false);
            if (cancelled(r) || s == null) {
                return false;
            }
            LocalDate e = date(r.end(), true);
            if (e == null) {
                e = "core:completed".equals(r.status()) ? s : LocalDate.MAX;
            }
            return !s.isAfter(LocalDate.of(y, 12, 31)) && !e.isBefore(LocalDate.of(y, 1, 1));
        }).size();
    }

    Map<String, BigDecimal> budget(UUID scope, int y) {
        Map<String, BigDecimal> out = new TreeMap<>();
        for (Rec r : records("PROJECT", scope, r -> !cancelled(r) && Objects.equals(year(date(r.start(), false)), y))) {
            if (r.amount() != null && r.currency() != null) {
                out.merge(r.currency(), r.amount(), BigDecimal::add);
            }
        }
        return out;
    }

    long ipGrants(UUID scope, int y) {
        return records("INTELLECTUAL_PROPERTY", scope, r -> Objects.equals(year(date(r.registration(), false)), y)).size();
    }

    boolean main(Rec r) {
        return r.advisorRole() == null || supervisionMain.getOrDefault(r.advisorRole(), true);
    }

    long supGraduated(UUID scope, int y, boolean mainRole) {
        return records("SUPERVISION", scope, r -> r.subType() != null && main(r) == mainRole && r.end() != null && !r.ongoing()
                && !cancelled(r) && Objects.equals(year(date(r.end(), true)), y)).size();
    }

    long awards(UUID scope, int y) {
        return records("AWARD", scope, r -> Objects.equals(year(date(r.event() != null ? r.event() : r.start(), false)), y)).size();
    }

    long activities(UUID scope, int y) {
        return records("ACTIVITY", scope, r -> {
            LocalDate s = date(r.start(), false) != null ? date(r.start(), false) : date(r.event(), false);
            if (s == null) {
                return false;
            }
            LocalDate e = r.end() != null ? date(r.end(), true) : r.ongoing() ? LocalDate.MAX : s;
            return !s.isAfter(LocalDate.of(y, 12, 31)) && !e.isBefore(LocalDate.of(y, 1, 1));
        }).size();
    }

    /** Mean weekly load per teaching person in the term (members attributed on the term date). */
    BigDecimal teachingMean(UUID scope, String academicYear, String semester) {
        Map<UUID, BigDecimal> load = new HashMap<>();
        for (Rec r : recs.values()) {
            if (!r.kind().equals("TEACHING") || !academicYear.equals(r.academicYear()) || !semester.equals(r.semester())
                    || !members.containsKey(r.id())) {
                continue;
            }
            Map<UUID, UUID> mu = memberUnits(r);
            for (Map.Entry<UUID, UUID> e : mu.entrySet()) {
                if (within(e.getValue(), scope)) {
                    BigDecimal h = (r.theory() == null ? BigDecimal.ZERO : r.theory()).add(r.practice() == null ? BigDecimal.ZERO : r.practice());
                    load.merge(e.getKey(), h, BigDecimal::add);
                }
            }
        }
        if (load.isEmpty()) {
            return null;
        }
        return load.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(load.size()), 2, java.math.RoundingMode.HALF_UP);
    }
}
