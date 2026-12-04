package net.rdlultra.records;

import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * SPI implemented by modules that store record extras (scholarly, projects, activities …) so that
 * a form version change can migrate existing data (PLAN §7.3).
 */
public interface ExtraDataStore {

    boolean handles(String recordTypeCode);

    /** Number of records still on a version older than {@code toVersion}. */
    long countBelow(String recordTypeCode, int toVersion);

    /**
     * Applies {@code transform} to every record of the type below {@code toVersion} and stamps the new version.
     * Must be idempotent and resumable (process in batches, commit per batch).
     */
    long migrate(String recordTypeCode, int toVersion, UnaryOperator<Map<String, Object>> transform);
}
