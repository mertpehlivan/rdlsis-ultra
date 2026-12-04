package net.rdlultra.records;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.rdlultra.shared.domain.LocalizedText;

import java.util.List;
import java.util.Map;

/**
 * Versioned form definition content.
 *
 * @param fields   ordered field definitions
 * @param sections UI grouping: section key → label + field keys (fields not listed go to "main")
 */
public record FormSchema(List<FieldDef> fields, List<Section> sections) {

    public FormSchema {
        fields = fields == null ? List.of() : List.copyOf(fields);
        sections = sections == null ? List.of() : List.copyOf(sections);
    }

    public record Section(String key, LocalizedText label, List<String> fields) {
    }

    /**
     * One field. {@code core} binds the field to a locked core column of the record type's {@link CoreKind};
     * when null the value is stored in the validated {@code extra} document.
     *
     * @param allowedCodes REF only: the field offers (and the server accepts) only these codes of {@code list};
     *                     null = the whole list (docs/spec/katalog.md §6)
     * @param defaultValue JSON {@code "default"}: applied by the server when the visible field is left empty
     * @param fixedValue   the field always holds this value: hidden in the UI, filled by the server when absent,
     *                     a different submitted value is rejected ({@code fixed_value_mismatch})
     */
    public record FieldDef(String key, FieldType type, LocalizedText label, LocalizedText help, boolean required,
                           Condition requiredIf, Condition visibleIf, String core, String list, boolean multiple,
                           String precision, boolean allowOngoing, Double min, Double max, Integer maxLength,
                           String pattern, boolean hidden, List<FieldDef> fields, List<String> allowedCodes,
                           @JsonProperty("default") Object defaultValue, Object fixedValue) {

        public FieldDef {
            fields = fields == null ? List.of() : List.copyOf(fields);
            allowedCodes = allowedCodes == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(allowedCodes));
        }

        /** Pre-T5 shape (no allowedCodes / default / fixedValue). */
        public FieldDef(String key, FieldType type, LocalizedText label, LocalizedText help, boolean required,
                        Condition requiredIf, Condition visibleIf, String core, String list, boolean multiple,
                        String precision, boolean allowOngoing, Double min, Double max, Integer maxLength,
                        String pattern, boolean hidden, List<FieldDef> fields) {
            this(key, type, label, help, required, requiredIf, visibleIf, core, list, multiple, precision,
                    allowOngoing, min, max, maxLength, pattern, hidden, fields, null, null, null);
        }
    }

    /** Simple condition: field equals one of the values (or is filled when {@code values} empty). */
    public record Condition(String field, List<Object> values) {
    }

    public Map<String, FieldDef> byKey() {
        Map<String, FieldDef> m = new java.util.LinkedHashMap<>();
        fields.forEach(f -> m.put(f.key(), f));
        return m;
    }
}
