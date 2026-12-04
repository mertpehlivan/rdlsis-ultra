package net.rdlultra.access.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.Grant;
import net.rdlultra.access.Permission;
import net.rdlultra.access.UnitHierarchy;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
class AccessServiceImpl implements AccessService {

    private final RoleRepository roles;
    private final RoleAssignmentRepository assignments;
    private final ObjectProvider<UnitHierarchy> hierarchy;
    private final AuditLog audit;
    private final Clock clock;

    private final boolean mfaRequired;

    AccessServiceImpl(RoleRepository roles, RoleAssignmentRepository assignments,
                      ObjectProvider<UnitHierarchy> hierarchy, AuditLog audit, Clock clock,
                      @org.springframework.beans.factory.annotation.Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired) {
        this.mfaRequired = mfaRequired;
        this.roles = roles;
        this.assignments = assignments;
        this.hierarchy = hierarchy;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public Set<Grant> grantsOf(UUID userId) {
        LocalDate today = LocalDate.now(clock);
        List<RoleAssignment> active = assignments.findByUser(userId).stream()
                .filter(a -> a.activeOn(today))
                .toList();
        if (active.isEmpty()) {
            return Set.of();
        }
        Map<String, Role> byCode = new HashMap<>();
        roles.findByCodes(active.stream().map(RoleAssignment::getRoleCode).collect(Collectors.toSet()))
                .forEach(r -> byCode.put(r.getCode(), r));
        Set<Grant> grants = new HashSet<>();
        for (RoleAssignment a : active) {
            Role role = byCode.get(a.getRoleCode());
            if (role == null) {
                continue;
            }
            for (String code : role.getPermissions()) {
                Permission.fromCode(code).ifPresent(p -> grants.add(new Grant(p, a.getScopeUnitId())));
            }
        }
        return grants;
    }

    @Override
    public boolean hasAnywhere(UUID userId, Permission permission) {
        return grantsOf(userId).stream().anyMatch(g -> g.permission() == permission);
    }

    @Override
    public boolean hasFor(UUID userId, Permission permission, UUID unitId) {
        UnitHierarchy h = hierarchy.getIfAvailable();
        return grantsOf(userId).stream()
                .filter(g -> g.permission() == permission)
                .anyMatch(g -> g.institutionWide()
                        || (unitId != null && h != null && h.isWithin(unitId, g.scopeUnitId())));
    }

    @Override
    public boolean permits(net.rdlultra.shared.security.UltraPrincipal p, Permission permission, UUID unitId) {
        if (p == null) {
            return false;
        }
        if (permission.privileged() && mfaRequired && !p.mfaVerified()) {
            return false;
        }
        return unitId == null ? hasAnywhere(p.userId(), permission) : hasFor(p.userId(), permission, unitId);
    }

    @Override
    public boolean permitsInstitutionWide(net.rdlultra.shared.security.UltraPrincipal p, Permission permission) {
        if (p == null || (permission.privileged() && mfaRequired && !p.mfaVerified())) {
            return false;
        }
        return grantsOf(p.userId()).stream().anyMatch(g -> g.permission() == permission && g.institutionWide());
    }

    @Override
    public Set<UUID> usersWith(Permission permission) {
        LocalDate today = LocalDate.now(clock);
        Set<String> roleCodes = roles.findAllActive().stream().filter(r -> r.getPermissions().contains(permission.code()))
                .map(Role::getCode).collect(Collectors.toSet());
        if (roleCodes.isEmpty()) {
            return Set.of();
        }
        return assignments.findByRoles(roleCodes).stream().filter(a -> a.activeOn(today))
                .map(RoleAssignment::getUserId).collect(Collectors.toSet());
    }

    @Override
    public boolean requiresMfa(UUID userId) {
        return grantsOf(userId).stream().anyMatch(g -> g.permission().privileged());
    }

    @Override
    public void requireCanGrant(String roleCode, UUID scopeUnitId) {
        var principal = net.rdlultra.shared.security.CurrentUser.get().orElse(null);
        if (principal == null) {
            return;
        }
        if (permitsInstitutionWide(principal, Permission.ROLES_MANAGE)) {
            // institution-wide role managers define the roles themselves (role create/update), so a subset rule would
            // add nothing for them; the system administrator must be able to grant e.g. dashboard roles it lacks
            roles.findByCode(roleCode).orElseThrow(() -> new DomainException.NotFound("Role", roleCode));
            return;
        }
        boolean manages = scopeUnitId != null && permits(principal, Permission.ROLES_MANAGE, scopeUnitId);
        if (!manages) {
            throw new DomainException.Forbidden("forbidden", "access.roles.manage is not granted on the target scope");
        }
        Role role = roles.findByCode(roleCode).orElseThrow(() -> new DomainException.NotFound("Role", roleCode));
        for (String code : role.getPermissions()) {
            Permission perm = Permission.fromCode(code).orElse(null);
            if (perm == null) {
                continue;
            }
            boolean held = scopeUnitId == null
                    ? grantsOf(principal.userId()).stream().anyMatch(g -> g.permission() == perm && g.institutionWide())
                    : hasFor(principal.userId(), perm, scopeUnitId);
            if (!held) {
                throw new DomainException.Forbidden("role_grant_exceeds_own_rights",
                        "The role contains " + code + ", which the grantor does not hold on this scope");
            }
        }
    }

    /** True when the current user may manage assignments on the scope (institution-wide for null). */
    public boolean managesScope(UUID scopeUnitId) {
        var principal = net.rdlultra.shared.security.CurrentUser.get().orElse(null);
        return principal != null && (permitsInstitutionWide(principal, Permission.ROLES_MANAGE)
                || (scopeUnitId != null && permits(principal, Permission.ROLES_MANAGE, scopeUnitId)));
    }

    @Override
    @Transactional
    public void assignRole(UUID userId, String roleCode, UUID scopeUnitId, LocalDate validFrom, LocalDate validTo,
                           AssignmentSource source, UUID sourceRef, String reason) {
        roles.findByCode(roleCode).orElseThrow(() -> new DomainException.NotFound("Role", roleCode));
        if (validTo != null && validTo.isBefore(validFrom)) {
            throw new DomainException.Invalid("invalid_date_range", "validTo precedes validFrom");
        }
        RoleAssignment a = assignments.save(new RoleAssignment(userId, roleCode, scopeUnitId, validFrom, validTo,
                source, sourceRef, reason));
        audit.record(AuditEntry.of("role.assign", "RoleAssignment", a.getId())
                .withChanges(Map.of("userId", userId.toString(), "role", roleCode,
                        "scope", String.valueOf(scopeUnitId), "from", validFrom.toString(),
                        "to", String.valueOf(validTo), "source", source.name()))
                .withReason(reason));
    }

    @Override
    public boolean hasAssignmentFrom(UUID sourceRef) {
        return !assignments.findBySourceRef(sourceRef).isEmpty();
    }

    @Override
    @Transactional
    public void endAssignmentsFrom(UUID sourceRef, LocalDate lastDay) {
        for (RoleAssignment a : assignments.findBySourceRef(sourceRef)) {
            a.endOn(lastDay);
            audit.record(AuditEntry.of("role.end", "RoleAssignment", a.getId())
                    .withChanges(Map.of("validTo", lastDay.toString())));
        }
    }
}
