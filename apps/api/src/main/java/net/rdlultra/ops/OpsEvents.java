package net.rdlultra.ops;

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
     * @param requestedBy requester
     * @param approvedBy  second approver (four-eyes) or null
     */
    public record JobFinished(UUID jobId, String operation, String state, boolean success, String errorCode,
                              UUID requestedBy, UUID approvedBy) {
    }
}
