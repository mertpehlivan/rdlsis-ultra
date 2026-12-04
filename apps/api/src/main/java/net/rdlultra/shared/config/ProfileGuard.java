package net.rdlultra.shared.config;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Security review L9: the application used to fall back to the insecure {@code dev} profile (no MFA requirement,
 * insecure cookies) when no profile was given. There is no default profile any more; starting without
 * {@code SPRING_PROFILES_ACTIVE} fails fast with an explicit message.
 */
@Component
class ProfileGuard {

    ProfileGuard(Environment env) {
        if (env.getActiveProfiles().length == 0) {
            throw new IllegalStateException("No Spring profile is active. Start with SPRING_PROFILES_ACTIVE=prod "
                    + "(production) or SPRING_PROFILES_ACTIVE=dev (local development only).");
        }
    }
}
