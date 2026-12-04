package net.rdlultra.access.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.Permission;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.security.access.PermissionEvaluator;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.io.Serializable;
import java.util.UUID;

/**
 * Backs {@code @PreAuthorize("hasPermission(target, 'perm.code')")}.
 * target == null → granted on any scope (menus, module entry, endpoints that filter by the caller's scope themselves);
 * target == 'institution' → granted institution-wide (endpoints over data that is not unit-scoped, M2);
 * target is a unit UUID → granted on a scope containing it.
 * Privileged permissions additionally require an MFA-verified session (deny-by-default).
 */
@Component
class UltraPermissionEvaluator implements PermissionEvaluator {

    private final AccessService access;

    UltraPermissionEvaluator(AccessService access) {
        this.access = access;
    }

    @Override
    public boolean hasPermission(Authentication auth, Object target, Object permission) {
        if (auth == null || !(auth.getPrincipal() instanceof UltraPrincipal p)) {
            return false;
        }
        Permission perm = Permission.fromCode(String.valueOf(permission)).orElse(null);
        if (perm == null) {
            return false;
        }
        if (target == null) {
            return access.permits(p, perm, null);
        }
        if ("institution".equals(target)) {
            return access.permitsInstitutionWide(p, perm);
        }
        return target instanceof UUID unitId && access.permits(p, perm, unitId);
    }

    @Override
    public boolean hasPermission(Authentication auth, Serializable targetId, String targetType, Object permission) {
        return targetId instanceof UUID id && hasPermission(auth, id, permission);
    }
}
