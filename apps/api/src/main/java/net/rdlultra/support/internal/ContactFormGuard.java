package net.rdlultra.support.internal;

import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;

/**
 * Captcha-free protection of anonymous forms (PLAN §13): signed time tokens (too fast = bot, too old =
 * stale form; single use), per-IP and per-address rate limits in Valkey (shared by all replicas).
 * The honeypot field is checked by the caller.
 */
@Component
class ContactFormGuard {

    private static final String PURPOSE = "contact-form-token";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MasterKey key;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final Duration minAge;
    private final Duration maxAge;
    private final int maxPerIp;
    private final int maxPerEmail;
    private final Duration window;

    ContactFormGuard(MasterKey key, StringRedisTemplate redis, Clock clock,
                     @Value("${app.support.contact.min-age:PT3S}") Duration minAge,
                     @Value("${app.support.contact.max-age:PT2H}") Duration maxAge,
                     @Value("${app.support.contact.max-per-ip:5}") int maxPerIp,
                     @Value("${app.support.contact.max-per-email:3}") int maxPerEmail,
                     @Value("${app.support.contact.window:PT1H}") Duration window) {
        this.key = key;
        this.redis = redis;
        this.clock = clock;
        this.minAge = minAge;
        this.maxAge = maxAge;
        this.maxPerIp = maxPerIp;
        this.maxPerEmail = maxPerEmail;
        this.window = window;
    }

    record IssuedToken(String token, Instant issuedAt, long minSeconds, long maxSeconds) {
    }

    IssuedToken issue() {
        Instant now = Instant.now(clock);
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        String payload = now.toEpochMilli() + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce);
        return new IssuedToken(payload + "." + key.mac(PURPOSE, payload), now, minAge.toSeconds(), maxAge.toSeconds());
    }

    /** Valid signature, age within [minAge, maxAge], first use. */
    void checkToken(String token) {
        if (token == null) {
            throw new DomainException.Invalid("invalid_form_token", "missing");
        }
        int last = token.lastIndexOf('.');
        int first = token.indexOf('.');
        if (first <= 0 || last <= first) {
            throw new DomainException.Invalid("invalid_form_token", "format");
        }
        String payload = token.substring(0, last);
        if (!Hashing.constantTimeEquals(key.mac(PURPOSE, payload), token.substring(last + 1))) {
            throw new DomainException.Invalid("invalid_form_token", "signature");
        }
        long issued;
        try {
            issued = Long.parseLong(payload.substring(0, first));
        } catch (NumberFormatException e) {
            throw new DomainException.Invalid("invalid_form_token", "format");
        }
        Duration age = Duration.between(Instant.ofEpochMilli(issued), Instant.now(clock));
        if (age.compareTo(minAge) < 0) {
            throw new DomainException.Invalid("form_submitted_too_fast", "age " + age.toMillis() + " ms");
        }
        if (age.compareTo(maxAge) > 0) {
            throw new DomainException.Invalid("form_token_expired", "age " + age.toSeconds() + " s");
        }
        Boolean firstUse = redis.opsForValue().setIfAbsent("rdlultra:contact:nonce:" + Hashing.sha256Hex(payload), "1",
                maxAge.plusMinutes(5));
        if (!Boolean.TRUE.equals(firstUse)) {
            throw new DomainException.Invalid("form_token_used", "replay");
        }
    }

    /** Counts an attempt from the client address; every attempt counts (also honeypot hits and bad tokens). */
    void checkIp(String ip) {
        String k = "rdlultra:contact:ip:" + ip;
        if (!acquire(k, maxPerIp)) {
            throw new DomainException.RateLimited("too_many_requests", "contact form rate limit (ip)", retryAfter(k));
        }
    }

    void checkEmail(String email) {
        String k = "rdlultra:contact:email:" + Hashing.sha256Hex(email.strip().toLowerCase(Locale.ROOT));
        if (!acquire(k, maxPerEmail)) {
            throw new DomainException.RateLimited("too_many_requests", "contact form rate limit (address)", retryAfter(k));
        }
    }

    /** Generic per-IP limit for other anonymous support actions (verification, tracking replies). */
    void checkAnonymousAction(String ip, String action, int max) {
        String k = "rdlultra:support:" + action + ":" + ip;
        if (!acquire(k, max)) {
            throw new DomainException.RateLimited("too_many_requests", "rate limit (" + action + ")", retryAfter(k));
        }
    }

    /** Seconds until the counter's window resets (Retry-After); the full window when the expiry is unknown. */
    private long retryAfter(String k) {
        Long s = redis.getExpire(k, java.util.concurrent.TimeUnit.SECONDS);
        return s == null || s <= 0 ? window.toSeconds() : s;
    }

    private boolean acquire(String k, int max) {
        Long n = redis.opsForValue().increment(k);
        if (n != null && n == 1L) {
            redis.expire(k, window);
        }
        return n == null || n <= max;
    }
}
