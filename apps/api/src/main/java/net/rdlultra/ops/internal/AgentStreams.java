package net.rdlultra.ops.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Relays an agent SSE stream (service logs, job logs) to the browser through an {@link SseEmitter}: events are
 * forwarded verbatim (id, event name, data) — the agent redacts every line before it leaves the agent, and nothing
 * here un-redacts or enriches them. The upstream connection is closed as soon as the browser goes away, the emitter
 * times out or the agent ends the stream.
 */
@Component
class AgentStreams {

    private static final Logger log = LoggerFactory.getLogger(AgentStreams.class);

    private final AgentClient agent;

    AgentStreams(AgentClient agent) {
        this.agent = agent;
    }

    /**
     * Opens the upstream first (so 404 / not configured become normal problems), then pumps on a virtual thread.
     * The response tells every proxy on the way not to cache, transform (compress) or buffer the stream:
     * {@code Cache-Control: no-cache, no-transform} and {@code X-Accel-Buffering: no} (see {@link #sseHeaders}).
     */
    ResponseEntity<SseEmitter> relay(String path, Map<String, String> query, String lastEventId, Duration timeout) {
        HttpResponse<InputStream> upstream = agent.open(path, query, "text/event-stream", lastEventId);
        InputStream in = upstream.body();
        SseEmitter emitter = new SseEmitter(timeout.toMillis());
        AtomicBoolean closed = new AtomicBoolean();
        Runnable close = () -> {
            if (closed.compareAndSet(false, true)) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // already gone
                }
            }
        };
        emitter.onCompletion(close);
        emitter.onTimeout(close);
        emitter.onError(t -> close.run());
        Thread.ofVirtual().name("ops-sse-relay").start(() -> pump(in, emitter, closed, close));
        return ResponseEntity.ok().headers(sseHeaders()).body(emitter);
    }

    /** Headers of every text/event-stream response of the API. */
    static HttpHeaders sseHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setCacheControl("no-cache, no-transform");
        h.set("X-Accel-Buffering", "no");
        return h;
    }

    private static void pump(InputStream in, SseEmitter emitter, AtomicBoolean closed, Runnable close) {
        try (BufferedReader rd = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String id = null;
            String event = null;
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = rd.readLine()) != null) {
                if (line.isEmpty()) {
                    if (!data.isEmpty() || event != null) {
                        SseEmitter.SseEventBuilder b = SseEmitter.event().data(data.toString());
                        if (id != null) {
                            b.id(id);
                        }
                        if (event != null) {
                            b.name(event);
                        }
                        emitter.send(b);
                    }
                    id = null;
                    event = null;
                    data.setLength(0);
                } else if (line.startsWith(":")) {
                    emitter.send(SseEmitter.event().comment(line.substring(1).strip()));
                } else {
                    int c = line.indexOf(':');
                    String field = c < 0 ? line : line.substring(0, c);
                    String value = c < 0 ? "" : line.substring(c + 1);
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    switch (field) {
                        case "id" -> id = value;
                        case "event" -> event = value;
                        case "data" -> {
                            if (!data.isEmpty()) {
                                data.append('\n');
                            }
                            data.append(value);
                        }
                        default -> {
                            // retry and unknown fields are not relayed
                        }
                    }
                }
            }
            emitter.complete();
        } catch (IOException | IllegalStateException e) {
            // browser disconnected (send failed) or upstream closed because the emitter ended
            if (!closed.get()) {
                log.debug("ops SSE relay ended: {}", e.getClass().getSimpleName());
            }
            try {
                emitter.complete();
            } catch (IllegalStateException ignored) {
                // already completed
            }
        } finally {
            close.run();
        }
    }
}
