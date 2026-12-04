package net.rdlultra.organization;

import net.rdlultra.shared.domain.LocalizedText;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Public API of the organization module. */
public interface OrgDirectory {

    Optional<Unit> find(UUID unitId);

    /** Root → … → unit. */
    List<Unit> ancestorsInclusive(UUID unitId);

    /** The unit and all descendants (ids), active and inactive. */
    List<UUID> subtreeIds(UUID unitId);

    boolean isWithin(UUID unitId, UUID rootId);

    record Unit(UUID id, String publicId, String slug, LocalizedText name, String unitType, UUID parentId,
                String path, boolean active) {
    }
}
