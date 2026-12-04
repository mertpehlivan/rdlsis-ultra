package net.rdlultra.access;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

/** Public API of the access module. */
public interface AccessService {

    /** Effective grants of a user today (role assignments within their validity window). */
    Set<Grant> grantsOf(UUID userId);

    /** Institution-wide or any-scope check (used for menus and module entry). */
    boolean hasAnywhere(UUID userId, Permission permission);

    /** Scope check: permission granted on a scope that contains {@code unitId}. */
    boolean hasFor(UUID userId, Permission permission, UUID unitId);

    /**
     * The single authorization decision used by every check (method security and scope helpers):
     * permission granted on a scope containing {@code unitId} (or anywhere when null) AND, for
     * privileged permissions, an MFA-verified session.
     */
    boolean permits(net.rdlultra.shared.security.UltraPrincipal principal, Permission permission, UUID unitId);

    /**
     * Institution-wide decision: the permission is granted with no scope (whole institution), plus the MFA rule.
     * Used by endpoints whose data is not unit-scoped (security review M2); {@code hasPermission('institution', …)}.
     */
    boolean permitsInstitutionWide(net.rdlultra.shared.security.UltraPrincipal principal, Permission permission);

    /** Users holding the permission today through any active role assignment (any scope). */
    Set<UUID> usersWith(Permission permission);

    /** True when any held permission is privileged (MFA becomes mandatory). */
    boolean requiresMfa(UUID userId);

    /**
     * Delegation rule for role grants (security review M2): the current user must hold {@code access.roles.manage} on
     * the target scope (institution-wide when {@code scopeUnitId} is null) and every permission of the role must be
     * one they hold themselves on that scope — no grant can exceed the grantor's own rights (no self-escalation).
     * Institution-wide role managers are exempt from the subset rule (they edit role definitions anyway).
     * Throws {@code 403 role_grant_exceeds_own_rights} / {@code forbidden}. No-op without an authenticated user
     * (system flows such as setup or migration).
     */
    void requireCanGrant(String roleCode, UUID scopeUnitId);

    void assignRole(UUID userId, String roleCode, UUID scopeUnitId, LocalDate validFrom, LocalDate validTo,
                    AssignmentSource source, UUID sourceRef, String reason);

    /** Ends all assignments created from a given source reference (e.g. an appointment). */
    void endAssignmentsFrom(UUID sourceRef, LocalDate lastDay);

    boolean hasAssignmentFrom(UUID sourceRef);

    enum AssignmentSource { MANUAL, APPOINTMENT, SETUP }
}
