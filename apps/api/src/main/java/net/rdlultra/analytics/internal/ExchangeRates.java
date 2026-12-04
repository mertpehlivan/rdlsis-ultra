package net.rdlultra.analytics.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Administrator-edited exchange-rate table (istatistik.md §2.9): one rate per currency and year into the
 * institution's base currency (TRY; AZN for the AZ profile), with its source label (e.g. "TCMB yıllık
 * ortalama döviz alış kuru") and date. Conversion never guesses: a currency-year without a rate stays
 * unconverted and is reported as such.
 */
@Service
class ExchangeRates {

    /** One rate: {@code rate} units of {@code base} for one unit of {@code currency} in {@code year}. */
    record Rate(String currency, String base, int year, BigDecimal rate, String source, LocalDate date) {
    }

    /** Result of converting per-(currency, year) amounts. */
    record Conversion(Map<String, CurrencyTotal> byCurrency, BigDecimal totalConverted, String base) {
    }

    /** Totals of one currency: original amount, converted part, unconverted part, the rates used and missing years. */
    record CurrencyTotal(String currency, BigDecimal amount, BigDecimal converted, BigDecimal unconverted,
                         List<Map<String, Object>> rates, List<Integer> missingYears) {
    }

    private final JdbcTemplate jdbc;
    private final DataVersions versions;
    private final AuditLog audit;
    private final Clock clock;

    ExchangeRates(JdbcTemplate jdbc, DataVersions versions, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.versions = versions;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ administration

    List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                SELECT id, version, currency, base_currency AS "baseCurrency", year, rate, source_label AS "sourceLabel",
                  to_char(rate_date, 'YYYY-MM-DD') AS "rateDate", note, updated_at AS "updatedAt"
                FROM exchange_rate WHERE deleted_at IS NULL ORDER BY base_currency, currency, year DESC""");
    }

    @Transactional
    UUID create(String currency, String base, Integer year, BigDecimal rate, String source, LocalDate date, String note,
                UUID actor) {
        validate(currency, base, year, rate, source);
        Integer dup = jdbc.queryForObject("SELECT count(*) FROM exchange_rate WHERE currency = ? AND base_currency = ? AND year = ? "
                + "AND deleted_at IS NULL", Integer.class, currency, base, year.shortValue());
        if (dup != null && dup > 0) {
            throw new DomainException.Conflict("exchange_rate_exists", currency + "/" + base + " " + year);
        }
        UUID id = Ids.newId();
        Timestamp now = Timestamp.from(Instant.now(clock));
        jdbc.update("""
                INSERT INTO exchange_rate (id, created_at, created_by, updated_at, updated_by, currency, base_currency, year, rate,
                  source_label, rate_date, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                id, now, actor, now, actor, currency, base, year.shortValue(), rate, source.strip(),
                date == null ? null : Date.valueOf(date), note);
        audit.record(AuditEntry.of("analytics.exchange_rate.create", "ExchangeRate", id).withChanges(changes(currency, base,
                year, rate, source, date)));
        versions.bump("fx");
        return id;
    }

    @Transactional
    void update(UUID id, Long version, BigDecimal rate, String source, LocalDate date, String note, UUID actor) {
        Map<String, Object> row = load(id);
        validate((String) row.get("currency"), (String) row.get("base_currency"), ((Number) row.get("year")).intValue(), rate, source);
        int n = jdbc.update("""
                UPDATE exchange_rate SET rate = ?, source_label = ?, rate_date = ?, note = ?, updated_at = ?, updated_by = ?,
                  version = version + 1 WHERE id = ? AND version = ? AND deleted_at IS NULL""",
                rate, source.strip(), date == null ? null : Date.valueOf(date), note, Timestamp.from(Instant.now(clock)), actor, id,
                version == null ? -1 : version);
        if (n == 0) {
            throw new DomainException.Conflict("stale_version", "The rate was changed by someone else");
        }
        Map<String, Object> ch = changes((String) row.get("currency"), (String) row.get("base_currency"),
                ((Number) row.get("year")).intValue(), rate, source, date);
        ch.put("previousRate", row.get("rate"));
        audit.record(AuditEntry.of("analytics.exchange_rate.update", "ExchangeRate", id).withChanges(ch));
        versions.bump("fx");
    }

    @Transactional
    void delete(UUID id, UUID actor) {
        Map<String, Object> row = load(id);
        jdbc.update("UPDATE exchange_rate SET deleted_at = ?, updated_by = ? WHERE id = ?", Timestamp.from(Instant.now(clock)), actor, id);
        audit.record(AuditEntry.of("analytics.exchange_rate.delete", "ExchangeRate", id).withChanges(Map.of(
                "currency", row.get("currency"), "year", row.get("year"), "rate", row.get("rate"))));
        versions.bump("fx");
    }

    private Map<String, Object> load(UUID id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT * FROM exchange_rate WHERE id = ? AND deleted_at IS NULL", id);
        if (r.isEmpty()) {
            throw new DomainException.NotFound("ExchangeRate", id);
        }
        return r.getFirst();
    }

    private static void validate(String currency, String base, Integer year, BigDecimal rate, String source) {
        if (currency == null || !currency.matches("^[A-Z]{3}$") || base == null || !base.matches("^[A-Z]{3}$")
                || currency.equals(base)) {
            throw new DomainException.Invalid("invalid_currency", String.valueOf(currency));
        }
        if (year == null || year < 1950 || year > 2200) {
            throw new DomainException.Invalid("invalid_year", String.valueOf(year));
        }
        if (rate == null || rate.signum() <= 0) {
            throw new DomainException.Invalid("invalid_rate", String.valueOf(rate));
        }
        if (source == null || source.isBlank() || source.length() > 300) {
            throw new DomainException.Invalid("source_required", "sourceLabel");
        }
    }

    private static Map<String, Object> changes(String currency, String base, int year, BigDecimal rate, String source, LocalDate date) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("currency", currency);
        m.put("baseCurrency", base);
        m.put("year", year);
        m.put("rate", rate);
        m.put("source", source);
        m.put("rateDate", date == null ? null : date.toString());
        return m;
    }

    // ------------------------------------------------------------------ conversion (used by metric formulas)

    /** Rates into {@code base}, keyed "CUR|year". */
    static Map<String, Rate> rates(JdbcTemplate jdbc, String base) {
        Map<String, Rate> out = new HashMap<>();
        jdbc.query("SELECT currency, base_currency, year, rate, source_label, rate_date FROM exchange_rate "
                + "WHERE base_currency = ? AND deleted_at IS NULL", rs -> {
            Rate r = new Rate(rs.getString(1).strip(), rs.getString(2).strip(), rs.getInt(3), rs.getBigDecimal(4), rs.getString(5),
                    rs.getDate(6) == null ? null : rs.getDate(6).toLocalDate());
            out.put(r.currency() + "|" + r.year(), r);
        }, base);
        return out;
    }

    /**
     * Converts amounts given per currency and year. The base currency converts at 1; a (currency, year) without a
     * rate stays in {@code unconverted} with the year listed — it is never dropped and never summed into the total.
     *
     * @param amounts rows with "currency", "year" (int) and "amount"
     */
    static Conversion convert(List<Map<String, Object>> amounts, Map<String, Rate> rates, String base) {
        Map<String, BigDecimal[]> totals = new TreeMap<>();
        Map<String, List<Map<String, Object>>> used = new HashMap<>();
        Map<String, List<Integer>> missing = new HashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> a : amounts) {
            String cur = String.valueOf(a.get("currency")).strip();
            BigDecimal amount = Defs.dec(a.get("amount"));
            Integer year = a.get("year") == null ? null : ((Number) a.get("year")).intValue();
            BigDecimal[] t = totals.computeIfAbsent(cur, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
            t[0] = t[0].add(amount);
            Rate rate = year == null ? null : rates.get(cur + "|" + year);
            if (cur.equals(base)) {
                t[1] = t[1].add(amount);
                total = total.add(amount);
            } else if (rate != null) {
                BigDecimal conv = amount.multiply(rate.rate()).setScale(2, RoundingMode.HALF_UP);
                t[1] = t[1].add(conv);
                total = total.add(conv);
                List<Map<String, Object>> l = used.computeIfAbsent(cur, k -> new ArrayList<>());
                if (l.stream().noneMatch(m -> m.get("year").equals(rate.year()))) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("year", rate.year());
                    m.put("rate", rate.rate());
                    m.put("source", rate.source());
                    m.put("date", rate.date() == null ? null : rate.date().toString());
                    l.add(m);
                }
            } else {
                t[2] = t[2].add(amount);
                List<Integer> l = missing.computeIfAbsent(cur, k -> new ArrayList<>());
                if (year != null && !l.contains(year)) {
                    l.add(year);
                }
            }
        }
        Map<String, CurrencyTotal> out = new LinkedHashMap<>();
        totals.forEach((cur, t) -> out.put(cur, new CurrencyTotal(cur, t[0], t[1], t[2],
                used.getOrDefault(cur, List.of()), missing.getOrDefault(cur, List.of()).stream().sorted().toList())));
        return new Conversion(out, total, base);
    }
}
