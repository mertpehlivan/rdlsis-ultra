package net.rdlultra.shared.domain;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Supported UI locales. */
public final class Locales {

    public static final String TR = "tr";
    public static final String EN = "en";
    public static final String AZ = "az";
    public static final Set<String> UI = Set.of(TR, EN, AZ);
    public static final List<String> DEFAULT_FALLBACK = List.of(TR, EN, AZ);

    private Locales() {
    }

    /** Maps any language tag to a supported UI locale (unknown → en). */
    public static String normalize(String tag) {
        if (tag == null || tag.isBlank()) {
            return TR;
        }
        String lang = Locale.forLanguageTag(tag.replace('_', '-')).getLanguage();
        return UI.contains(lang) ? lang : EN;
    }

    public static boolean isSupported(String tag) {
        return tag != null && UI.contains(tag);
    }
}
