package net.rdlultra.people;

import java.util.UUID;

/** Domain events of the people module (state-based: consumers re-read the person). */
public final class PeopleEvents {

    private PeopleEvents() {
    }

    public record PersonChanged(UUID personId) {
    }

    public record AffiliationChanged(UUID personId) {
    }

    /** Public URL changed; publicsite records a 301 from the old slug. */
    public record PersonSlugChanged(UUID personId, String oldSlug, String newSlug) {
    }

    /**
     * @param profilePathHash SHA-256 (hex) of the person's last public path {@code /researchers/<slug>}: lets the
     *                        public site purge redirects to it without the event archive keeping the name (M6)
     */
    public record PersonErased(UUID personId, Long mawResearcherId, String profilePathHash) {
    }
}
