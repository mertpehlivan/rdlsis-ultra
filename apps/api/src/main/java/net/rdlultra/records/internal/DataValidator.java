package net.rdlultra.records.internal;

import net.rdlultra.records.FieldType;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.FormSchema.Condition;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.records.RecordForms.FieldError;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.text.Identifiers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Validates and normalises one record payload against a form schema. Pure function of
 * (schema, data, reference lists) — unit-testable without a database.
 */
final class DataValidator {

    private static final Pattern DATE = Pattern.compile("^\\d{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12]\\d|3[01]))?)?$");
    private static final Pattern ACADEMIC_YEAR = Pattern.compile("^(\\d{4})-(\\d{4})$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern URL = Pattern.compile("^https?://\\S+$", Pattern.CASE_INSENSITIVE);

    private final ReferenceData reference;

    DataValidator(ReferenceData reference) {
        this.reference = reference;
    }

    record Outcome(List<FieldError> errors, Map<String, Object> normalized) {
    }

    Outcome validate(FormSchema schema, Map<String, Object> data) {
        List<FieldError> errors = new ArrayList<>();
        Map<String, Object> out = validateLevel(schema.fields(), data == null ? Map.of() : data, "", errors);
        return new Outcome(errors, out);
    }

    private Map<String, Object> validateLevel(List<FieldDef> fields, Map<String, Object> data, String prefix,
                                              List<FieldError> errors) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, FieldDef> known = new LinkedHashMap<>();
        fields.forEach(f -> known.put(f.key(), f));
        for (String key : data.keySet()) {
            if (!known.containsKey(key)) {
                errors.add(new FieldError(prefix + key, "unknown_field"));
            }
        }
        Map<String, Object> effective = withFormValues(fields, data);
        for (FieldDef f : fields) {
            String path = prefix + f.key();
            boolean visible = f.visibleIf() == null || holds(f.visibleIf(), effective);
            Object raw = effective.get(f.key());
            boolean empty = isEmpty(raw);
            boolean required = visible && (f.required() || (f.requiredIf() != null && holds(f.requiredIf(), effective)));
            if (empty) {
                if (required) {
                    errors.add(new FieldError(path, "required"));
                }
                continue;
            }
            if (!visible) {
                continue; // values of hidden branches are dropped, not stored
            }
            Object normalized = normalize(f, raw, path, errors);
            if (normalized == null) {
                continue;
            }
            if (f.fixedValue() != null && raw != f.fixedValue()) {
                Object fixed = normalize(f, f.fixedValue(), path, new ArrayList<>());
                if (!sameValue(normalized, fixed)) {
                    errors.add(new FieldError(path, "fixed_value_mismatch"));
                    continue;
                }
            }
            out.put(f.key(), normalized);
        }
        return out;
    }

    /**
     * The submitted values plus what the form supplies itself: {@code fixedValue} and {@code default} fill a
     * field that was left empty, provided the field is visible (conditions see the filled values of earlier
     * fields, so a fixed {@code publication_type} can drive {@code visibleIf} of later fields).
     */
    private static Map<String, Object> withFormValues(List<FieldDef> fields, Map<String, Object> data) {
        if (fields.stream().noneMatch(f -> f.fixedValue() != null || f.defaultValue() != null)) {
            return data;
        }
        Map<String, Object> effective = new LinkedHashMap<>(data);
        for (FieldDef f : fields) {
            Object supplied = f.fixedValue() != null ? f.fixedValue() : f.defaultValue();
            if (supplied != null && isEmpty(effective.get(f.key()))
                    && (f.visibleIf() == null || holds(f.visibleIf(), effective))) {
                effective.put(f.key(), supplied);
            }
        }
        return effective;
    }

    /** Normalised equality; multi-value fields compare as sets (order of chosen codes is not significant). */
    static boolean sameValue(Object a, Object b) {
        if (a instanceof Collection<?> ca && b instanceof Collection<?> cb) {
            return new java.util.HashSet<>(ca).equals(new java.util.HashSet<>(cb));
        }
        if (a instanceof Number na && b instanceof Number nb) {
            return new BigDecimal(na.toString()).compareTo(new BigDecimal(nb.toString())) == 0;
        }
        return Objects.equals(a, b);
    }

    /**
     * Definition-time check of a form-supplied value ({@code default} / {@code fixedValue}): it must be a valid,
     * non-empty value of the field (type rules, reference list, {@code allowedCodes}, min/max, pattern …).
     */
    List<FieldError> checkValue(FieldDef f, Object value, String path) {
        List<FieldError> errors = new ArrayList<>();
        if (isEmpty(value)) {
            errors.add(new FieldError(path, "empty_value"));
            return errors;
        }
        normalize(f, value, path, errors);
        return errors;
    }

    @SuppressWarnings("unchecked")
    private Object normalize(FieldDef f, Object raw, String path, List<FieldError> errors) {
        try {
            return switch (f.type()) {
                case TEXT, TEXTAREA -> text(f, raw, path, errors);
                case LOCALIZED_TEXT -> localized(f, raw, path, errors);
                case NUMBER -> number(f, raw, path, errors);
                case BOOLEAN -> raw instanceof Boolean b ? b : fail(path, "invalid_boolean", errors);
                case URL -> matches(raw, URL, path, "invalid_url", errors);
                case EMAIL -> matches(raw, EMAIL, path, "invalid_email", errors);
                case DATE -> date(f, raw, path, errors);
                case YEAR -> year(f, raw, path, errors);
                case ACADEMIC_YEAR -> academicYear(raw, path, errors);
                case DATE_RANGE -> dateRange(f, raw, path, errors);
                case MONEY -> money(f, raw, path, errors);
                case DOI -> Identifiers.normalizeDoi(String.valueOf(raw)).map(Object.class::cast)
                        .orElseGet(() -> fail(path, "invalid_doi", errors));
                case ISBN -> Identifiers.isValidIsbn(String.valueOf(raw)) ? Identifiers.normalizeIsbn(String.valueOf(raw))
                        : fail(path, "invalid_isbn", errors);
                case ISSN -> Identifiers.isValidIssn(String.valueOf(raw)) ? Identifiers.normalizeIssn(String.valueOf(raw))
                        : fail(path, "invalid_issn", errors);
                case ORCID -> {
                    String v = Identifiers.normalizeOrcid(String.valueOf(raw));
                    yield Identifiers.isValidOrcid(v) ? v : fail(path, "invalid_orcid", errors);
                }
                case REF -> ref(f, raw, path, errors);
                case TAGS -> tags(raw, path, errors);
                case SDG -> sdg(raw, path, errors);
                case CONTRIBUTORS -> contributors(raw, path, errors);
                case PERSON, UNIT, FILE -> uuidLike(raw, path, errors);
                case REPEATER -> repeater(f, raw, path, errors);
            };
        } catch (ClassCastException e) {
            return fail(path, "invalid_type", errors);
        }
    }

    // ------------------------------------------------------------------ type handlers

    private Object text(FieldDef f, Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof String s)) {
            return fail(path, "invalid_type", errors);
        }
        String v = s.strip();
        if (f.maxLength() != null && v.length() > f.maxLength()) {
            return fail(path, "too_long", errors);
        }
        if (f.pattern() != null && !Pattern.compile(f.pattern()).matcher(v).matches()) {
            return fail(path, "pattern_mismatch", errors);
        }
        return v;
    }

    /** {"lang": "tr", "tr": "...", "en": "..."}: original-language value required, translations optional. */
    @SuppressWarnings("unchecked")
    private Object localized(FieldDef f, Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof Map<?, ?> m)) {
            return fail(path, "invalid_type", errors);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Object lang = m.get("lang");
        for (Map.Entry<?, ?> e : m.entrySet()) {
            String k = String.valueOf(e.getKey());
            if (k.equals("lang") || k.equals("translationSource")) {
                continue;
            }
            if (!(e.getValue() instanceof String s) || s.isBlank()) {
                continue;
            }
            if (!k.matches("[a-z]{2,3}")) {
                return fail(path, "invalid_language", errors);
            }
            if (f.maxLength() != null && s.strip().length() > f.maxLength()) {
                return fail(path, "too_long", errors);
            }
            out.put(k, s.strip());
        }
        if (out.isEmpty()) {
            return fail(path, "required", errors);
        }
        String original = lang instanceof String l ? l : out.keySet().iterator().next();
        if (!out.containsKey(original)) {
            return fail(path, "original_language_missing", errors);
        }
        out.put("lang", original);
        if (m.get("translationSource") instanceof Map<?, ?> ts) {
            out.put("translationSource", ts); // per-locale provenance: author | source | machine
        }
        return out;
    }

    private Object number(FieldDef f, Object raw, String path, List<FieldError> errors) {
        BigDecimal v;
        try {
            v = new BigDecimal(String.valueOf(raw).strip());
        } catch (NumberFormatException e) {
            return fail(path, "invalid_number", errors);
        }
        if (f.min() != null && v.doubleValue() < f.min()) {
            return fail(path, "below_min", errors);
        }
        if (f.max() != null && v.doubleValue() > f.max()) {
            return fail(path, "above_max", errors);
        }
        return v.stripTrailingZeros().scale() <= 0 ? v.longValueExact() : v;
    }

    private Object matches(Object raw, Pattern p, String path, String code, List<FieldError> errors) {
        String v = String.valueOf(raw).strip();
        return p.matcher(v).matches() ? v : fail(path, code, errors);
    }

    private Object date(FieldDef f, Object raw, String path, List<FieldError> errors) {
        String v = String.valueOf(raw).strip();
        if (!DATE.matcher(v).matches()) {
            return fail(path, "invalid_date", errors);
        }
        if ("day".equals(f.precision()) && v.length() != 10 || "month".equals(f.precision()) && v.length() < 7) {
            return fail(path, "date_precision", errors);
        }
        if (v.length() == 10) {
            try {
                java.time.LocalDate.parse(v);
            } catch (java.time.DateTimeException e) {
                return fail(path, "invalid_date", errors);
            }
        }
        return v;
    }

    private Object year(FieldDef f, Object raw, String path, List<FieldError> errors) {
        String v = String.valueOf(raw).strip();
        if (!v.matches("\\d{4}")) {
            return fail(path, "invalid_year", errors);
        }
        int y = Integer.parseInt(v);
        int max = java.time.Year.now().getValue() + 5;
        if (y < 1800 || y > max) {
            return fail(path, "year_out_of_range", errors);
        }
        return y;
    }

    private Object academicYear(Object raw, String path, List<FieldError> errors) {
        var m = ACADEMIC_YEAR.matcher(String.valueOf(raw).strip());
        if (!m.matches() || Integer.parseInt(m.group(2)) != Integer.parseInt(m.group(1)) + 1) {
            return fail(path, "invalid_academic_year", errors);
        }
        return m.group();
    }

    private Object dateRange(FieldDef f, Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof Map<?, ?> m)) {
            return fail(path, "invalid_type", errors);
        }
        List<FieldError> local = new ArrayList<>();
        Object start = m.get("start") == null ? null : date(f, m.get("start"), path + ".start", local);
        Object end = m.get("end") == null ? null : date(f, m.get("end"), path + ".end", local);
        boolean ongoing = Boolean.TRUE.equals(m.get("ongoing"));
        if (start == null && local.isEmpty()) {
            local.add(new FieldError(path + ".start", "required"));
        }
        if (ongoing && !f.allowOngoing()) {
            local.add(new FieldError(path + ".ongoing", "ongoing_not_allowed"));
        }
        if (ongoing && end != null) {
            local.add(new FieldError(path + ".end", "end_with_ongoing"));
        }
        if (start instanceof String s && end instanceof String e && compareDates(e, s) < 0) {
            local.add(new FieldError(path + ".end", "end_before_start"));
        }
        if (!local.isEmpty()) {
            errors.addAll(local);
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("start", start);
        out.put("end", end);
        out.put("ongoing", ongoing);
        return out;
    }

    /** Compares partial ISO dates by their common prefix (2024 vs 2024-05 are comparable). */
    static int compareDates(String a, String b) {
        int n = Math.min(a.length(), b.length());
        return a.substring(0, n).compareTo(b.substring(0, n));
    }

    private Object money(FieldDef f, Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof Map<?, ?> m)) {
            return fail(path, "invalid_type", errors);
        }
        String currency = String.valueOf(m.get("currency")).strip().toUpperCase(java.util.Locale.ROOT);
        try {
            Currency.getInstance(currency);
        } catch (IllegalArgumentException e) {
            return fail(path + ".currency", "invalid_currency", errors);
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(String.valueOf(m.get("amount")).strip());
        } catch (NumberFormatException e) {
            return fail(path + ".amount", "invalid_number", errors);
        }
        if (amount.signum() < 0) {
            return fail(path + ".amount", "below_min", errors);
        }
        return Map.of("amount", amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(), "currency", currency);
    }

    private Object ref(FieldDef f, Object raw, String path, List<FieldError> errors) {
        if (f.multiple()) {
            if (!(raw instanceof Collection<?> c)) {
                return fail(path, "invalid_type", errors);
            }
            List<String> out = new ArrayList<>();
            for (Object o : c) {
                String code = String.valueOf(o);
                if (!reference.exists(f.list(), code)) {
                    return fail(path, "unknown_reference", errors);
                }
                if (!allowed(f, code)) {
                    return fail(path, "code_not_allowed", errors);
                }
                if (!out.contains(code)) {
                    out.add(code);
                }
            }
            return out;
        }
        String code = String.valueOf(raw);
        if (!reference.exists(f.list(), code)) {
            return fail(path, "unknown_reference", errors);
        }
        return allowed(f, code) ? code : fail(path, "code_not_allowed", errors);
    }

    /** {@code allowedCodes} narrows a reference field to a subset of its list (null = whole list). */
    private static boolean allowed(FieldDef f, String code) {
        return f.allowedCodes() == null || f.allowedCodes().contains(code);
    }

    private Object tags(Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof Collection<?> c)) {
            return fail(path, "invalid_type", errors);
        }
        List<String> out = new ArrayList<>();
        for (Object o : c) {
            String t = String.valueOf(o).strip();
            if (!t.isEmpty() && t.length() <= 200 && out.stream().noneMatch(x -> x.equalsIgnoreCase(t))) {
                out.add(t);
            }
        }
        return out;
    }

    private Object sdg(Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof Collection<?> c)) {
            return fail(path, "invalid_type", errors);
        }
        List<Integer> out = new ArrayList<>();
        for (Object o : c) {
            int n;
            try {
                n = Integer.parseInt(String.valueOf(o));
            } catch (NumberFormatException e) {
                return fail(path, "invalid_sdg", errors);
            }
            if (n < 1 || n > 17) {
                return fail(path, "invalid_sdg", errors);
            }
            if (!out.contains(n)) {
                out.add(n);
            }
        }
        out.sort(Integer::compare);
        return out;
    }

    /** [{name, personId?, orcid?, role?}] — order is the list order; at least one named contributor. */
    private Object contributors(Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return fail(path, "required", errors);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> m) || !(m.get("name") instanceof String n) || n.isBlank()) {
                return fail(path + "[" + i + "].name", "required", errors);
            }
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("name", n.strip());
            if (m.get("personId") != null) {
                c.put("personId", String.valueOf(m.get("personId")));
            }
            if (m.get("orcid") instanceof String o && !o.isBlank()) {
                String v = Identifiers.normalizeOrcid(o);
                if (!Identifiers.isValidOrcid(v)) {
                    return fail(path + "[" + i + "].orcid", "invalid_orcid", errors);
                }
                c.put("orcid", v);
            }
            if (m.get("role") instanceof String r) {
                c.put("role", r);
            }
            if (Boolean.TRUE.equals(m.get("corresponding"))) {
                c.put("corresponding", true);
            }
            c.put("order", i + 1);
            out.add(c);
        }
        return out;
    }

    private Object uuidLike(Object raw, String path, List<FieldError> errors) {
        String v = String.valueOf(raw);
        return v.matches("[0-9a-fA-F-]{36}") ? v : fail(path, "invalid_reference", errors);
    }

    @SuppressWarnings("unchecked")
    private Object repeater(FieldDef f, Object raw, String path, List<FieldError> errors) {
        if (!(raw instanceof List<?> list)) {
            return fail(path, "invalid_type", errors);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> m)) {
                return fail(path + "[" + i + "]", "invalid_type", errors);
            }
            out.add(validateLevel(f.fields(), (Map<String, Object>) m, path + "[" + i + "].", errors));
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    static boolean holds(Condition c, Map<String, Object> data) {
        Object v = data.get(c.field());
        if (c.values() == null || c.values().isEmpty()) {
            return !isEmpty(v);
        }
        if (v instanceof Collection<?> col) {
            return col.stream().anyMatch(x -> c.values().stream().anyMatch(y -> Objects.equals(String.valueOf(x), String.valueOf(y))));
        }
        return c.values().stream().anyMatch(y -> Objects.equals(String.valueOf(v), String.valueOf(y)));
    }

    static boolean isEmpty(Object v) {
        return v == null || (v instanceof String s && s.isBlank()) || (v instanceof Collection<?> c && c.isEmpty())
                || (v instanceof Map<?, ?> m && m.isEmpty());
    }

    private static Object fail(String path, String code, List<FieldError> errors) {
        errors.add(new FieldError(path, code));
        return null;
    }

    @SuppressWarnings("unused")
    private static boolean supportedUiLocale(String l) {
        return Locales.isSupported(l);
    }
}
