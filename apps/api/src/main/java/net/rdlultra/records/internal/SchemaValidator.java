package net.rdlultra.records.internal;

import net.rdlultra.records.CoreKind;
import net.rdlultra.records.FieldType;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.records.RecordForms.FieldError;
import net.rdlultra.reference.ReferenceData;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Definition-level checks run before a form version can be published (rdl-sis shipped duplicate
 * categories, unknown types and keys that silently dropped data).
 */
final class SchemaValidator {

    private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");

    private final ReferenceData reference;

    SchemaValidator(ReferenceData reference) {
        this.reference = reference;
    }

    List<FieldError> validate(FormSchema schema, CoreKind kind, List<String> requiredLocales) {
        List<FieldError> errors = new ArrayList<>();
        checkLevel(schema.fields(), "", kind, requiredLocales, errors, true);
        Set<String> keys = schema.byKey().keySet();
        // every core field of the kind must be present (it may be hidden, never removed)
        for (String core : kind.coreFields().keySet()) {
            boolean bound = schema.fields().stream().anyMatch(f -> core.equals(f.core()));
            if (!bound) {
                errors.add(new FieldError("core." + core, "core_field_missing"));
            }
        }
        Set<String> sectioned = new HashSet<>();
        for (FormSchema.Section s : schema.sections()) {
            if (s.label() == null || !s.label().hasAll(requiredLocales)) {
                errors.add(new FieldError("sections." + s.key(), "missing_required_translation"));
            }
            for (String k : s.fields()) {
                if (!keys.contains(k)) {
                    errors.add(new FieldError("sections." + s.key() + "." + k, "unknown_field"));
                }
                if (!sectioned.add(k)) {
                    errors.add(new FieldError("sections." + s.key() + "." + k, "field_in_two_sections"));
                }
            }
        }
        return errors;
    }

    private void checkLevel(List<FieldDef> fields, String prefix, CoreKind kind, List<String> requiredLocales,
                            List<FieldError> errors, boolean topLevel) {
        Set<String> seen = new HashSet<>();
        Set<String> boundCores = new HashSet<>();
        Map<String, FieldDef> local = new java.util.HashMap<>();
        fields.forEach(f -> local.put(f.key(), f));
        for (FieldDef f : fields) {
            String path = prefix + f.key();
            if (f.key() == null || !KEY.matcher(f.key()).matches()) {
                errors.add(new FieldError(path, "invalid_key"));
                continue;
            }
            if (!seen.add(f.key())) {
                errors.add(new FieldError(path, "duplicate_key"));
            }
            if (f.type() == null) {
                errors.add(new FieldError(path, "unknown_type"));
                continue;
            }
            if (f.label() == null || !f.label().hasAll(requiredLocales)) {
                errors.add(new FieldError(path + ".label", "missing_required_translation"));
            }
            if (f.help() != null && !f.help().isEmpty() && !f.help().hasAll(requiredLocales)) {
                errors.add(new FieldError(path + ".help", "missing_required_translation"));
            }
            if (f.core() != null) {
                if (!topLevel) {
                    errors.add(new FieldError(path, "core_not_allowed_in_repeater"));
                } else if (!kind.coreFields().containsKey(f.core())) {
                    errors.add(new FieldError(path, "unknown_core_field"));
                } else if (kind.coreFields().get(f.core()) != f.type()) {
                    errors.add(new FieldError(path, "core_type_locked"));
                } else if (!boundCores.add(f.core())) {
                    errors.add(new FieldError(path, "core_bound_twice"));
                }
            }
            if (f.type() == FieldType.REF) {
                if (f.list() == null || reference.items(f.list()).isEmpty()) {
                    errors.add(new FieldError(path + ".list", "unknown_reference_list"));
                }
            }
            if (f.type() == FieldType.REPEATER) {
                if (f.fields().isEmpty()) {
                    errors.add(new FieldError(path, "repeater_without_fields"));
                }
                checkLevel(f.fields(), path + ".", kind, requiredLocales, errors, false);
            }
            if (f.pattern() != null) {
                try {
                    Pattern.compile(f.pattern());
                } catch (PatternSyntaxException e) {
                    errors.add(new FieldError(path + ".pattern", "invalid_pattern"));
                }
            }
            if (f.min() != null && f.max() != null && f.min() > f.max()) {
                errors.add(new FieldError(path, "min_greater_than_max"));
            }
            for (FormSchema.Condition c : java.util.Arrays.asList(f.visibleIf(), f.requiredIf())) {
                if (c != null && (!local.containsKey(c.field()) || c.field().equals(f.key()))) {
                    errors.add(new FieldError(path, "invalid_condition"));
                }
            }
            if (f.hidden() && f.required() && f.defaultValue() == null && f.fixedValue() == null) {
                errors.add(new FieldError(path, "hidden_required"));
            }
            checkFormValues(f, path, errors);
        }
    }

    /** Types whose value is entered per record by nature (lists of people, nested rows, uploads). */
    private static final Set<FieldType> NO_FORM_VALUE = java.util.EnumSet.of(FieldType.REPEATER,
            FieldType.CONTRIBUTORS, FieldType.FILE);

    /** allowedCodes / default / fixedValue (docs/spec/katalog.md §6). */
    private void checkFormValues(FieldDef f, String path, List<FieldError> errors) {
        if (f.allowedCodes() != null) {
            if (f.type() != FieldType.REF) {
                errors.add(new FieldError(path + ".allowedCodes", "allowed_codes_not_ref"));
            } else if (f.allowedCodes().isEmpty()) {
                errors.add(new FieldError(path + ".allowedCodes", "allowed_codes_empty"));
            } else if (f.list() != null) {
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < f.allowedCodes().size(); i++) {
                    String code = f.allowedCodes().get(i);
                    if (code == null || !reference.exists(f.list(), code)) {
                        errors.add(new FieldError(path + ".allowedCodes[" + i + "]", "unknown_allowed_code"));
                    } else if (!seen.add(code)) {
                        errors.add(new FieldError(path + ".allowedCodes[" + i + "]", "duplicate_allowed_code"));
                    }
                }
            }
        }
        if (f.defaultValue() == null && f.fixedValue() == null) {
            return;
        }
        if (f.defaultValue() != null && f.fixedValue() != null) {
            errors.add(new FieldError(path, "default_and_fixed"));
            return;
        }
        if (NO_FORM_VALUE.contains(f.type())) {
            errors.add(new FieldError(path, "form_value_not_supported"));
            return;
        }
        boolean fixed = f.fixedValue() != null;
        errors.addAll(new DataValidator(reference).checkValue(f, fixed ? f.fixedValue() : f.defaultValue(),
                path + (fixed ? ".fixedValue" : ".default")));
    }
}
