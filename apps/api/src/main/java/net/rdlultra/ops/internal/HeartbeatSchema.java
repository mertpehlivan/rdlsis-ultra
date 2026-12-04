package net.rdlultra.ops.internal;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * K28 heartbeat payload schema (agent-protocol §5.1 {@code rdlultra.heartbeat/v1}): a closed key set with typed, non-free
 * values — no personal data, no domain name, no IP, no free text. The API checks the agent's preview against it and
 * shows any violation next to the payload, so an agent change that would leak data is visible before O8 sends anything.
 */
final class HeartbeatSchema {

    static final String SCHEMA = "rdlultra.heartbeat/v1";
    static final Set<String> TOP = Set.of("schema", "installationId", "version", "channel", "sentAt", "components",
            "certificate", "backup", "disk");
    static final Set<String> COMPONENTS = Set.of("api", "web", "postgres", "valkey", "s3", "caddy", "agent");
    static final Set<String> COMPONENT_VALUES = Set.of("healthy", "unhealthy", "starting", "none", "running", "created",
            "restarting", "removing", "paused", "exited", "dead");
    static final Map<String, Set<String>> NESTED = Map.of("certificate", Set.of("daysLeft"),
            "backup", Set.of("lastSuccessAgeHours"), "disk", Set.of("usedPercent"));
    private static final Pattern UUID_RE = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9._+-]{0,40}$");

    private HeartbeatSchema() {
    }

    /** Violations of the schema (empty = valid). Messages name keys only, never values. */
    static List<String> violations(JsonNode payload) {
        List<String> v = new ArrayList<>();
        if (payload == null || !payload.isObject()) {
            v.add("payload: not an object");
            return v;
        }
        for (String k : payload.propertyNames()) {
            if (!TOP.contains(k)) {
                v.add("unexpected key: " + k);
            }
        }
        if (!SCHEMA.equals(text(payload.get("schema")))) {
            v.add("schema: expected " + SCHEMA);
        }
        String id = text(payload.get("installationId"));
        if (id != null && !id.isEmpty() && !UUID_RE.matcher(id).matches()) {
            v.add("installationId: not a UUID");
        }
        for (String k : List.of("version", "channel")) {
            String s = text(payload.get(k));
            if (payload.has(k) && (s == null || !TOKEN.matcher(s).matches())) {
                v.add(k + ": not a short token");
            }
        }
        String sent = text(payload.get("sentAt"));
        if (sent != null) {
            try {
                Instant.parse(sent);
            } catch (DateTimeParseException e) {
                v.add("sentAt: not an RFC 3339 time");
            }
        }
        JsonNode comps = payload.get("components");
        if (comps != null && !comps.isNull()) {
            if (!comps.isObject()) {
                v.add("components: not an object");
            } else {
                for (Map.Entry<String, JsonNode> e : comps.properties()) {
                    if (!COMPONENTS.contains(e.getKey())) {
                        v.add("components: unexpected component " + e.getKey());
                    }
                    if (!COMPONENT_VALUES.contains(text(e.getValue()))) {
                        v.add("components." + e.getKey() + ": unexpected value");
                    }
                }
            }
        }
        NESTED.forEach((section, keys) -> {
            JsonNode n = payload.get(section);
            if (n == null || n.isNull()) {
                return;
            }
            if (!n.isObject()) {
                v.add(section + ": not an object");
                return;
            }
            for (Map.Entry<String, JsonNode> e : n.properties()) {
                if (!keys.contains(e.getKey())) {
                    v.add(section + ": unexpected key " + e.getKey());
                } else if (!e.getValue().isNull() && !e.getValue().isIntegralNumber()) {
                    v.add(section + "." + e.getKey() + ": not an integer");
                }
            }
        });
        return v;
    }

    static String text(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode() || !n.isString() ? null : n.asString();
    }
}
