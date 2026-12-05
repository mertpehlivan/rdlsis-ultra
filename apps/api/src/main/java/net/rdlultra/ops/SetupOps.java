package net.rdlultra.ops;

import java.util.Map;
import java.util.UUID;

/**
 * Public API for the setup wizard (module setup, agent-protocol §9.8): the operations it may start before any account
 * exists. Every job is an ops job of origin {@code setup} (sent to the agent as {@code system:setup}); the wizard can
 * read back only those.
 */
public interface SetupOps {

    /**
     * The host agent could not run a wizard call (not configured, unreachable, lock held, conflict…): the agent's
     * stable {@code code} and the HTTP status the panel would have answered.
     */
    final class AgentProblem extends net.rdlultra.shared.domain.DomainException {
        private final int status;

        public AgentProblem(int status, String code, String message) {
            super(code, message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    boolean agentConfigured();

    /** Server address reported by the agent (host fact), null when unknown. */
    String serverIp();

    /** {@code https://<domain>} of the active settings, else {@code https://<serverIp>}; null when unknown. */
    String siteUrl();

    /** {@code {version, settings}} of the active infrastructure settings (seeded from the agent), or null. */
    Map<String, Object> infrastructure();

    /** config.render of the active document with {@code site} and {@code tls} replaced: {@code {version, render}}. */
    Map<String, Object> previewSite(Map<String, Object> site, Map<String, Object> tls);

    /** New version (source setup) with {@code site}/{@code tls} replaced + config.apply: {@code {jobId, version}}. */
    Map<String, Object> applySite(Map<String, Object> site, Map<String, Object> tls, String expectSha256);

    /**
     * New version with the backup time and local retention when they differ from the active ones, applied with
     * config.apply (preview first for the hash). Returns the job id, or null when nothing changed or no agent is set.
     */
    UUID applyBackupPolicy(String time, int retentionDays);

    /** Stores the offsite target (validated as in the panel; {@code secrets} null = keep the stored ones). */
    void saveOffsite(Map<String, Object> target, Map<String, String> secrets);

    /** True when an offsite target with credentials is stored. */
    boolean offsiteStored();

    /** backup.offsite write-read test of the stored target. */
    UUID testOffsite();

    /** backup.run (the first backup, from the wizard's summary). */
    UUID firstBackup();

    /**
     * {@code {id, type, state, steps: [{name, status}], errorCode, errorDetail, result}} of a setup job; null for an
     * unknown id or a job of another origin.
     */
    Map<String, Object> job(UUID id);
}
