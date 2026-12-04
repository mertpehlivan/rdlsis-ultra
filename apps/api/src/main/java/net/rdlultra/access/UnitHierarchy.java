package net.rdlultra.access;

import java.util.UUID;

/**
 * SPI implemented by the organization module (dependency inversion: access must not depend
 * on organization). Answers whether a unit lies inside a scope root.
 */
public interface UnitHierarchy {

    boolean isWithin(UUID unitId, UUID scopeRootId);
}
