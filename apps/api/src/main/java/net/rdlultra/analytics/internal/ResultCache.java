package net.rdlultra.analytics.internal;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * In-memory LRU cache of metric results. Keys contain (metric, canonical filters/options, enforced
 * scope, data versions of the metric's families or the frozen snapshot), so stale entries are never
 * served: any projection bumps the version and changes the key.
 */
@Component
class ResultCache {

    private static final int MAX = 2000;

    private final Map<String, Object> entries = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
            return size() > MAX;
        }
    };

    @SuppressWarnings("unchecked")
    <T> T get(String key, Supplier<T> compute) {
        synchronized (entries) {
            Object v = entries.get(key);
            if (v != null) {
                return (T) v;
            }
        }
        T value = compute.get();
        synchronized (entries) {
            entries.put(key, value);
        }
        return value;
    }

    void clear() {
        synchronized (entries) {
            entries.clear();
        }
    }
}
