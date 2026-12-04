package net.rdlultra.ingestion;

import java.util.List;
import java.util.UUID;

/** Coalesced event: one per processed harvest, never one per work (entegrasyon-akislari §1). */
public final class IngestionEvents {

    private IngestionEvents() {
    }

    public record ResearcherWorksSynced(UUID personId, List<UUID> changedPublicationIds) {
    }

    /** The person's inbox changed without any publication changing (new pending candidates, rejection). */
    public record InboxChanged(UUID personId) {
    }

    /**
     * A harvest request reached a final state: processed ({@code success}) or failed at MAW / after the
     * processing retries. Counts are zero for failures.
     */
    public record HarvestCompleted(UUID personId, UUID requestId, boolean success, int autoApplied, int pending) {
    }
}
