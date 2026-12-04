package net.rdlultra.people.internal;

import net.rdlultra.shared.text.Slugs;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Bibliographic name variants used for author matching (PLAN §9.4).
 * Covers citation forms (Family, G.), ASCII folding and common TR/AZ transliterations
 * (ə→a/e, x→kh, q→g, ş→sh, ç→ch, ğ→gh). The AZ patronymic (oğlu/qızı) is never part of the
 * family name in citation forms.
 */
final class NameVariants {

    private NameVariants() {
    }

    static List<String> generate(String given, String family) {
        Set<String> out = new LinkedHashSet<>();
        String g = given.strip();
        String f = family.strip();
        addForms(out, g, f);
        for (String[] alt : transliterations(g, f)) {
            addForms(out, alt[0], alt[1]);
        }
        out.remove(g + " " + f);
        return List.copyOf(out);
    }

    private static void addForms(Set<String> out, String g, String f) {
        String initials = initials(g);
        out.add(g + " " + f);
        out.add(f + ", " + g);
        out.add(f + ", " + initials);
        out.add(initials + " " + f);
        String fg = Slugs.fold(g);
        String ff = Slugs.fold(f);
        out.add(cap(fg) + " " + cap(ff));
        out.add(cap(ff) + ", " + initials(cap(fg)));
    }

    private static List<String[]> transliterations(String g, String f) {
        return List.of(
                new String[]{latinize(g, false), latinize(f, false)},
                new String[]{latinize(g, true), latinize(f, true)});
    }

    /** English-style transliteration; {@code schwaAsA}: ə→a (Aliyev) instead of ə→e. */
    private static String latinize(String s, boolean schwaAsA) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case 'ə' -> b.append(schwaAsA ? 'a' : 'e');
                case 'Ə' -> b.append(schwaAsA ? 'A' : 'E');
                case 'x' -> b.append("kh");
                case 'X' -> b.append("Kh");
                case 'q' -> b.append('g');
                case 'Q' -> b.append('G');
                case 'ş' -> b.append("sh");
                case 'Ş' -> b.append("Sh");
                case 'ç' -> b.append("ch");
                case 'Ç' -> b.append("Ch");
                case 'ğ' -> b.append("gh");
                case 'Ğ' -> b.append("Gh");
                case 'ı' -> b.append('i');
                case 'İ' -> b.append('I');
                case 'ö' -> b.append('o');
                case 'Ö' -> b.append('O');
                case 'ü' -> b.append('u');
                case 'Ü' -> b.append('U');
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    private static String initials(String given) {
        StringBuilder b = new StringBuilder();
        for (String part : given.split("[\\s-]+")) {
            if (!part.isBlank()) {
                if (!b.isEmpty()) {
                    b.append(' ');
                }
                b.append(part.substring(0, 1).toUpperCase(Locale.ROOT)).append('.');
            }
        }
        return b.toString();
    }

    private static String cap(String s) {
        StringBuilder b = new StringBuilder();
        for (String part : s.split(" ")) {
            if (part.isEmpty()) {
                continue;
            }
            if (!b.isEmpty()) {
                b.append(' ');
            }
            b.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return b.toString();
    }
}
