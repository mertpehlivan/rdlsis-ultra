package net.rdlultra.identity.internal;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Synthetic sign-in check for the update health gate (kurulum-yonetimi §6, O5): runs the same steps as
 * {@code POST /api/v1/auth/login} for an account that cannot exist — account lookup in the database, one password
 * hash comparison, and the failure counter in Valkey (read only) — without credentials, without a session and
 * without writing anything (no audit event, no throttle entry). Exposed only inside the network as the health group
 * {@code /actuator/health/signin} (group with db and redis; Caddy answers 404 for /actuator/*).
 */
@Component("signinProbe")
class SignInHealthIndicator implements HealthIndicator {

    /** RFC 2606 reserved domain: never a real account. */
    static final String PROBE_EMAIL = "signin-probe@health.invalid";

    private final UserAccountRepository users;
    private final PasswordEncoder encoder;
    private final LoginThrottle throttle;
    private final String hash;

    SignInHealthIndicator(UserAccountRepository users, PasswordEncoder encoder, LoginThrottle throttle) {
        this.users = users;
        this.encoder = encoder;
        this.throttle = throttle;
        this.hash = encoder.encode(UUID.randomUUID().toString());
    }

    @Override
    public Health health() {
        long started = System.nanoTime();
        try {
            if (users.findByEmail(PROBE_EMAIL).isPresent()) {
                return Health.down().withDetail("reason", "probe account exists").build();
            }
            // a random password never matches the random hash: false is the expected, healthy answer
            if (encoder.matches(UUID.randomUUID().toString(), hash)) {
                return Health.down().withDetail("reason", "password hashing returned an impossible match").build();
            }
            throttle.checkAllowed(PROBE_EMAIL, "127.0.0.1");
            return Health.up().withDetail("millis", (System.nanoTime() - started) / 1_000_000).build();
        } catch (RuntimeException e) {
            return Health.down().withDetail("reason", e.getClass().getSimpleName()).build();
        }
    }
}
