package net.rdlultra.ops;

import java.time.Instant;
import java.util.UUID;

/** Events of the operations module (consumed by the notification centre). */
public final class OpsEvents {

    private OpsEvents() {
    }

    /**
     * A four-eyes operation (K30) was requested and awaits a second administrator's approval.
     *
     * @param requestId   ops job id (API side)
     * @param operation   agent operation type, e.g. {@code backup.restore}
     * @param requestedBy user who asked (never asked to approve their own request)
     */
    public record ApprovalRequested(UUID requestId, String operation, UUID requestedBy) {
    }

    /**
     * A system job reached a terminal state (or could not be submitted after it had been approved).
     *
     * @param jobId       ops job id (API side)
     * @param operation   agent operation type
     * @param state       SUCCEEDED, FAILED, CANCELLED, ROLLED_BACK or SUBMIT_FAILED
     * @param success     true only for SUCCEEDED
     * @param errorCode   stable agent/API error code when not successful; may be null
     * @param requestedBy requester; null for a system job (scheduled drill or offsite copy, or a restore adopted
     *                    after the database it was recorded in was itself restored) — failures go to every operator
     * @param approvedBy  second approver (four-eyes) or null
     */
    public record JobFinished(UUID jobId, String operation, String state, boolean success, String errorCode,
                              UUID requestedBy, UUID approvedBy) {
    }

    /**
     * The daily update check found a release the installation can update to (O5); sent once per version.
     *
     * @param version release version, e.g. {@code 1.4.0}
     * @param patch   true for a patch release (x.y.Z) of the current version
     */
    public record UpdateAvailable(String version, boolean patch) {
    }

    /**
     * A served TLS certificate crossed an expiry threshold (O6 daily check; 30, 14, 7 or 1 days).
     *
     * @param domain    site name the certificate is served for
     * @param daysLeft  whole days until notAfter
     * @param threshold the threshold crossed (de-duplication: once per certificate and threshold)
     * @param notAfter  end of validity
     * @param sha256    SHA-256 fingerprint of the certificate
     */
    public record CertExpiring(String domain, int daysLeft, int threshold, Instant notAfter, String sha256) {
    }

    /**
     * The ACME renewal of a site looks stuck (O6): no certificate served, under 20 days left, or the name not covered.
     *
     * @param key de-duplication key (fingerprint of the served certificate, or "none")
     */
    public record CertRenewalStuck(String domain, Integer daysLeft, Instant notAfter, String detail, String key) {
    }

    /**
     * A hardening audit (O7) has checks that fail now and did not fail in the previous run.
     *
     * @param runId    the stored audit run (de-duplication)
     * @param checkIds ids of the newly failed checks (stable, e.g. {@code published_ports})
     */
    public record HardeningFailed(UUID runId, java.util.List<String> checkIds) {
    }

    /**
     * A break-glass action of the root CLI on the host (O7: {@code ultra admin reset-mfa}), recorded by the agent in
     * the database; every operator except the target is notified once.
     *
     * @param id           ops_break_glass entry
     * @param kind         {@code MFA_RESET}
     * @param targetUserId the account whose second factor was reset
     */
    public record BreakGlass(UUID id, String kind, UUID targetUserId, Instant occurredAt) {
    }
}
