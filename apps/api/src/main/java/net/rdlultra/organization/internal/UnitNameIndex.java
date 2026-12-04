package net.rdlultra.organization.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.text.Slugs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * U1 (duplicate units). At startup: fills {@code org_unit.name_key} where missing, reports active duplicates (same
 * parent, same folded default-locale name) and — only when there are none — creates the partial unique index
 * {@code ux_org_unit_parent_name}. Existing duplicates never fail a migration or the start; they are logged and
 * exposed as the gauge {@code rdlultra_org_duplicate_units} until an administrator merges them (unit merge), after
 * which the next start adds the index. The service rejects new duplicates either way (409 duplicate_unit).
 */
@Component
@Order(15)
class UnitNameIndex implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(UnitNameIndex.class);
    static final String INDEX = "ux_org_unit_parent_name";

    private final JdbcTemplate jdbc;
    private final InstitutionInfo institution;
    private final AtomicInteger duplicates = new AtomicInteger();

    UnitNameIndex(JdbcTemplate jdbc, InstitutionInfo institution, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.institution = institution;
        Gauge.builder("rdlultra_org_duplicate_units", duplicates, AtomicInteger::get)
                .description("Active units sharing parent and folded name (U1 data quality)").register(meters);
    }

    @Override
    public void run(ApplicationArguments args) {
        refresh();
    }

    /** Backfill + duplicate report + index; returns the number of units involved in duplicates. */
    int refresh() {
        String locale = institution.current().map(InstitutionInfo.Institution::defaultLocale).orElse(Locales.TR);
        for (Map<String, Object> row : jdbc.queryForList("select id, name::text as name from org_unit where name_key is null")) {
            @SuppressWarnings("unchecked")
            Map<String, String> name = Json.read((String) row.get("name"), Map.class);
            String value = name.getOrDefault(locale, name.values().stream().filter(v -> v != null).findFirst().orElse(""));
            jdbc.update("update org_unit set name_key = ? where id = ?",
                    Slugs.fold(value).replaceAll("[^a-z0-9]+", " ").strip(), row.get("id"));
        }
        List<Map<String, Object>> dups = jdbc.queryForList("""
                select parent_id, name_key, array_agg(id::text order by created_at) as ids from org_unit
                where deleted_at is null and valid_to is null
                group by parent_id, name_key having count(*) > 1""");
        int involved = 0;
        for (Map<String, Object> d : dups) {
            Object ids = d.get("ids");
            String list = ids instanceof java.sql.Array a ? arrayText(a) : String.valueOf(ids);
            involved += list.split(",").length;
            log.warn("Duplicate units under parent {} with name key '{}': {} — merge them (U1)", d.get("parent_id"),
                    d.get("name_key"), list);
        }
        duplicates.set(involved);
        if (dups.isEmpty()) {
            jdbc.execute("create unique index if not exists " + INDEX + " on org_unit "
                    + "(coalesce(parent_id, '00000000-0000-0000-0000-000000000000'::uuid), name_key) "
                    + "where deleted_at is null and valid_to is null");
        } else {
            log.warn("{} not created: {} active units have duplicate names (see warnings above)", INDEX, involved);
        }
        return involved;
    }

    private static String arrayText(java.sql.Array a) {
        try {
            return String.join(",", (String[]) a.getArray());
        } catch (java.sql.SQLException e) {
            return "?";
        }
    }

    static boolean isNameConflict(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c.getMessage() != null && c.getMessage().contains(INDEX)) {
                return true;
            }
        }
        return false;
    }
}
