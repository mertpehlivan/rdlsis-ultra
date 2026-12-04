package net.rdlultra.records.internal;

import net.rdlultra.records.CoreKind;
import net.rdlultra.records.FieldType;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.reference.ReferenceData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static net.rdlultra.records.internal.DataValidatorTest.L;
import static org.assertj.core.api.Assertions.assertThat;

/** Definition-time rules for allowedCodes / default / fixedValue (docs/spec/katalog.md §6). */
class SchemaValidatorTest {

    static final List<String> ROLES = List.of("core:member", "core:chair", "core:speaker");

    static final ReferenceData REF = new ReferenceData() {
        @Override
        public Optional<Item> item(String listCode, String code) {
            return ROLES.contains(code) ? Optional.of(new Item(listCode, code, null, 0, true, null, L, Map.of()))
                    : Optional.empty();
        }

        @Override
        public List<Item> items(String listCode) {
            return ROLES.stream().map(c -> item(listCode, c).orElseThrow()).toList();
        }

        @Override
        public void requireActive(String listCode, String code) {
        }
    };

    static FieldDef field(String key, FieldType type, String list, boolean required, boolean hidden, List<String> allowed,
                          Object def, Object fixed) {
        return new FieldDef(key, type, L, null, required, null, null, null, list, false, null, false, null, 10.0,
                null, null, hidden, null, allowed, def, fixed);
    }

    /** Errors of the given extra fields (the starter core fields of ACTIVITY make the rest of the schema valid). */
    List<String> errors(FieldDef... fields) {
        List<FieldDef> all = new ArrayList<>(CoreLabels.starterFields(CoreKind.ACTIVITY));
        all.addAll(List.of(fields));
        return new SchemaValidator(REF).validate(new FormSchema(all, List.of()), CoreKind.ACTIVITY, List.of("tr"))
                .stream().filter(e -> e.path().startsWith("x_")).map(e -> e.path() + ":" + e.code()).toList();
    }

    @Test
    void validDefinitionsPass() {
        assertThat(errors(field("x_role", FieldType.REF, "role", false, false, List.of("core:chair", "core:member"),
                "core:member", null))).isEmpty();
        assertThat(errors(field("x_fixed", FieldType.REF, "role", true, true, null, null, "core:speaker"))).isEmpty();
        assertThat(errors(field("x_text", FieldType.TEXT, null, true, true, null, "—", null))).isEmpty();
    }

    @Test
    void allowedCodesRules() {
        assertThat(errors(field("x_text", FieldType.TEXT, null, false, false, List.of("a"), null, null)))
                .containsExactly("x_text.allowedCodes:allowed_codes_not_ref");
        assertThat(errors(field("x_role", FieldType.REF, "role", false, false, List.of(), null, null)))
                .containsExactly("x_role.allowedCodes:allowed_codes_empty");
        assertThat(errors(field("x_role", FieldType.REF, "role", false, false,
                List.of("core:chair", "core:nope", "core:chair"), null, null)))
                .containsExactly("x_role.allowedCodes[1]:unknown_allowed_code",
                        "x_role.allowedCodes[2]:duplicate_allowed_code");
    }

    @Test
    void formValuesMustBeValidValuesOfTheField() {
        assertThat(errors(field("x_role", FieldType.REF, "role", false, false, List.of("core:chair"), "core:member", null)))
                .containsExactly("x_role.default:code_not_allowed");
        assertThat(errors(field("x_role", FieldType.REF, "role", false, false, null, null, "Üye")))
                .containsExactly("x_role.fixedValue:unknown_reference");
        assertThat(errors(field("x_n", FieldType.NUMBER, null, false, false, null, 11, null)))
                .containsExactly("x_n.default:above_max");
        assertThat(errors(field("x_role", FieldType.REF, "role", false, false, null, "core:chair", "core:chair")))
                .containsExactly("x_role:default_and_fixed");
        assertThat(errors(field("x_who", FieldType.CONTRIBUTORS, null, false, false, null,
                List.of(Map.of("name", "A")), null))).containsExactly("x_who:form_value_not_supported");
        assertThat(errors(field("x_text", FieldType.TEXT, null, false, false, null, " ", null)))
                .containsExactly("x_text.default:empty_value");
        // hidden + required is fine when the form supplies the value, an error otherwise
        assertThat(errors(field("x_text", FieldType.TEXT, null, true, true, null, null, null)))
                .containsExactly("x_text:hidden_required");
    }
}
