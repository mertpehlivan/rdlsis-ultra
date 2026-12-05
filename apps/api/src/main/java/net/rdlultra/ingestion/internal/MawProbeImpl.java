package net.rdlultra.ingestion.internal;

import net.rdlultra.ingestion.MawProbe;
import net.rdlultra.platform.AppSettings;
import net.rdlultra.shared.json.Json;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.Map;

@Component
class MawProbeImpl implements MawProbe {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Override
    public Result test(AppSettings.Maw candidate) {
        long start = System.nanoTime();
        try {
            String body = MawClient.http(candidate.baseUrl(), candidate.apiKey(), TIMEOUT, TIMEOUT)
                    .get().uri("/ext/health").retrieve().body(String.class);
            Map<?, ?> m = body == null || body.isBlank() ? Map.of() : Json.read(body, Map.class);
            Object sv = m.get("schema_version");
            String schema = sv == null ? null : String.valueOf(sv);
            if (schema != null && !"1".equals(schema)) {
                return new Result(false, "maw_schema_unsupported", 200, schema, "schema_version " + schema, ms(start));
            }
            return new Result(true, "ok", 200, schema, null, ms(start));
        } catch (RestClientResponseException e) {
            int s = e.getStatusCode().value();
            String code = s == 401 || s == 403 ? "maw_unauthorized" : "maw_error";
            return new Result(false, code, s, null, clip(e.getStatusText() + " " + e.getResponseBodyAsString(),
                    candidate.apiKey()), ms(start));
        } catch (ResourceAccessException e) {
            return new Result(false, "maw_unreachable", 0, null, clip(e.getMessage(), candidate.apiKey()), ms(start));
        } catch (RuntimeException e) {
            return new Result(false, "maw_error", 0, null, clip(e.getMessage(), candidate.apiKey()), ms(start));
        }
    }

    private static String clip(String s, String secret) {
        if (s == null) {
            return null;
        }
        if (secret != null && !secret.isEmpty()) {
            s = s.replace(secret, "[REDACTED]");
        }
        s = s.replaceAll("[\r\n]+", " ").strip();
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
