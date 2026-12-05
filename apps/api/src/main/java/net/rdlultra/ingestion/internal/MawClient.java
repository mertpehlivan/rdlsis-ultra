package net.rdlultra.ingestion.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * MAW /v1/ext client (spec/maw-contract.md). Pull-only. Every call passes the cluster-wide token
 * budget (Redis) with priority lanes and a simple circuit breaker; responses carrying a
 * schema_version other than 1 are rejected (fail closed).
 */
@Component
class MawClient {

    enum Lane { USER, POLL, PULL, BACKGROUND }

    private static final Logger log = LoggerFactory.getLogger(MawClient.class);
    private static final int BREAKER_THRESHOLD = 5;
    private static final Duration BREAKER_OPEN = Duration.ofSeconds(60);

    private final MawProperties props;
    private final net.rdlultra.platform.AppSettings settings;
    private final StringRedisTemplate redis;
    private volatile Built built;
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final AtomicReference<Instant> openUntil = new AtomicReference<>(Instant.EPOCH);
    private final io.micrometer.core.instrument.MeterRegistry meters;

    /** RestClient of one version of the MAW settings (base URL + key from app_setting maw, §3: no restart). */
    private record Built(int version, RestClient http, boolean configured) {
    }

    MawClient(MawProperties props, net.rdlultra.platform.AppSettings settings, StringRedisTemplate redis,
              io.micrometer.core.instrument.MeterRegistry meters) {
        this.props = props;
        this.settings = settings;
        this.redis = redis;
        this.meters = meters;
        io.micrometer.core.instrument.Gauge.builder("rdlultra.maw.circuit.open", openUntil,
                        u -> Instant.now().isBefore(u.get()) ? 1 : 0)
                .description("1 while the MAW circuit breaker is open").register(meters);
    }

    /** Builds the client of the current MAW settings; rebuilt when the maw section's version changes. */
    private Built current() {
        net.rdlultra.platform.AppSettings.Maw m = settings.maw();
        Built b = built;
        if (b == null || b.version() != m.version()) {
            b = new Built(m.version(), http(m.baseUrl(), m.apiKey(), props.connectTimeout(), props.readTimeout()),
                    m.configured());
            built = b;
        }
        return b;
    }

    static RestClient http(String baseUrl, String apiKey, Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(connectTimeout);
        f.setReadTimeout(readTimeout);
        return RestClient.builder()
                .baseUrl(baseUrl == null || baseUrl.isBlank() ? "http://maw.invalid" : baseUrl.replaceAll("/+$", "") + "/v1")
                .requestFactory(f)
                .defaultHeader("Authorization", "Bearer " + (apiKey == null ? "" : apiKey))
                .build();
    }

    /** Thrown when MAW must not be called now (budget exhausted, breaker open, not configured). */
    static class Unavailable extends DomainException {
        Unavailable(String code) {
            super(code, "MAW is temporarily unavailable: " + code);
        }
    }

    static class MawError extends DomainException {
        final int status;

        MawError(int status, String detail) {
            super("maw_error_" + status, detail);
            this.status = status;
        }
    }

    Map<String, Object> update(Map<String, Object> body, Lane lane) {
        return call(lane, http -> http.post().uri("/ext/updates").contentType(MediaType.APPLICATION_JSON)
                .body(Json.write(body)).retrieve().body(String.class));
    }

    Map<String, Object> updateBatch(List<Map<String, Object>> items) {
        return call(Lane.BACKGROUND, http -> http.post().uri("/ext/updates/batch").contentType(MediaType.APPLICATION_JSON)
                .body(Json.write(Map.of("items", items))).retrieve().body(String.class));
    }

    Map<String, Object> requests(List<Long> ids) {
        String csv = String.join(",", ids.stream().map(String::valueOf).toList());
        return call(Lane.POLL, http -> http.get().uri(u -> u.path("/ext/requests").queryParam("ids", csv)
                .queryParam("lang", "tr").build()).retrieve().body(String.class));
    }

    Map<String, Object> profile(long researcherId) {
        Map<String, Object> out = call(Lane.PULL, http -> http.get().uri("/ext/researchers/{id}/profile", researcherId)
                .retrieve().body(String.class));
        requireSchema(out);
        return out;
    }

    Map<String, Object> publications(long researcherId, Instant since, int page, int size) {
        Map<String, Object> out = call(Lane.PULL, http -> http.get().uri(u -> {
            var b = u.path("/ext/researchers/{id}/publications").queryParam("page", page).queryParam("size", size)
                    .queryParam("include_inactive", true);
            if (since != null) {
                b.queryParam("since", since.toString());
            }
            return b.build(researcherId);
        }).retrieve().body(String.class));
        requireSchema(out);
        return out;
    }

    void erase(long researcherId) {
        call(Lane.BACKGROUND, http -> http.delete().uri("/ext/researchers/{id}", researcherId).retrieve().body(String.class));
    }

    Map<String, Object> health() {
        return call(Lane.USER, http -> http.get().uri("/ext/health").retrieve().body(String.class));
    }

    boolean configured() {
        return settings.maw().configured();
    }

    // ---------------------------------------------------------------- budget, breaker, errors

    /** Every MAW call is timed: rdlultra_maw_requests_seconds{lane, outcome} (outcome = ok, http_4xx, http_5xx, unreachable, budget, circuit). */
    private Map<String, Object> call(Lane lane, java.util.function.Function<RestClient, String> request) {
        Built client = current();
        if (!client.configured()) {
            throw new Unavailable("maw_not_configured");
        }
        if (Instant.now().isBefore(openUntil.get())) {
            count(lane, "circuit");
            throw new Unavailable("maw_circuit_open");
        }
        try {
            acquire(lane);
        } catch (Unavailable e) {
            count(lane, "budget");
            throw e;
        }
        io.micrometer.core.instrument.Timer.Sample sample = io.micrometer.core.instrument.Timer.start(meters);
        String outcome = "ok";
        try {
            String body = request.apply(client.http());
            consecutiveFailures.set(0);
            return body == null || body.isBlank() ? Map.of() : Json.read(body, Map.class);
        } catch (RestClientResponseException e) {
            HttpStatusCode s = e.getStatusCode();
            outcome = s.is5xxServerError() ? "http_5xx" : "http_4xx";
            if (s.is5xxServerError() || s.value() == 429 || s.value() == 408) {
                tripIfNeeded();
            }
            String detail = e.getResponseBodyAsString();
            log.warn("MAW {} → {} {}", lane, s.value(), detail.length() > 300 ? detail.substring(0, 300) : detail);
            throw new MawError(s.value(), detail);
        } catch (org.springframework.web.client.ResourceAccessException e) {
            outcome = "unreachable";
            tripIfNeeded();
            throw new Unavailable("maw_unreachable");
        } finally {
            sample.stop(meters.timer("rdlultra.maw.requests", "lane", lane.name().toLowerCase(java.util.Locale.ROOT),
                    "outcome", outcome));
        }
    }

    private void count(Lane lane, String outcome) {
        meters.counter("rdlultra.maw.rejected", "lane", lane.name().toLowerCase(java.util.Locale.ROOT), "reason", outcome)
                .increment();
    }

    private void tripIfNeeded() {
        if (consecutiveFailures.incrementAndGet() >= BREAKER_THRESHOLD) {
            openUntil.set(Instant.now().plus(BREAKER_OPEN));
            consecutiveFailures.set(0);
            log.error("MAW circuit opened for {}s", BREAKER_OPEN.toSeconds());
        }
    }

    /** Fixed-window token budget per minute shared by all replicas; background lanes leave the user share free. */
    private void acquire(Lane lane) {
        long minute = Instant.now().getEpochSecond() / 60;
        String key = "rdlultra:maw:budget:" + minute;
        Long used = redis.opsForValue().increment(key);
        if (used != null && used == 1L) {
            redis.expire(key, Duration.ofSeconds(120));
        }
        long limit = lane == Lane.USER ? props.ratePerMinute()
                : (long) Math.floor(props.ratePerMinute() * (1 - props.userShare()));
        if (used != null && used > limit) {
            throw new Unavailable("maw_budget_exhausted");
        }
    }

    private static void requireSchema(Map<String, Object> body) {
        Object v = body.get("schema_version");
        if (v != null && !"1".equals(String.valueOf(v))) {
            throw new DomainException.Invalid("maw_schema_unsupported", String.valueOf(v));
        }
    }
}
