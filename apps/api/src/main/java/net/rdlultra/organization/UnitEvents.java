package net.rdlultra.organization;

import java.time.LocalDate;
import java.util.UUID;

/** Domain events published by the organization module (state-based: consumers re-read). */
public final class UnitEvents {

    private UnitEvents() {
    }

    public record UnitChanged(UUID unitId) {
    }

    /** Source unit merged into target; consumers move memberships effective on {@code effectiveDate}. */
    /** Public URL changed; publicsite records a 301 from the old slug. */
    public record UnitSlugChanged(UUID unitId, String oldSlug, String newSlug) {
    }

    public record UnitsMerged(UUID sourceId, UUID targetId, LocalDate effectiveDate) {
    }
}
