package net.rdlultra.shared.text;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Normalisation and checksum validation of scholarly identifiers. Single implementation for the
 * whole system (rdl-sis had several divergent private DOI normalisers).
 */
public final class Identifiers {

    private static final Pattern DOI = Pattern.compile("^10\\.\\d{4,9}/\\S+$");

    private Identifiers() {
    }

    /** Lower-case DOI without resolver prefix or "doi:" label; empty when not a DOI. */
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
}
