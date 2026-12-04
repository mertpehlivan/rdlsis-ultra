package net.rdlultra.shared.text;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Folding and slugs for Turkish and Azerbaijani text (PLAN §3 search rules):
 * İ/I/ı/i→i, ə→e, ş→s, ç→c, ğ→g, ö→o, ü→u, x→x, q→q; remaining diacritics stripped.
 * The same fold is used at index and query time.
 */
public final class Slugs {

    private Slugs() {
    }

    /**
     * Escapes LIKE wildcards ({@code %}, {@code _}) and the escape character itself for {@code LIKE ? ESCAPE '\'}
     * (security review: user input must not turn a search into an unanchored wildcard scan).
     */
    public static String likeEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public static String fold(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case 'İ', 'I', 'ı', 'i' -> b.append('i');
                case 'Ə', 'ə' -> b.append('e');
                case 'Ş', 'ş' -> b.append('s');
                case 'Ç', 'ç' -> b.append('c');
                case 'Ğ', 'ğ' -> b.append('g');
                case 'Ö', 'ö' -> b.append('o');
                case 'Ü', 'ü' -> b.append('u');
                default -> b.append(Character.toLowerCase(c));
            }
        }
        String n = Normalizer.normalize(b.toString(), Normalizer.Form.NFD);
        return n.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    /**
     * Title key for matching works without a DOI (rejection memory, Ş6): folded title with every
     * non-alphanumeric character removed, then {@code |year} (empty year when unknown) — the rdl-sis
     * {@code titleKey} format, with Turkish/Azerbaijani folding. Null when the folded title is shorter than
     * 10 characters (too ambiguous to match on).
     */
    public static String titleKey(String title, Integer year) {
        if (title == null) {
            return null;
        }
        String norm = fold(title).replaceAll("[^a-z0-9]", "");
        if (norm.length() < 10) {
            return null;
        }
        if (norm.length() > 580) {
            norm = norm.substring(0, 580);
        }
        return norm + "|" + (year == null ? "" : year);
    }

    public static String slugify(String s, int maxLength) {
        String slug = fold(s).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        if (slug.length() > maxLength) {
            slug = slug.substring(0, maxLength).replaceAll("-+$", "");
        }
        return slug.isEmpty() ? "x" : slug;
    }
}
