package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Readers for rdl-sis form values. rdl-sis stored strings, numbers, and "bilingual" objects
 * ({@code {"tr":…,"en":…,"az":…,"_custom":true}}) interchangeably (audit F6); these helpers turn
 * them into plain text, Ultra LocalizedText or candidate labels for code matching.
 */
public final class Values {

    /** "12500 TRY", "12500.5 USD" — the exact format rdl-sis' CurrencyAmountInput writes. */
    private static final Pattern MONEY = Pattern.compile("^\\s*(\\d{1,15}(?:\\.\\d{1,2})?)\\s+([A-Z]{3})\\s*$");
    private static final Pattern ISO_DATE = Pattern.compile("^(\\d{4})(-\\d{2})?(-\\d{2})?([T ].*)?$");

    private Values() {
    }

    public static boolean isEmpty(Object v) {
        if (v == null) {
            return true;
        }
        if (v instanceof String s) {
            return s.isBlank();
        }
        if (v instanceof List<?> l) {
            return l.isEmpty() || l.stream().allMatch(Values::isEmpty);
        }
        if (v instanceof Map<?, ?> m) {
            return m.entrySet().stream().filter(e -> !String.valueOf(e.getKey()).startsWith("_"))
                    .allMatch(e -> isEmpty(e.getValue()));
        }
        return false;
    }

    /** Plain text in the preferred locale (falls back tr → en → az → first). */
    public static String text(Object v, String locale) {
        if (v == null) {
            return null;
        }
        if (v instanceof Map<?, ?> m) {
            for (String l : new String[]{locale, "tr", "en", "az"}) {
                Object x = m.get(l);
                if (x instanceof String s && !s.isBlank()) {
                    return s.strip();
                }
            }
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!String.valueOf(e.getKey()).startsWith("_") && e.getValue() instanceof String s && !s.isBlank()) {
                    return s.strip();
                }
            }
            return null;
        }
        if (v instanceof List<?> l) {
            List<String> parts = new ArrayList<>();
            l.forEach(x -> {
                String t = text(x, locale);
                if (t != null) {
                    parts.add(t);
                }
            });
            return parts.isEmpty() ? null : String.join("; ", parts);
        }
        String s = v.toString().strip();
        return s.isEmpty() ? null : s;
    }

    /** Ultra LocalizedText payload {lang, tr?, en?, az?}; original language = institution locale when present. */
    public static Map<String, Object> localized(Object v, String locale) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (v instanceof Map<?, ?> m) {
            for (String l : List.of("tr", "en", "az")) {
                if (m.get(l) instanceof String s && !s.isBlank()) {
                    out.put(l, s.strip());
                }
            }
        } else {
            String t = text(v, locale);
            if (t != null) {
                out.put(locale, t);
            }
        }
        if (out.isEmpty()) {
            return null;
        }
        String lang = out.containsKey(locale) ? locale : out.keySet().iterator().next();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("lang", lang);
        r.putAll(out);
        return r;
    }

    /** All label candidates of a value (each language variant and the raw string). */
    public static List<String> labels(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!String.valueOf(e.getKey()).startsWith("_") && e.getValue() instanceof String s && !s.isBlank()) {
                    out.add(s.strip());
                }
            }
        } else if (v != null && !(v instanceof List<?>)) {
            String s = v.toString().strip();
            if (!s.isEmpty()) {
                out.add(s);
                // rdl-sis select codes such as "PhD_Defense", "second_advisor"
                if (s.contains("_")) {
                    out.add(s.replace('_', ' '));
                }
            }
        }
        return out;
    }

    /**
     * Administrator decision (panel code map) first, then the explicit crosswalk, then target label/code match,
     * for each label variant. A value that ends without a code is recorded as a code-mapping gap.
     */
    public static String code(Ctx ctx, String list, Object v) {
        List<String> labels = labels(v);
        CodeMap.Decision d = ctx.codeMap.decision(list, labels);
        if (d != null && d.code() != null && ctx.ref.exists(list, d.code())) {
            ctx.codeMap.used(d);
            return d.code();
        }
        String c = matchCode(ctx, list, labels);
        if (c == null && !labels.isEmpty()) {
            ctx.codeMap.gap(list, labels.getFirst(), "REF_VALUE_UNMATCHED:" + list, d != null && d.skip());
            if (d != null && d.skip()) {
                ctx.codeMap.used(d);
            }
        }
        return c;
    }

    private static String matchCode(Ctx ctx, String list, List<String> labels) {
        for (String l : labels) {
            String c = ctx.mapping.value(list, l);
            if (c != null && ctx.ref.exists(list, c)) {
                return c;
            }
        }
        for (String l : labels) {
            String c = ctx.ref.byLabel(list, l);
            if (c != null) {
                return c;
            }
        }
        return null;
    }

    public record Money(String amount, String currency) {
    }

    /**
     * Only the machine-written "<amount> <ISO-4217>" format is accepted; free text such as
     * "150.000 TL" or "1,5 milyon" is never guessed (returns null, caller reports UNMAPPABLE).
     */
    public static Money money(Object v) {
        String s = v instanceof Map<?, ?> m ? (m.get("amount") != null && m.get("currency") != null
                ? m.get("amount") + " " + m.get("currency") : text(v, "en")) : v == null ? null : v.toString();
        if (s == null) {
            return null;
        }
        Matcher mm = MONEY.matcher(s);
        if (!mm.matches()) {
            return null;
        }
        try {
            Currency.getInstance(mm.group(2));
        } catch (IllegalArgumentException e) {
            return null;
        }
        return new Money(new BigDecimal(mm.group(1)).setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString(), mm.group(2));
    }

    /** ISO date (possibly with time) or a bare year number → "YYYY", "YYYY-MM" or "YYYY-MM-DD". */
    public static String date(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            int y = n.intValue();
            return y >= 1000 && y <= 9999 ? String.valueOf(y) : null;
        }
        String s = text(v, "en");
        if (s == null) {
            return null;
        }
        Matcher m = ISO_DATE.matcher(s.strip());
        if (!m.matches()) {
            return null;
        }
        return m.group(1) + (m.group(2) == null ? "" : m.group(2)) + (m.group(2) == null || m.group(3) == null ? "" : m.group(3));
    }

    public static Integer year(Object v) {
        String d = date(v);
        return d == null ? null : Integer.parseInt(d.substring(0, 4));
    }

    public static Integer integer(Object v) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        String s = text(v, "en");
        if (s == null || !s.matches("-?\\d{1,9}")) {
            return null;
        }
        return Integer.parseInt(s);
    }

    public static BigDecimal number(Object v) {
        if (v instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        String s = text(v, "en");
        if (s == null || !s.matches("-?\\d+(\\.\\d+)?")) {
            return null;
        }
        return new BigDecimal(s);
    }

    public static Boolean bool(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        String s = text(v, "en");
        if (s == null) {
            return null;
        }
        return switch (Text.key(s)) {
            case "true", "yes", "evet", "1" -> true;
            case "false", "no", "hayir", "0" -> false;
            default -> null;
        };
    }

    /** Tags: arrays stay arrays; a string becomes a one-element list (never split silently). */
    public static List<String> tags(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                String t = text(o, "tr");
                if (t != null) {
                    out.add(t);
                }
            }
        } else {
            String t = text(v, "tr");
            if (t != null) {
                out.add(t);
            }
        }
        return out;
    }

    /** SDG values: numbers, "3", "SDG 3", "SDG-3", {"no":3} objects. */
    public static List<Integer> sdgs(Object v) {
        List<Integer> out = new ArrayList<>();
        for (Object o : v instanceof List<?> l ? l : List.of(v)) {
            Integer n = null;
            if (o instanceof Number num) {
                n = num.intValue();
            } else if (o instanceof Map<?, ?> m) {
                Object x = m.get("no") != null ? m.get("no") : m.get("value") != null ? m.get("value") : m.get("id");
                n = x == null ? null : integer(x);
            } else if (o != null) {
                Matcher mm = Pattern.compile("^(?i)(sdg[- ]?)?(\\d{1,2})\\b.*$").matcher(o.toString().strip());
                n = mm.matches() ? Integer.parseInt(mm.group(2)) : null;
            }
            if (n != null && n >= 1 && n <= 17 && !out.contains(n)) {
                out.add(n);
            }
        }
        return out;
    }

    public static String json(Object v) {
        return v instanceof String s ? s : Json.write(v);
    }
}
