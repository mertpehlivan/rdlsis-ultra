package net.rdlultra.shared.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.UUID;

/** Access to the authenticated principal from any module. */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static Optional<UltraPrincipal> get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UltraPrincipal p) {
            return Optional.of(p);
        }
        return Optional.empty();
    }

    public static UltraPrincipal require() {
        return get().orElseThrow(() -> new IllegalStateException("No authenticated user"));
    }

    public static Optional<UUID> id() {
        return get().map(UltraPrincipal::userId);
    }
}
