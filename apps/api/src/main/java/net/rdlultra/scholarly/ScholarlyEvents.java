package net.rdlultra.scholarly;

import java.util.UUID;

/** State-based events: consumers re-read the publication. */
public final class ScholarlyEvents {

    private ScholarlyEvents() {
    }

    public record PublicationChanged(UUID publicationId) {
    }

    /** H1: someone asked to be linked to a work; the confirmed contributors are notified. */
    public record JoinRequested(UUID requestId, UUID publicationId, UUID requesterPersonId) {
    }

    public record PublicationRemoved(UUID publicationId) {
    }
}
