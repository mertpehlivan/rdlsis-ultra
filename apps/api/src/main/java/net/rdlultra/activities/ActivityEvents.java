package net.rdlultra.activities;

import java.util.UUID;

/** State-based events of the activities module (projects, IP, supervision, teaching, awards, activities). */
public final class ActivityEvents {

    private ActivityEvents() {
    }

    public record RecordChanged(UUID recordId) {
    }

    /** H1: someone asked to be linked to a shared record; the confirmed participants are notified. */
    public record JoinRequested(UUID requestId, UUID recordId, UUID requesterPersonId) {
    }
}
