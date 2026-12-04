package net.rdlultra.access.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import net.rdlultra.access.AccessService;
import net.rdlultra.access.Permission;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Roles and assignments. Security review M2 decisions:
 * <ul>
 *   <li>permission/role catalogue (read): {@code access.roles.manage} on any scope — scoped administrators need it
 *       to pick a role;</li>
 *   <li>role definitions (create/update): institution-wide only — a role is global, editing it changes rights in
 *       every scope;</li>
 *   <li>assignments: the grantor needs {@code access.roles.manage} on the target scope and may only grant roles whose
 *       permissions they hold on that scope ({@link AccessService#requireCanGrant}); listing shows only assignments
 *       on scopes the caller manages; ending one needs management of its scope.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/admin/access")
class RoleAdminController {

    private final RoleRepository roles;
    private final RoleAssignmentRepository assignments;
    private final AccessServiceImpl access;
    private final AuditLog audit;

    RoleAdminController(RoleRepository roles, RoleAssignmentRepository assignments, AccessServiceImpl access,
                        AuditLog audit) {
        this.roles = roles;
        this.assignments = assignments;
        this.access = access;
        this.audit = audit;
    }

    record PermissionView(String code, boolean privileged) {
    }

    record RoleView(UUID id, long version, String code, LocalizedText name, LocalizedText description,
                    boolean systemRole, Set<String> permissions) {
        static RoleView of(Role r) {
            return new RoleView(r.getId(), r.getVersion(), r.getCode(), r.getName(), r.getDescription(),
                    r.isSystemRole(), r.getPermissions());
        }
    }

    record RoleInput(@NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{1,63}") String code, @NotNull LocalizedText name,
                     LocalizedText description, @NotNull Set<String> permissions) {
    }

    record RoleUpdate(Long version, @NotNull LocalizedText name, LocalizedText description,
                      @NotNull Set<String> permissions) {
    }

    record AssignmentView(UUID id, UUID userId, String roleCode, UUID scopeUnitId, LocalDate validFrom,
                          LocalDate validTo, String source, String reason) {
        static AssignmentView of(RoleAssignment a) {
            return new AssignmentView(a.getId(), a.getUserId(), a.getRoleCode(), a.getScopeUnitId(), a.getValidFrom(),
                    a.getValidTo(), a.getSource().name(), a.getReason());
        }
    }

    record AssignmentInput(@NotNull UUID userId, @NotBlank String roleCode, UUID scopeUnitId,
                           @NotNull LocalDate validFrom, LocalDate validTo, @NotBlank String reason) {
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasPermission(null, 'access.roles.manage')")
    List<PermissionView> permissions() {
        return Arrays.stream(Permission.values()).map(p -> new PermissionView(p.code(), p.privileged())).toList();
    }

    @GetMapping("/roles")
    @PreAuthorize("hasPermission(null, 'access.roles.manage')")
    List<RoleView> roles() {
        return roles.findAllActive().stream().map(RoleView::of).toList();
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission('institution', 'access.roles.manage')")
    @Transactional
    RoleView create(@Valid @RequestBody RoleInput in) {
        if (roles.findByCode(in.code()).isPresent()) {
            throw new DomainException.Conflict("role_exists", in.code());
        }
        validatePermissions(in.permissions());
        Role r = roles.save(new Role(in.code(), in.name(), in.description(), false, in.permissions()));
        audit.record(AuditEntry.of("role.create", "Role", r.getId())
                .withChanges(Map.of("code", in.code(), "permissions", in.permissions())));
        return RoleView.of(r);
    }

    @PutMapping("/roles/{code}")
    @PreAuthorize("hasPermission('institution', 'access.roles.manage')")
    @Transactional
    RoleView update(@PathVariable String code, @Valid @RequestBody RoleUpdate in) {
        Role r = roles.findByCode(code).orElseThrow(() -> new DomainException.NotFound("Role", code));
        if (in.version() != null && in.version() != r.getVersion()) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        validatePermissions(in.permissions());
        Set<String> before = r.getPermissions();
        r.update(in.name(), in.description(), in.permissions());
        audit.record(AuditEntry.of("role.update", "Role", r.getId())
                .withChanges(Map.of("permissions", List.of(before, in.permissions()))));
        return RoleView.of(r);
    }

    @GetMapping("/assignments")
    @PreAuthorize("hasPermission(null, 'access.roles.manage')")
    List<AssignmentView> assignments(@RequestParam UUID userId) {
        return assignments.findByUser(userId).stream().filter(a -> access.managesScope(a.getScopeUnitId()))
                .map(AssignmentView::of).toList();
    }

    @PostMapping("/assignments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission(null, 'access.roles.manage')")
    AssignmentView assign(@Valid @RequestBody AssignmentInput in) {
        access.requireCanGrant(in.roleCode(), in.scopeUnitId());
        access.assignRole(in.userId(), in.roleCode(), in.scopeUnitId(), in.validFrom(), in.validTo(),
                AccessService.AssignmentSource.MANUAL, null, in.reason());
        return assignments.findByUser(in.userId()).stream()
                .filter(a -> a.getRoleCode().equals(in.roleCode()) && a.getSource() == AccessService.AssignmentSource.MANUAL)
                .max(java.util.Comparator.comparing(RoleAssignment::getCreatedAt))
                .map(AssignmentView::of).orElseThrow();
    }

    record EndAssignmentRequest(@NotNull LocalDate lastDay, @NotBlank String reason) {
    }

    @PostMapping("/assignments/{id}/end")
    @PreAuthorize("hasPermission(null, 'access.roles.manage')")
    @Transactional
    void end(@PathVariable UUID id, @Valid @RequestBody EndAssignmentRequest in) {
        RoleAssignment a = assignments.findById(id).filter(x -> access.managesScope(x.getScopeUnitId()))
                .orElseThrow(() -> new DomainException.NotFound("RoleAssignment", id));
        if (in.lastDay().isBefore(a.getValidFrom())) {
            throw new DomainException.Invalid("invalid_date_range", "lastDay precedes validFrom");
        }
        a.endOn(in.lastDay());
        audit.record(AuditEntry.of("role.end", "RoleAssignment", id)
                .withChanges(Map.of("validTo", in.lastDay().toString())).withReason(in.reason()));
    }

    private static void validatePermissions(Set<String> codes) {
        for (String c : codes) {
            if (Permission.fromCode(c).isEmpty()) {
                throw new DomainException.Invalid("unknown_permission", c);
            }
        }
    }
}
