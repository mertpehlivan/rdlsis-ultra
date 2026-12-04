package net.rdlultra.access;

import java.util.UUID;

/**
 * An effective permission for a user. {@code scopeUnitId == null} means the whole institution;
 * otherwise the unit and all of its descendants.
 */
public record Grant(Permission permission, UUID scopeUnitId) {

    public boolean institutionWide() {
        return scopeUnitId == null;
    }
}
