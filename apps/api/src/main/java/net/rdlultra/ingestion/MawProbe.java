package net.rdlultra.ingestion;

import net.rdlultra.platform.AppSettings;

/**
 * Public API: tests candidate MAW connection settings (Sistem → Yapılandırma, setup wizard) with one
 * {@code GET /v1/ext/health} call carrying the key. Bypasses the shared budget and the circuit breaker (an
 * administrator's single test call); nothing is stored.
 */
public interface MawProbe {

    /**
     * @param code {@code ok}, {@code maw_unreachable}, {@code maw_unauthorized}, {@code maw_error},
     *             {@code maw_schema_unsupported}
     * @param status HTTP status of MAW (0 when unreachable)
     * @param schemaVersion {@code schema_version} of the answer, null when absent
     */
    record Result(boolean ok, String code, int status, String schemaVersion, String detail, long durationMs) {
    }

    Result test(AppSettings.Maw candidate);
}
