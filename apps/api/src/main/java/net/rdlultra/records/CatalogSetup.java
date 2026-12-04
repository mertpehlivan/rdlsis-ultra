package net.rdlultra.records;

import java.util.List;

/**
 * Public API used by installation setup (T1): installs the shipped default record-type catalogue of a region
 * profile. Insert-only and idempotent; types failing the publish gate are reported in the summary, an unexpected
 * error rolls the installation back and is thrown (setup catches it and reports it).
 */
public interface CatalogSetup {

    InstallSummary installDefault(String region);

    /** {@code error} is set when the installation itself failed (nothing or only part was installed). */
    record InstallSummary(String region, List<String> installed, List<String> skipped, List<String> failed,
                          String error) {
    }
}
