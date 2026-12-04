package net.rdlultra.migrate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Text helpers. The fold, slug, identifier and name-variant rules are deliberate copies of
 * RDL Ultra's {@code shared/text/Slugs}, {@code shared/text/Identifiers} and
 * {@code people/internal/NameVariants} so migrated values are byte-identical to values the
 * application itself would produce. Keep them in sync when Ultra changes.
 */
public final class Text {

    private static final Pattern DOI = Pattern.compile("^10\\.\\d{4,9}/\\S+$");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz".toCharArray();

    private Text() {
    }

    // ------------------------------------------------------------------ fold / slug (Ultra Slugs)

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

    public static String slugify(String s, int maxLength) {
        String slug = fold(s).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        if (slug.length() > maxLength) {
            slug = slug.substring(0, maxLength).replaceAll("-+$", "");
        }
        return slug.isEmpty() ? "x" : slug;
    }

    /** Fold + collapse punctuation/whitespace: a comparison key for labels and titles. */
    public static String key(String s) {
        return fold(s).replaceAll("[^a-z0-9]+", " ").strip();
    }

    // ------------------------------------------------------------------ identifiers (Ultra Identifiers)

    public static Optional<String> normalizeDoi(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String v = raw.strip()
                .replaceFirst("(?i)^https?://(dx\\.)?doi\\.org/", "")
                .replaceFirst("(?i)^doi:\\s*", "")
                .toLowerCase(Locale.ROOT);
        return DOI.matcher(v).matches() ? Optional.of(v) : Optional.empty();
    }

    public static String normalizeOrcid(String raw) {
        return raw.strip().replaceFirst("(?i)^https?://orcid\\.org/", "").toUpperCase(Locale.ROOT);
    }

    /** ISO 7064 MOD 11-2. */
    public static boolean isValidOrcid(String orcid) {
        if (orcid == null || !orcid.matches("\\d{4}-\\d{4}-\\d{4}-\\d{3}[\\dX]")) {
            return false;
        }
        String digits = orcid.replace("-", "");
        int total = 0;
        for (int i = 0; i < 15; i++) {
            total = (total + Character.getNumericValue(digits.charAt(i))) * 2;
        }
        int result = (12 - total % 11) % 11;
        return digits.charAt(15) == (result == 10 ? 'X' : Character.forDigit(result, 10));
    }

    /** Builds a checksum-valid ORCID from 15 digits (used by the anonymiser). */
    public static String orcidFromDigits(String fifteen) {
        int total = 0;
        for (int i = 0; i < 15; i++) {
            total = (total + Character.getNumericValue(fifteen.charAt(i))) * 2;
        }
        int result = (12 - total % 11) % 11;
        String d = fifteen + (result == 10 ? "X" : String.valueOf(result));
        return d.substring(0, 4) + "-" + d.substring(4, 8) + "-" + d.substring(8, 12) + "-" + d.substring(12);
    }

    public static String normalizeIsbn(String raw) {
        return raw.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    public static boolean isValidIsbn(String raw) {
        String s = normalizeIsbn(raw);
        if (s.matches("\\d{13}")) {
            int sum = 0;
            for (int i = 0; i < 12; i++) {
                sum += (s.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
            }
            return (10 - sum % 10) % 10 == s.charAt(12) - '0';
        }
        if (s.matches("\\d{9}[\\dX]")) {
            int sum = 0;
            for (int i = 0; i < 10; i++) {
                int d = s.charAt(i) == 'X' ? 10 : s.charAt(i) - '0';
                sum += d * (10 - i);
            }
            return sum % 11 == 0;
        }
        return false;
    }

    public static String normalizeIssn(String raw) {
        String s = raw.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        return s.length() == 8 ? s.substring(0, 4) + "-" + s.substring(4) : s;
    }

    public static boolean isValidIssn(String raw) {
        String s = normalizeIssn(raw).replace("-", "");
        if (!s.matches("\\d{7}[\\dX]")) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 7; i++) {
            sum += (s.charAt(i) - '0') * (8 - i);
        }
        int check = (11 - sum % 11) % 11;
        return s.charAt(7) == (check == 10 ? 'X' : Character.forDigit(check, 10));
    }

    /** "WOS:000123…" (any case, optional prefix) → "WOS:000123…"; null when not a WoS UT. */
    public static String normalizeWosUt(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.strip().toUpperCase(Locale.ROOT).replaceFirst("^WOS:", "");
        return v.matches("[A-Z0-9]{15}") ? "WOS:" + v : null;
    }

    public static String normalizeScopusEid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.strip();
        if (v.matches("2-s2\\.0-\\d{6,}")) {
            return v;
        }
        return v.matches("\\d{8,}") ? "2-s2.0-" + v : null;
    }

    // ------------------------------------------------------------------ name variants (Ultra NameVariants)

    public static List<String> nameVariants(String given, String family) {
        Set<String> out = new LinkedHashSet<>();
        String g = given.strip();
        String f = family.strip();
        addForms(out, g, f);
        addForms(out, latinize(g, false), latinize(f, false));
        addForms(out, latinize(g, true), latinize(f, true));
        out.remove(g + " " + f);
        return List.copyOf(out);
    }

    private static void addForms(Set<String> out, String g, String f) {
        String initials = initials(g);
        out.add(g + " " + f);
        out.add(f + ", " + g);
        out.add(f + ", " + initials);
        out.add(initials + " " + f);
        String fg = fold(g);
        String ff = fold(f);
        out.add(cap(fg) + " " + cap(ff));
        out.add(cap(ff) + ", " + initials(cap(fg)));
    }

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
        for (String w : s.split(" ")) {
            if (w.isEmpty()) {
                continue;
            }
            if (!b.isEmpty()) {
                b.append(' ');
            }
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ ids / hashes

    /** UUIDv7 (RFC 9562): 48-bit unix ms + random. Same layout Ultra's Ids.newId() produces. */
    public static UUID uuid7() {
        long ms = System.currentTimeMillis();
        long rand = RANDOM.nextLong();
        long msb = (ms << 16) | 0x7000L | (RANDOM.nextInt() & 0x0FFF);
        long lsb = (rand & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }

    /** Deterministic name-based UUID (v5-style, SHA-256 based) for entities that had no UUID in rdl-sis. */
    public static UUID nameUuid(String namespace, String name) {
        byte[] h = sha256Bytes(namespace + "\u0000" + name);
        h[6] = (byte) ((h[6] & 0x0F) | 0x50);
        h[8] = (byte) ((h[8] & 0x3F) | 0x80);
        long msb = 0;
        long lsb = 0;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (h[i] & 0xFF);
        }
        for (int i = 8; i < 16; i++) {
            lsb = (lsb << 8) | (h[i] & 0xFF);
        }
        return new UUID(msb, lsb);
    }

    public static String newPublicId() {
        char[] out = new char[10];
        for (int i = 0; i < out.length; i++) {
            out[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        }
        return new String(out);
    }

    public static String sha256(String s) {
        return HexFormat.of().formatHex(sha256Bytes(s));
    }

    public static byte[] sha256Bytes(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    public static String trimTo(String s, int max) {
        if (s == null) {
            return null;
        }
        String v = s.strip();
        return v.length() <= max ? v : v.substring(0, max);
    }
}
