package net.rdlultra.identity.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.RateLimiter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Failure counter per account and per client IP (Valkey, shared across replicas). Increment + expiry are atomic
 * (security review L4); unauthenticated token endpoints get plain request budgets (L1).
 */
@Component
class LoginThrottle {

    private final RateLimiter limiter;
    private final int maxFailures;
    private final Duration window;
    private final int ipBudget;

    LoginThrottle(RateLimiter limiter,
                  @Value("${app.security.login.max-failures:10}") int maxFailures,
                  @Value("${app.security.login.window:15m}") Duration window,
                  @Value("${app.security.token-budget-per-ip:20}") int ipBudget) {
        this.limiter = limiter;
        this.maxFailures = maxFailures;
        this.window = window;
        this.ipBudget = ipBudget;
    }

    void checkAllowed(String email, String ip) {
        if (limiter.count("login-e", email) >= maxFailures) {
            throw new TooManyAttempts(limiter.retryAfterSeconds("login-e", email), window);
        }
        if (limiter.count("login-ip", ip) >= maxFailures * 5L) {
            throw new TooManyAttempts(limiter.retryAfterSeconds("login-ip", ip), window);
        }
    }

    void recordFailure(String email, String ip) {
        limiter.increment("login-e", email, window);
        limiter.increment("login-ip", ip, window);
    }

    void reset(String email) {
        limiter.reset("login-e", email);
    }

    /**
     * Budgets for unauthenticated token endpoints (forgot password, invitation accept, reset): per client IP and,
     * where an address is known, per e-mail. Tokens already issued stay valid — the budget only limits new ones.
     */
    void checkBudget(String endpoint, String ip, String email) {
        limiter.hit(endpoint + "-ip", ip, ipBudget, window);
        if (email != null) {
            limiter.hit(endpoint + "-e", email, 3, Duration.ofHours(1));
        }
    }

    static class TooManyAttempts extends DomainException.RateLimited {
        TooManyAttempts(Long retryAfterSeconds, Duration window) {
            super("too_many_attempts", "Too many failed attempts; try again later",
                    retryAfterSeconds != null ? retryAfterSeconds : window.toSeconds());
        }
    }
}
