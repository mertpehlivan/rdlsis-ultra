package net.rdlultra.records.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import net.rdlultra.records.CoreKind;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.RecordForms;
import net.rdlultra.shared.domain.LocalizedText;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
class FormControllers {

    private final FormService forms;
    private final FormPackService packs;
    private final CatalogInstaller catalog;
    private final net.rdlultra.reference.ReferenceData reference;

    /** Reference list carrying the record-type groups (catalog/reference/core/record_group.json). */
    static final String GROUP_LIST = "record_group";

    FormControllers(FormService forms, FormPackService packs, CatalogInstaller catalog,
                    net.rdlultra.reference.ReferenceData reference) {
        this.forms = forms;
        this.packs = packs;
        this.catalog = catalog;
        this.reference = reference;
    }

    /** Installs the shipped default catalogue for a region profile (insert-only, publishes through the gate). */
    @PostMapping("/api/v1/admin/forms/catalog/install")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    CatalogInstaller.InstallReport installCatalog(@RequestParam(defaultValue = "TR") String region)
            throws java.io.IOException {
        return catalog.install(region);
    }

    @GetMapping("/api/v1/admin/forms/catalog")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    List<CatalogInstaller.CatalogEntry> previewCatalog(@RequestParam(defaultValue = "TR") String region)
            throws java.io.IOException {
        return catalog.load(region);
    }

    // ---------------------------------------------------------------- read (any signed-in user)

    /**
     * @param groupName      label of {@code groupCode} from the {@code record_group} list (null when the group is not in it)
     * @param groupSortOrder order of the group ({@code meta.sortOrder}, else the item's sort order); null when unknown
     */
    record TypeView(String code, long version, CoreKind coreKind, String groupCode, LocalizedText name,
                    LocalizedText description, int sortOrder, boolean active, Map<String, Object> cardTemplate,
                    Integer publishedVersion, Map<String, Object> yoksisMapping, String region,
                    Map<String, Object> sourceMapping, LocalizedText groupName, Integer groupSortOrder) {
    }

    /** One record-type group for menus and filters (the web renders groups from this, not from hard-coded names). */
    record GroupView(String code, LocalizedText name, int sortOrder) {
    }

    @GetMapping("/api/v1/forms/types")
    List<TypeView> types() {
        Map<String, GroupView> groups = groupIndex();
        return forms.allTypes().stream().map(t -> view(t, groups)).toList();
    }

    /** Active record-type groups in display order ({@code record_group} reference list; admin-editable labels). */
    @GetMapping("/api/v1/forms/groups")
    List<GroupView> groups() {
        return groupIndex().values().stream()
                .sorted(java.util.Comparator.comparingInt(GroupView::sortOrder).thenComparing(GroupView::code)).toList();
    }

    private Map<String, GroupView> groupIndex() {
        Map<String, GroupView> out = new java.util.LinkedHashMap<>();
        for (var i : reference.items(GROUP_LIST)) {
            Object order = i.meta() == null ? null : i.meta().get("sortOrder");
            int sort = order instanceof Number n ? n.intValue() : i.sortOrder();
            out.put(i.code(), new GroupView(i.code(), i.labels(), sort));
        }
        return out;
    }

    @GetMapping("/api/v1/forms/{code}")
    RecordForms.PublishedForm published(@PathVariable String code) {
        return forms.published(code).orElseThrow(() -> new net.rdlultra.shared.domain.DomainException.NotFound(
                "PublishedForm", code));
    }

    /** Dry-run validation for form previews; nothing is stored. */
    @PostMapping("/api/v1/forms/{code}/validate")
    RecordForms.ValidationResult validate(@PathVariable String code, @RequestBody Map<String, Object> data) {
        return forms.validate(code, data);
    }

    // ---------------------------------------------------------------- admin

    record TypeInput(@NotBlank String groupCode, @NotNull LocalizedText name, LocalizedText description, int sortOrder,
                     Boolean active, Map<String, Object> cardTemplate, Map<String, Object> yoksisMapping,
                     @Pattern(regexp = "TR|AZ") String region, Map<String, Object> sourceMapping) {
        FormService.TypeData data() {
            return new FormService.TypeData(groupCode, name, description, sortOrder, !Boolean.FALSE.equals(active),
                    cardTemplate, yoksisMapping, region, sourceMapping);
        }
    }

    record CreateTypeRequest(@NotBlank @Pattern(regexp = "(core|tr|az|inst):[a-z0-9_]{2,80}") String code,
                             @NotNull CoreKind coreKind, @NotNull @Valid TypeInput type) {
    }

    record UpdateTypeRequest(@NotNull Long version, @NotNull @Valid TypeInput type) {
    }

    record DefinitionView(UUID id, long version, String recordTypeCode, int schemaVersion, String status,
                          FormSchema schema, List<Transforms.Op> transforms, String changeNote, Instant publishedAt,
                          UUID publishedBy) {
        static DefinitionView of(FormDefinition f) {
            return new DefinitionView(f.getId(), f.getVersion(), f.recordTypeCode, f.schemaVersion, f.status.name(),
                    f.schema(), f.ops(), f.changeNote, f.publishedAt, f.publishedBy);
        }
    }

    record DraftInput(@NotNull Long version, @NotNull FormSchema schema, List<Transforms.Op> transforms,
                      String changeNote) {
    }

    record ImportRequest(@NotNull FormPackService.Pack pack, Map<String, FormPackService.TypeDecision> types,
                         Map<String, FormPackService.ListDecision> lists) {
    }

    @PostMapping("/api/v1/admin/forms/types")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    TypeView createType(@Valid @RequestBody CreateTypeRequest in) {
        return view(forms.createType(in.code(), in.coreKind(), in.type().data()), groupIndex());
    }

    @PutMapping("/api/v1/admin/forms/types/{code}")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    TypeView updateType(@PathVariable String code, @Valid @RequestBody UpdateTypeRequest in) {
        return view(forms.updateType(code, in.version(), in.type().data()), groupIndex());
    }

    @GetMapping("/api/v1/admin/forms/{code}/versions")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    List<DefinitionView> versions(@PathVariable String code) {
        return forms.history(code).stream().map(DefinitionView::of).toList();
    }

    @GetMapping("/api/v1/admin/forms/{code}/draft")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    DefinitionView draft(@PathVariable String code) {
        return DefinitionView.of(forms.draft(code));
    }

    @PutMapping("/api/v1/admin/forms/{code}/draft")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    DefinitionView saveDraft(@PathVariable String code, @Valid @RequestBody DraftInput in) {
        return DefinitionView.of(forms.saveDraft(code, in.version(), in.schema(),
                in.transforms() == null ? List.of() : in.transforms(), in.changeNote()));
    }

    @PostMapping("/api/v1/admin/forms/{code}/draft/check")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    FormService.CheckResult check(@PathVariable String code) {
        return forms.check(code);
    }

    @PostMapping("/api/v1/admin/forms/{code}/publish")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    DefinitionView publish(@PathVariable String code) {
        return DefinitionView.of(forms.publish(code));
    }

    @PostMapping("/api/v1/admin/forms/{code}/rollback")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    DefinitionView rollback(@PathVariable String code, @RequestParam int toVersion) {
        return DefinitionView.of(forms.rollback(code, toVersion));
    }

    @GetMapping("/api/v1/admin/forms/export")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    FormPackService.Pack export(@RequestParam(required = false) List<String> types) {
        return packs.export(types);
    }

    @PostMapping("/api/v1/admin/forms/import/analyze")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    FormPackService.Analysis analyze(@RequestBody FormPackService.Pack pack) {
        return packs.analyze(pack);
    }

    @PostMapping("/api/v1/admin/forms/import/apply")
    @PreAuthorize("hasPermission('institution', 'forms.manage')")
    Map<String, Object> apply(@Valid @RequestBody ImportRequest in) {
        return packs.apply(in.pack(), in.types() == null ? Map.of() : in.types(),
                in.lists() == null ? Map.of() : in.lists());
    }

    @ExceptionHandler(FormService.PublishBlocked.class)
    ProblemDetail blocked(FormService.PublishBlocked e) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
        pd.setTitle("publish_blocked");
        pd.setProperty("code", "publish_blocked");
        pd.setProperty("schemaErrors", e.result.schemaErrors());
        pd.setProperty("compatibilityProblems", e.result.compatibilityProblems());
        return pd;
    }

    private TypeView view(RecordType t, Map<String, GroupView> groups) {
        Integer pub = forms.published(t.code).map(RecordForms.PublishedForm::schemaVersion).orElse(null);
        RecordForms.RecordTypeInfo info = t.toInfo();
        GroupView g = groups.get(t.groupCode);
        return new TypeView(t.code, t.getVersion(), t.coreKind, t.groupCode, t.name, t.description, t.sortOrder,
                t.active, t.cardTemplateMap(), pub, info.yoksisMapping(), info.region(), info.sourceMapping(),
                g == null ? null : g.name(), g == null ? null : g.sortOrder());
    }
}
