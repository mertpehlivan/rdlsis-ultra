package net.rdlultra.people.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.Grant;
import net.rdlultra.access.Permission;
import net.rdlultra.organization.OrgDirectory;
import net.rdlultra.shared.security.CurrentUser;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Scope rules for people management: a manager may act on a person who has a current
 * membership inside one of the manager's scope roots. Used from {@code @PreAuthorize}.
 */
@Component("peopleAccess")
class PeopleAccess implements net.rdlultra.people.PeopleAuthorization {

    private final AccessService access;
    private final AffiliationRepository affiliations;
    private final OrgDirectory org;
    private final Clock clock;

    PeopleAccess(AccessService access, AffiliationRepository affiliations, OrgDirectory org, Clock clock) {
        this.access = access;
        this.affiliations = affiliations;
        this.org = org;
        this.clock = clock;
    }

    public boolean canManage(UUID personId) {
        return CurrentUser.get().map(p -> {
            if (!access.permits(p, Permission.PEOPLE_MANAGE, null)) {
                return false; // includes the MFA rule for privileged permissions
            }
            Set<Grant> grants = access.grantsOf(p.userId());
            if (grants.stream().anyMatch(g -> g.permission() == Permission.PEOPLE_MANAGE && g.institutionWide())) {
                return true;
            }
            LocalDate today = LocalDate.now(clock);
            return affiliations.findByPerson(personId).stream()
                    .filter(a -> a.endDate == null || !a.endDate.isBefore(today))
                    .anyMatch(a -> access.permits(p, Permission.PEOPLE_MANAGE, a.unitId));
        }).orElse(false);
    }

    /**
     * M2: account invitation for a person needs {@code identity.users.manage} institution-wide or on a unit of one
     * of the person's current memberships (a scoped user manager may only create accounts for "their" people).
     */
    public boolean canInvite(UUID personId) {
        return CurrentUser.get().map(p -> {
            if (access.permitsInstitutionWide(p, Permission.USERS_MANAGE)) {
                return true;
            }
            LocalDate today = LocalDate.now(clock);
            return affiliations.findByPerson(personId).stream()
                    .filter(a -> a.endDate == null || !a.endDate.isBefore(today))
                    .anyMatch(a -> access.permits(p, Permission.USERS_MANAGE, a.unitId));
        }).orElse(false);
    }

    /**
     * M7: colleague lookup scope. Signed-in users with any people-management right see the people in their scope;
     * everyone else only people with a public profile (data that is public anyway).
     */
    LookupScope lookupScope() {
        var p = CurrentUser.get().orElse(null);
        if (p == null || !access.permits(p, Permission.PEOPLE_MANAGE, null)) {
            return new LookupScope(false, List.of());
        }
        List<UUID> units = manageableUnits();
        return units == null ? new LookupScope(true, List.of()) : new LookupScope(false, units);
    }

    /** {@code all}: every active person; otherwise people with a public profile or a membership in {@code units}. */
    record LookupScope(boolean all, List<UUID> units) {
    }

    @Override
    public boolean canActFor(UUID personId) {
        return CurrentUser.get().map(p -> personId.equals(p.personId()) || canManage(personId)).orElse(false);
    }

    @Override
    public boolean isOnBehalf(UUID personId) {
        return CurrentUser.get().map(p -> !personId.equals(p.personId())).orElse(true);
    }

    /** Institution-wide people management (required for irreversible actions such as erasure). */
    public boolean isInstitutionWide() {
        return CurrentUser.get().map(p -> access.permits(p, Permission.PEOPLE_MANAGE, null)
                && access.grantsOf(p.userId()).stream()
                .anyMatch(g -> g.permission() == Permission.PEOPLE_MANAGE && g.institutionWide())).orElse(false);
    }

    /** null = whole institution; otherwise the union of subtrees the user may manage. */
    List<UUID> manageableUnits() {
        UUID uid = CurrentUser.require().userId();
        Set<Grant> grants = access.grantsOf(uid);
        if (grants.stream().anyMatch(g -> g.permission() == Permission.PEOPLE_MANAGE && g.institutionWide())) {
            return null;
        }
        Set<UUID> units = new HashSet<>();
        grants.stream().filter(g -> g.permission() == Permission.PEOPLE_MANAGE)
                .forEach(g -> units.addAll(org.subtreeIds(g.scopeUnitId())));
        return List.copyOf(units);
    }
}
