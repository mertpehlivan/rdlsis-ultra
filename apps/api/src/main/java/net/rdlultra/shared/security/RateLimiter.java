package net.rdlultra.shared.security;

import net.rdlultra.shared.domain.DomainException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Fixed-window counters in Valkey shared by all replicas. Increment and expiry are one atomic Lua call
 * (a crash between INCR and EXPIRE can never leave an immortal counter — security review L4).
 */
@Component
public class RateLimiter {

    private static final DefaultRedisScript<Long> INCR = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 or redis.call('PTTL', KEYS[1]) < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return n
            """, Long.class);

    /** Same as {@link #INCR} but also returns the remaining window (ms), so a 429 can say when to retry. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static final DefaultRedisScript<List> INCR_TTL = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 or redis.call('PTTL', KEYS[1]) < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return {n, redis.call('PTTL', KEYS[1])}
            """, List.class);

    private final StringRedisTemplate redis;

    public RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Counts one hit and throws {@code 429 too_many_requests} when the bucket exceeds {@code max} in the window. */
    public void hit(String bucket, String key, int max, Duration window) {
        List<?> r = redis.execute(INCR_TTL, List.of(name(bucket, key)), String.valueOf(window.toMillis()));
        long n = r == null || r.isEmpty() ? 0 : ((Number) r.get(0)).longValue();
        if (n > max) {
            long ttlMs = r.size() > 1 ? ((Number) r.get(1)).longValue() : -1;
            throw new DomainException.RateLimited("too_many_requests", "Too many requests; try again later",
                    seconds(ttlMs > 0 ? ttlMs : window.toMillis()));
        }
    }

    /** Seconds until the bucket's window resets (at least 1); null when the bucket has no live window. */
    public Long retryAfterSeconds(String bucket, String key) {
        Long ms = redis.getExpire(name(bucket, key), java.util.concurrent.TimeUnit.MILLISECONDS);
        return ms == null || ms <= 0 ? null : seconds(ms);
    }

    private static long seconds(long ms) {
        return Math.max(1L, (ms + 999) / 1000);
    }

    /** Atomically increments and returns the counter (expiry set on the first hit of the window). */
    public long increment(String bucket, String key, Duration window) {
        Long n = redis.execute(INCR, List.of(name(bucket, key)), String.valueOf(window.toMillis()));
        return n == null ? 0 : n;
    }

    public long count(String bucket, String key) {
        String v = redis.opsForValue().get(name(bucket, key));
        return v == null ? 0 : Long.parseLong(v);
    }

    public void reset(String bucket, String key) {
        redis.delete(name(bucket, key));
    }

    private static String name(String bucket, String key) {
        return "rdlultra:rl:" + bucket + ":" + (key == null ? "-" : key.toLowerCase(Locale.ROOT));
    }
}
