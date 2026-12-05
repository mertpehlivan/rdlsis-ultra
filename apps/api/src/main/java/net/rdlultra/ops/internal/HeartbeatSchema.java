package net.rdlultra.ops.internal;

import net.rdlultra.shared.json.Json;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * K28 heartbeat payload schema ({@code rdlultra.heartbeat/v1}, agent-protocol §5.11). The schema itself is the shared
 * file {@code agent/internal/heartbeat/schema/heartbeat.v1.json} (packed into the jar as
 * {@code heartbeat/heartbeat.v1.json}); this class validates against it with the same deliberately small JSON Schema
 * subset as the agent and the fleet board (type, enum, pattern, minimum, maximum, properties, required,
 * additionalProperties false; any other keyword makes the schema invalid). The API checks the exact bytes the agent
 * shows (and sent) and puts any violation next to them, so an agent change that would leak data is visible at once.
 */
final class HeartbeatSchema {

    static final String SCHEMA = "rdlultra.heartbeat/v1";
    static final String RESOURCE = "/heartbeat/heartbeat.v1.json";
    private static final Set<String> ANNOTATIONS = Set.of("$schema", "$id", "title", "description");
    private static final Set<String> TYPES = Set.of("object", "string", "integer", "number", "boolean", "null");
    /** Duplicate keys are refused: a second value under the same key could carry text past the first. */
    private static final JsonMapper STRICT = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final Pattern SAFE_KEY = Pattern.compile("^[A-Za-z][A-Za-z0-9]{0,39}$");

    /** One compiled schema node. */
    record Node(List<String> types, List<String> enumValues, Pattern pattern, BigDecimal minimum, BigDecimal maximum,
                Map<String, Node> properties, List<String> required, boolean closed) {

        boolean hasType(String t) {
            return types.contains(t);
        }
    }

    static final Node ROOT = compile(load());

    private HeartbeatSchema() {
    }

    static JsonNode load() {
        try (InputStream in = HeartbeatSchema.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("heartbeat schema missing from the classpath: " + RESOURCE);
            }
            return Json.MAPPER.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Node compile(JsonNode n) {
        return compile(n, "$");
    }

    private static Node compile(JsonNode n, String path) {
        if (n == null || !n.isObject()) {
            throw new IllegalArgumentException(path + ": schema node is not an object");
        }
        List<String> types = new ArrayList<>();
        List<String> enumValues = new ArrayList<>();
        Pattern pattern = null;
        BigDecimal min = null;
        BigDecimal max = null;
        Map<String, Node> props = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        boolean closed = false;
        for (String k : n.propertyNames()) {
            JsonNode v = n.get(k);
            switch (k) {
                case "type" -> {
                    if (v.isString()) {
                        types.add(v.asString());
                    } else if (v.isArray()) {
                        v.forEach(t -> types.add(t.asString()));
                    } else {
                        throw new IllegalArgumentException(path + ".type: invalid");
                    }
                    if (!TYPES.containsAll(types)) {
                        throw new IllegalArgumentException(path + ".type: unknown type");
                    }
                }
                case "enum" -> {
                    if (!v.isArray() || v.isEmpty()) {
                        throw new IllegalArgumentException(path + ".enum: not a non-empty list");
                    }
                    v.forEach(e -> {
                        if (!e.isString()) {
                            throw new IllegalArgumentException(path + ".enum: only strings");
                        }
                        enumValues.add(e.asString());
                    });
                }
                case "pattern" -> {
                    String p = v.asString();
                    if (!p.startsWith("^") || !p.endsWith("$")) {
                        throw new IllegalArgumentException(path + ".pattern: must be anchored");
                    }
                    pattern = Pattern.compile(p);
                }
                case "minimum" -> min = v.decimalValue();
                case "maximum" -> max = v.decimalValue();
                case "properties" -> {
                    for (String name : v.propertyNames()) {
                        props.put(name, compile(v.get(name), path + "." + name));
                    }
                }
                case "required" -> v.forEach(r -> required.add(r.asString()));
                case "additionalProperties" -> {
                    if (!v.isBoolean() || v.asBoolean()) {
                        throw new IllegalArgumentException(path + ".additionalProperties: only false is supported");
                    }
                    closed = true;
                }
                default -> {
                    if (!ANNOTATIONS.contains(k)) {
                        throw new IllegalArgumentException(path + ": unsupported keyword " + k);
                    }
                }
            }
        }
        if (types.isEmpty()) {
            throw new IllegalArgumentException(path + ": type is required");
        }
        if (!props.keySet().containsAll(required)) {
            throw new IllegalArgumentException(path + ".required: property without schema");
        }
        return new Node(List.copyOf(types), List.copyOf(enumValues), pattern, min, max, Map.copyOf(props),
                List.copyOf(required), closed);
    }

    /** Violations of the exact payload text (empty = valid). Messages name paths only, never values. */
    static List<String> violations(String payloadText) {
        if (payloadText == null) {
            return List.of("$: missing");
        }
        JsonNode doc;
        try {
            doc = STRICT.readTree(payloadText);
        } catch (RuntimeException e) {
            return List.of("$: not JSON or duplicate keys");
        }
        return violations(doc);
    }

    /** Violations of a parsed payload (empty = valid). */
    static List<String> violations(JsonNode payload) {
        List<String> out = new ArrayList<>();
        if (payload == null || payload.isMissingNode()) {
            out.add("$: missing");
            return out;
        }
        check(ROOT, payload, "$", out);
        return out;
    }

    private static String typeOf(JsonNode v) {
        if (v.isNull()) {
            return "null";
        }
        if (v.isBoolean()) {
            return "boolean";
        }
        if (v.isString()) {
            return "string";
        }
        if (v.isIntegralNumber()) {
            return "integer";
        }
        if (v.isNumber()) {
            return "number";
        }
        if (v.isObject()) {
            return "object";
        }
        return v.isArray() ? "array" : "unknown";
    }

    private static void check(Node n, JsonNode v, String path, List<String> out) {
        String t = typeOf(v);
        if (!n.hasType(t) && !("integer".equals(t) && n.hasType("number"))) {
            out.add(path + ": expected " + String.join(" or ", n.types()));
            return;
        }
        switch (t) {
            case "string" -> {
                String s = v.asString();
                if (!n.enumValues().isEmpty() && !n.enumValues().contains(s)) {
                    out.add(path + ": not one of the allowed values");
                }
                if (n.pattern() != null && !n.pattern().matcher(s).matches()) {
                    out.add(path + ": does not match the required format");
                }
            }
            case "integer", "number" -> {
                BigDecimal d = v.decimalValue();
                if (n.minimum() != null && d.compareTo(n.minimum()) < 0) {
                    out.add(path + ": below the minimum");
                }
                if (n.maximum() != null && d.compareTo(n.maximum()) > 0) {
                    out.add(path + ": above the maximum");
                }
            }
            case "object" -> {
                for (String r : n.required()) {
                    if (!v.has(r)) {
                        out.add(path + "." + r + ": required");
                    }
                }
                for (String k : new TreeSet<>(v.propertyNames())) {
                    Node sub = n.properties().get(k);
                    if (sub == null) {
                        if (n.closed()) {
                            out.add(path + ": unexpected property " + (SAFE_KEY.matcher(k).matches() ? k : "(non-identifier key)"));
                        }
                        continue;
                    }
                    check(sub, v.get(k), path + "." + k, out);
                }
            }
            default -> {
            }
        }
    }

    static String text(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode() || !n.isString() ? null : n.asString();
    }
}
