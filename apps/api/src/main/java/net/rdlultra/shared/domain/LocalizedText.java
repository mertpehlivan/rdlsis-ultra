package net.rdlultra.shared.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Text in the supported UI languages and the single resolver used by every module
 * (rdl-sis had a dozen divergent copies of this logic).
 */
public record LocalizedText(String tr, String en, String az) {

    public LocalizedText {
        tr = blankToNull(tr);
        en = blankToNull(en);
        az = blankToNull(az);
    }

    public static LocalizedText of(String tr, String en, String az) {
        return new LocalizedText(tr, en, az);
    }

    public static LocalizedText fromMap(Map<String, String> map) {
        if (map == null) {
            return new LocalizedText(null, null, null);
        }
        return new LocalizedText(map.get(Locales.TR), map.get(Locales.EN), map.get(Locales.AZ));
    }

    public Optional<String> get(String locale) {
        return Optional.ofNullable(switch (Locales.normalize(locale)) {
            case Locales.EN -> en;
            case Locales.AZ -> az;
            default -> tr;
        });
    }

    /** Requested locale, then the fallback chain, then any non-empty value. */
    public String resolve(String locale, List<String> fallbackChain) {
        Optional<String> direct = get(locale);
        if (direct.isPresent()) {
            return direct.get();
        }
        for (String l : fallbackChain) {
            Optional<String> v = get(l);
            if (v.isPresent()) {
                return v.get();
            }
        }
        return tr != null ? tr : en != null ? en : az;
    }

    public String resolve(String locale) {
        return resolve(locale, Locales.DEFAULT_FALLBACK);
    }

    public boolean has(String locale) {
        return get(locale).isPresent();
    }

    public boolean hasAll(List<String> locales) {
        return locales.stream().allMatch(this::has);
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isEmpty() {
        return tr == null && en == null && az == null;
    }

    public Map<String, String> toMap() {
        Map<String, String> m = new LinkedHashMap<>();
        if (tr != null) {
            m.put(Locales.TR, tr);
        }
        if (en != null) {
            m.put(Locales.EN, en);
        }
        if (az != null) {
            m.put(Locales.AZ, az);
        }
        return m;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
