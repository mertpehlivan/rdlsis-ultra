package net.rdlultra.records.internal;

import net.rdlultra.records.FieldType;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.FormSchema.Condition;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.records.RecordForms.FieldError;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.domain.LocalizedText;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class DataValidatorTest {

    static final LocalizedText L = LocalizedText.of("x", "x", "x");

    static FieldDef f(String key, FieldType type) {
        return new FieldDef(key, type, L, null, false, null, null, null, null, false, null, true, null, null, null,
                null, false, null);
    }

    static FieldDef required(String key, FieldType type) {
        return new FieldDef(key, type, L, null, true, null, null, null, null, false, null, true, null, null, null,
                null, false, null);
    }

    static final ReferenceData REF = new ReferenceData() {
        @Override
        public Optional<Item> item(String listCode, String code) {
            return "role".equals(listCode) && List.of("core:member", "core:chair").contains(code)
                    ? Optional.of(new Item(listCode, code, null, 0, true, null, L, Map.of())) : Optional.empty();
        }

        @Override
        public List<Item> items(String listCode) {
            return List.of();
        }

        @Override
        public void requireActive(String listCode, String code) {
        }
    };

    DataValidator.Outcome run(List<FieldDef> fields, Map<String, Object> data) {
        return new DataValidator(REF).validate(new FormSchema(fields, List.of()), data);
    }

    static List<String> codes(DataValidator.Outcome o) {
        return o.errors().stream().map(e -> e.path() + ":" + e.code()).toList();
    }

    @Test
    void requiredAndUnknownFields() {
        var o = run(List.of(required("title", FieldType.TEXT)), Map.of("bogus", "x"));
        assertThat(codes(o)).containsExactlyInAnyOrder("bogus:unknown_field", "title:required");
    }

    @Test
    void normalisesIdentifiersAndMoney() {
        var o = run(List.of(f("doi", FieldType.DOI), f("budget", FieldType.MONEY), f("isbn", FieldType.ISBN)),
                Map.of("doi", "https://doi.org/10.1000/XYZ123", "budget", Map.of("amount", "1500000", "currency", "try"),
                        "isbn", "978-3-16-148410-0"));
        assertThat(o.errors()).isEmpty();
        assertThat(o.normalized().get("doi")).isEqualTo("10.1000/xyz123");
        assertThat(o.normalized().get("budget")).isEqualTo(Map.of("amount", "1500000.00", "currency", "TRY"));
        assertThat(o.normalized().get("isbn")).isEqualTo("9783161484100");
    }

    @Test
    void rejectsInvalidIdentifiersAndCurrency() {
        var o = run(List.of(f("doi", FieldType.DOI), f("budget", FieldType.MONEY), f("issn", FieldType.ISSN)),
                Map.of("doi", "not-a-doi", "budget", Map.of("amount", "10", "currency", "XXZ"), "issn", "1234-5678"));
        assertThat(codes(o)).contains("doi:invalid_doi", "budget.currency:invalid_currency", "issn:invalid_issn");
    }

    @Test
    void dateRangeRules() {
        var o = run(List.of(f("period", FieldType.DATE_RANGE)),
                Map.of("period", Map.of("start", "2024-05-01", "end", "2023-01-01")));
        assertThat(codes(o)).contains("period.end:end_before_start");
        var ok = run(List.of(f("period", FieldType.DATE_RANGE)), Map.of("period", Map.of("start", "2024", "ongoing", true)));
        assertThat(ok.errors()).isEmpty();
        Map<String, Object> bad = new HashMap<>();
        bad.put("period", Map.of("start", "2024-02-30"));
        assertThat(codes(run(List.of(f("period", FieldType.DATE_RANGE)), bad))).contains("period.start:invalid_date");
    }

    @Test
    void localizedTextKeepsOriginalLanguage() {
        var o = run(List.of(f("title", FieldType.LOCALIZED_TEXT)),
                Map.of("title", Map.of("lang", "az", "az", "  Elmi tədqiqat  ", "en", "Research")));
        assertThat(o.errors()).isEmpty();
        assertThat(o.normalized().get("title")).isEqualTo(Map.of("az", "Elmi tədqiqat", "en", "Research", "lang", "az"));
        var missing = run(List.of(f("title", FieldType.LOCALIZED_TEXT)), Map.of("title", Map.of("lang", "tr", "en", "X")));
        assertThat(codes(missing)).contains("title:original_language_missing");
    }

    @Test
    void referenceCodesAreValidated() {
        FieldDef role = new FieldDef("role", FieldType.REF, L, null, false, null, null, null, "role", false, null,
                false, null, null, null, null, false, null);
        assertThat(run(List.of(role), Map.of("role", "core:member")).errors()).isEmpty();
        assertThat(codes(run(List.of(role), Map.of("role", "Üye")))).contains("role:unknown_reference");
    }

    @Test
    void conditionalVisibilityAndRequirement() {
        FieldDef kind = f("kind", FieldType.TEXT);
        FieldDef detail = new FieldDef("detail", FieldType.TEXT, L, null, false,
                new Condition("kind", List.of("other")), new Condition("kind", List.of("other")), null, null, false,
                null, false, null, null, null, null, false, null);
        assertThat(codes(run(List.of(kind, detail), Map.of("kind", "other")))).contains("detail:required");
        var hidden = run(List.of(kind, detail), Map.of("kind", "journal", "detail", "dropped"));
        assertThat(hidden.errors()).isEmpty();
        assertThat(hidden.normalized()).doesNotContainKey("detail");
    }

    @Test
    void repeaterAndContributors() {
        FieldDef rep = new FieldDef("members", FieldType.REPEATER, L, null, false, null, null, null, null, false,
                null, false, null, null, null, null, false, List.of(required("name", FieldType.TEXT)));
        var o = run(List.of(rep, f("authors", FieldType.CONTRIBUTORS)), Map.of(
                "members", List.of(Map.of("name", "A"), Map.of()),
                "authors", List.of(Map.of("name", "Yılmaz, A.", "orcid", "0000-0002-1825-0097"), Map.of("name", "Doe, J."))));
        assertThat(codes(o)).containsExactly("members[1].name:required");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> authors = (List<Map<String, Object>>) o.normalized().get("authors");
        assertThat(authors.get(1).get("order")).isEqualTo(2);
    }

    @Test
    void numbersAndYears() {
        FieldDef hours = new FieldDef("hours", FieldType.NUMBER, L, null, false, null, null, null, null, false, null,
                false, 0.0, 40.0, null, null, false, null);
        assertThat(codes(run(List.of(hours), Map.of("hours", "41")))).contains("hours:above_max");
        assertThat(run(List.of(hours), Map.of("hours", 4)).normalized().get("hours")).isEqualTo(4L);
        assertThat(codes(run(List.of(f("y", FieldType.YEAR)), Map.of("y", "1650")))).contains("y:year_out_of_range");
        assertThat(codes(run(List.of(f("ay", FieldType.ACADEMIC_YEAR)), Map.of("ay", "2024-2026")))).contains("ay:invalid_academic_year");
    }

    @Test
    void transformsCompileAndDetectGaps() {
        var publish = new FormSchema(List.of(required("title", FieldType.TEXT), f("old", FieldType.TEXT)), List.of());
        var draft = new FormSchema(List.of(required("title", FieldType.TEXT), f("renamed", FieldType.TEXT),
                required("call", FieldType.TEXT)), List.of());
        List<FieldError> gaps = Transforms.uncovered(publish, draft, List.of());
        assertThat(gaps).extracting(FieldError::code).contains("removed_without_transform", "new_required_without_default");
        var ops = List.of(new Transforms.Op("rename", "old", "renamed", null, null, null),
                new Transforms.Op("default", null, null, "call", null, "—"));
        assertThat(Transforms.uncovered(publish, draft, ops)).isEmpty();
        assertThat(Transforms.compile(ops).apply(Map.of("old", "v"))).isEqualTo(Map.of("renamed", "v", "call", "—"));
    }

    // ------------------------------------------------------------------ T5: allowedCodes, default, fixedValue

    static FieldDef ref(String key, boolean multiple, List<String> allowed, Object def, Object fixed) {
        return new FieldDef(key, FieldType.REF, L, null, false, null, null, null, "role", multiple, null, false, null,
                null, null, null, false, null, allowed, def, fixed);
    }

    @Test
    void allowedCodesNarrowTheList() {
        FieldDef role = ref("role", false, List.of("core:chair"), null, null);
        assertThat(run(List.of(role), Map.of("role", "core:chair")).errors()).isEmpty();
        assertThat(codes(run(List.of(role), Map.of("role", "core:member")))).containsExactly("role:code_not_allowed");
        assertThat(codes(run(List.of(role), Map.of("role", "core:bogus")))).containsExactly("role:unknown_reference");
        FieldDef roles = ref("roles", true, List.of("core:chair"), null, null);
        assertThat(codes(run(List.of(roles), Map.of("roles", List.of("core:chair", "core:member")))))
                .containsExactly("roles:code_not_allowed");
    }

    @Test
    void defaultFillsOnlyEmptyVisibleFields() {
        FieldDef role = ref("role", false, null, "core:member", null);
        var filled = run(List.of(role), Map.of());
        assertThat(filled.errors()).isEmpty();
        assertThat(filled.normalized()).containsEntry("role", "core:member");
        assertThat(run(List.of(role), Map.of("role", "core:chair")).normalized()).containsEntry("role", "core:chair");
        // a required field with a default is satisfied by it
        FieldDef title = new FieldDef("title", FieldType.TEXT, L, null, true, null, null, null, null, false, null,
                false, null, null, null, null, false, null, null, "Untitled", null);
        assertThat(run(List.of(title), Map.of()).normalized()).containsEntry("title", "Untitled");
        // invisible branch: no default
        FieldDef kind = f("kind", FieldType.TEXT);
        FieldDef detail = new FieldDef("detail", FieldType.TEXT, L, null, false, null,
                new Condition("kind", List.of("other")), null, null, false, null, false, null, null, null, null,
                false, null, null, "n/a", null);
        assertThat(run(List.of(kind, detail), Map.of("kind", "journal")).normalized()).doesNotContainKey("detail");
        assertThat(run(List.of(kind, detail), Map.of("kind", "other")).normalized()).containsEntry("detail", "n/a");
    }

    @Test
    void fixedValueIsEnforcedAndDrivesConditions() {
        FieldDef role = ref("role", false, null, null, "core:chair");
        FieldDef note = new FieldDef("note", FieldType.TEXT, L, null, false, new Condition("role", List.of("core:chair")),
                null, null, null, false, null, false, null, null, null, null, false, null);
        var absent = run(List.of(role, note), Map.of());
        assertThat(codes(absent)).containsExactly("note:required");
        assertThat(absent.normalized()).containsEntry("role", "core:chair");
        assertThat(run(List.of(role), Map.of("role", "core:chair")).errors()).isEmpty();
        assertThat(codes(run(List.of(role), Map.of("role", "core:member")))).containsExactly("role:fixed_value_mismatch");
        // numbers compare by value, multi-value codes as sets
        FieldDef hours = new FieldDef("hours", FieldType.NUMBER, L, null, false, null, null, null, null, false, null,
                false, null, null, null, null, false, null, null, null, 2);
        assertThat(run(List.of(hours), Map.of("hours", "2.0")).errors()).isEmpty();
        assertThat(codes(run(List.of(hours), Map.of("hours", 3)))).containsExactly("hours:fixed_value_mismatch");
        FieldDef roles = ref("roles", true, null, null, List.of("core:chair", "core:member"));
        assertThat(run(List.of(roles), Map.of("roles", List.of("core:member", "core:chair"))).errors()).isEmpty();
    }

    @Test
    void formValuesApplyInsideRepeaterRows() {
        FieldDef rep = new FieldDef("members", FieldType.REPEATER, L, null, false, null, null, null, null, false,
                null, false, null, null, null, null, false, List.of(required("name", FieldType.TEXT),
                ref("role", false, List.of("core:member"), "core:member", null)));
        var o = run(List.of(rep), Map.of("members", List.of(Map.of("name", "A"), Map.of("name", "B", "role", "core:chair"))));
        assertThat(codes(o)).containsExactly("members[1].role:code_not_allowed");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) o.normalized().get("members");
        assertThat(rows.getFirst()).containsEntry("role", "core:member");
    }

    @Test
    void addingAFixedValueToAPublishedFieldNeedsAMap() {
        var publish = new FormSchema(List.of(ref("role", false, null, null, null)), List.of());
        var draft = new FormSchema(List.of(ref("role", false, null, null, "core:chair")), List.of());
        assertThat(Transforms.uncovered(publish, draft, List.of())).extracting(FieldError::code)
                .containsExactly("fixed_value_without_map");
        var map = List.of(new Transforms.Op("map", null, null, "role", Map.of("core:member", "core:chair"), null));
        assertThat(Transforms.uncovered(publish, draft, map)).isEmpty();
        // a new required field that the form fills itself needs no default transform
        FieldDef call = new FieldDef("call", FieldType.TEXT, L, null, true, null, null, null, null, false, null,
                false, null, null, null, null, false, null, null, "—", null);
        assertThat(Transforms.uncovered(publish, new FormSchema(List.of(ref("role", false, null, null, null), call),
                List.of()), List.of())).isEmpty();
    }
}
