package net.rdlultra.reference.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.reference.ReferenceData.Item;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.domain.LocalizedText;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
class ReferenceController {

    private final ReferenceService service;
    private final InstitutionInfo institution;

    ReferenceController(ReferenceService service, InstitutionInfo institution) {
        this.service = service;
        this.institution = institution;
    }

    record ListView(String code, long version, LocalizedText name, LocalizedText description, boolean hierarchical,
                    boolean systemList) {
    }

    record ListInput(@NotBlank @Pattern(regexp = "[a-z][a-z0-9_]{1,63}") String code, @NotNull LocalizedText name,
                     LocalizedText description, boolean hierarchical) {
    }

    record ItemInput(@NotBlank @Pattern(regexp = "(core|tr|az|inst):[a-z0-9_.-]{1,100}|[A-Za-z0-9_]{1,64}") String code,
                     String parentCode, int sortOrder, boolean active, @Pattern(regexp = "TR|AZ") String region,
                     @NotNull LocalizedText labels, Map<String, Object> meta) {
    }

    /**
     * Lightweight option list for selects; any authenticated user. {@code meta} carries only whitelisted, non-sensitive
     * item flags the client filters on (e.g. {@code open} for open-access statuses, {@code journal} for publication
     * types); integration mappings ({@code maw}), notes and anything else stay on the admin endpoint.
     */
    record Option(String code, String label, String parentCode, Map<String, Object> meta) {
    }

    /** Item meta keys exposed on {@code /api/v1/ref/{list}}. */
    static final java.util.Set<String> PUBLIC_META = java.util.Set.of("open", "tier", "coar", "journal", "academic", "abbr",
            "wosCore", "international", "main", "class", "group", "scholarship", "certificate", "software", "uidr",
            "doctoral", "doctoralEquivalent", "higherDoctorate", "country", "pattern", "url");

    static Map<String, Object> publicMeta(Map<String, Object> meta) {
        if (meta == null || meta.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> out = new java.util.TreeMap<>();
        meta.forEach((k, v) -> {
            if (v != null && PUBLIC_META.contains(k)) {
                out.put(k, v);
            }
        });
        return out;
    }

    @GetMapping("/api/v1/ref/{list}")
    ResponseEntity<List<Option>> options(@PathVariable String list, @RequestParam(defaultValue = "tr") String locale,
                                         @RequestParam(required = false) String q) {
        List<String> fallback = institution.current().map(InstitutionInfo.Institution::fallbackChain)
                .orElse(Locales.DEFAULT_FALLBACK);
        String needle = q == null ? null : q.toLowerCase(Locale.ROOT);
        List<Option> out = service.items(list).stream()
                .map(i -> new Option(i.code(), i.labels().resolve(locale, fallback), i.parentCode(), publicMeta(i.meta())))
                .filter(o -> needle == null || o.label().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate()).body(out);
    }

    @GetMapping("/api/v1/admin/reference")
    @PreAuthorize("hasPermission('institution', 'reference.manage')")
    List<ListView> lists() {
        return service.lists().stream().map(l -> new ListView(l.getCode(), l.getVersion(), l.getName(),
                l.getDescription(), l.isHierarchical(), l.isSystemList())).toList();
    }

    @PostMapping("/api/v1/admin/reference")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission('institution', 'reference.manage')")
    void createList(@Valid @RequestBody ListInput in) {
        service.createList(in.code(), in.name(), in.description(), in.hierarchical());
    }

    /** Full items including inactive ones and meta, for the editor. */
    @GetMapping("/api/v1/admin/reference/{list}/items")
    @PreAuthorize("hasPermission('institution', 'reference.manage')")
    List<Item> items(@PathVariable String list) {
        return service.all(list);
    }

    @PutMapping("/api/v1/admin/reference/{list}/items")
    @PreAuthorize("hasPermission('institution', 'reference.manage')")
    Item upsert(@PathVariable String list, @Valid @RequestBody ItemInput in) {
        List<String> required = institution.current().map(InstitutionInfo.Institution::requiredLocales)
                .orElse(List.of(Locales.TR));
        return service.upsertItem(list, in.code(), in.parentCode(), in.sortOrder(), in.active(), in.region(),
                in.labels(), in.meta(), required);
    }

    @PostMapping("/api/v1/admin/reference/{list}/items/{code}/deactivate")
    @PreAuthorize("hasPermission('institution', 'reference.manage')")
    void deactivate(@PathVariable String list, @PathVariable String code) {
        service.deactivate(list, code);
    }
}
