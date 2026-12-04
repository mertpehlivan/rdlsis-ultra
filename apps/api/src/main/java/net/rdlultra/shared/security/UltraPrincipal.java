package net.rdlultra.shared.security;

import java.io.Serializable;
import java.util.UUID;

/**
 * Authenticated user as stored in the session. Permissions are resolved per request by the
 * access module so that role changes take effect immediately.
 *
 * @param mfaVerified true when the session passed a TOTP challenge; privileged permissions require it
 */
public record UltraPrincipal(UUID userId, String email, String displayName, String locale, UUID personId,
                             boolean mfaVerified) implements Serializable {
}
