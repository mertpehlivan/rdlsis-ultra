package net.rdlultra.people;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Public API of the people module. */
public interface PersonDirectory {

    Optional<PersonSummary> find(UUID personId);

    /** Primary unit valid on the given day (the unit a work is attributed to: istatistik.md §2.4). */
    Optional<UUID> primaryUnitOn(UUID personId, LocalDate day);

    List<AffiliationView> affiliations(UUID personId);

    record PersonSummary(UUID id, String publicId, String slug, String givenName, String familyName,
                         String displayName, String status, boolean publicProfile, String mawExternalRef,
                         List<String> nameVariants) {
    }

    record AffiliationView(UUID id, UUID unitId, String staffPosition, boolean primary, int ftePercent,
                           LocalDate startDate, LocalDate endDate) {
    }
}
