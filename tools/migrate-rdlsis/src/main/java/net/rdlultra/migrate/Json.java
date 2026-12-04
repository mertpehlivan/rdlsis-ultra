package net.rdlultra.migrate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Jackson helpers. Map keys are sorted on write so checksums are stable. */
public final class Json {

    public static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ObjectMapper CANONICAL = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private Json() {
    }

    public static String write(Object o) {
        try {
            return MAPPER.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Key-sorted serialisation used for checksums. */
    public static String canonical(Object o) {
        try {
            return CANONICAL.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Object parse(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readValue(s, Object.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    public static Map<String, Object> map(String s) {
        Object o = parse(s);
        return o instanceof Map<?, ?> ? cast(o) : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> cast(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : List.of();
    }

    public static Map<String, Object> read(Path p) throws IOException {
        return MAPPER.readValue(Files.readString(p), MAP);
    }

    public static Map<String, Object> read(InputStream in) throws IOException {
        return MAPPER.readValue(in, MAP);
    }

    public static Map<String, Object> resource(String name) {
        try (InputStream in = Json.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + name);
            }
            return read(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static <T> T convert(Object o, TypeReference<T> type) {
        return MAPPER.convertValue(o, type);
    }
}
