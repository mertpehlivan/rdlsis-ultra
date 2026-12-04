package net.rdlultra.people;

import java.util.UUID;

/**
 * Public API: may the current user act on a person's academic records?
 * True for the person themself, or for a manager whose people.manage scope contains them
 * (vekâleten düzenleme — every such write is audited with the person as subject).
 */
public interface PeopleAuthorization {

    boolean canActFor(UUID personId);

    /** True when the current user acts for someone else (used to label audit entries). */
    boolean isOnBehalf(UUID personId);
}
