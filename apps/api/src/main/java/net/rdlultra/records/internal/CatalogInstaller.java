package net.rdlultra.records.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.records.CoreKind;
import net.rdlultra.records.FormSchema;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Installs the default record-type catalogue shipped in {@code catalog/forms/{core,tr,az}/*.json}
 * (repository root, packaged on the classpath). Insert-only: existing types are never overwritten.
 * Each type is created, its draft replaced by the catalogue schema, then published through the
 * normal validation gate — a broken catalogue entry is reported, not silently skipped.
 */
@Service
class CatalogInstaller implements net.rdlultra.records.CatalogSetup {

    record CatalogEntry(String code, CoreKind coreKind, String groupCode, LocalizedText name,
                        LocalizedText description, int sortOrder, String region, Map<String, Object> cardTemplate,
                        Map<String, Object> yoksisMapping, FormSchema schema, Map<String, Object> sourceMapping) {
    }

    record InstallReport(List<String> installed, List<String> skipped, Map<String, Object> failures,
                         List<String> referenceLists) {
    }

    /** catalog/reference/{core,tr,az}/*.json — lists needed by the catalogue forms. */
    record CatalogList(String code, LocalizedText name, boolean hierarchical, List<CatalogItem> items) {
    }

    record CatalogItem(String code, String parentCode, int sortOrder, String region, LocalizedText labels,
                       Map<String, Object> meta) {
    }

    private final FormService forms;
    private final net.rdlultra.reference.ReferenceAdmin referenceAdmin;
    private final net.rdlultra.reference.ReferenceData reference;
    private final AuditLog audit;

    CatalogInstaller(FormService forms, net.rdlultra.reference.ReferenceAdmin referenceAdmin,
                     net.rdlultra.reference.ReferenceData reference, AuditLog audit) {
        this.forms = forms;
        this.referenceAdmin = referenceAdmin;
        this.reference = reference;
        this.audit = audit;
    }

    List<CatalogList> loadLists(String region) throws IOException {
        var resolver = new PathMatchingResourcePatternResolver();
        List<CatalogList> out = new ArrayList<>();
        for (String dir : List.of("core", region.toLowerCase(java.util.Locale.ROOT))) {
            for (Resource r : resolver.getResources("classpath*:catalog/reference/" + dir + "/*.json")) {
                try (InputStream in = r.getInputStream()) {
                    out.add(Json.read(new String(in.readAllBytes(), StandardCharsets.UTF_8), CatalogList.class));
                }
            }
        }
        return out;
    }

    /** Insert-only for items: existing codes keep their (possibly admin-edited) labels. */
    private List<String> installLists(String region) throws IOException {
        List<String> touched = new ArrayList<>();
        for (CatalogList l : loadLists(region)) {
            referenceAdmin.ensureList(l.code(), l.name(), l.hierarchical());
            // parents first so hierarchical validation passes
            List<CatalogItem> ordered = new ArrayList<>(l.items());
            ordered.sort(java.util.Comparator.comparing((CatalogItem i) -> i.parentCode() == null ? 0 : 1));
            for (CatalogItem i : ordered) {
                if (reference.item(l.code(), i.code()).isEmpty()) {
                    referenceAdmin.upsert(l.code(), i.code(), i.parentCode(), i.sortOrder(), true, i.region(),
                            i.labels(), i.meta() == null ? Map.of() : i.meta());
                }
            }
            touched.add(l.code());
        }
        return touched;
    }

    List<CatalogEntry> load(String region) throws IOException {
        var resolver = new PathMatchingResourcePatternResolver();
        List<CatalogEntry> out = new ArrayList<>();
        for (String dir : List.of("core", region.toLowerCase(java.util.Locale.ROOT))) {
            for (Resource r : resolver.getResources("classpath*:catalog/forms/" + dir + "/*.json")) {
                try (InputStream in = r.getInputStream()) {
                    out.add(Json.read(new String(in.readAllBytes(), StandardCharsets.UTF_8), CatalogEntry.class));
                }
            }
        }
        out.sort(java.util.Comparator.comparing(CatalogEntry::groupCode).thenComparingInt(CatalogEntry::sortOrder));
        return out;
    }

    /**
     * T1: called by setup after the institution is committed. Runs in its own transaction; any failure is
     * reported in the summary (and audited by the caller), never propagated — setup must not be blocked.
     */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public InstallSummary installDefault(String region) {
        try {
            InstallReport r = install(region);
            return new InstallSummary(region, r.installed(), r.skipped(), List.copyOf(r.failures().keySet()), null);
        } catch (IOException | RuntimeException e) {
            throw new CatalogInstallFailed(region, e);
        }
    }

    /** Wraps an installation error so the REQUIRES_NEW transaction rolls back; the caller turns it into a report. */
    static class CatalogInstallFailed extends RuntimeException {
        CatalogInstallFailed(String region, Exception cause) {
            super("Catalogue install failed for " + region + ": " + cause.getMessage(), cause);
        }
    }

    @Transactional
    InstallReport install(String region) throws IOException {
        List<String> installed = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Map<String, Object> failures = new java.util.LinkedHashMap<>();
        List<String> lists = installLists(region);
        for (CatalogEntry e : load(region)) {
            if (forms.type(e.code()).isPresent()) {
                // A type whose earlier catalogue install failed the publish gate (never published, draft
                // untouched by an administrator) is retried with the corrected catalogue entry.
                boolean retry = forms.published(e.code()).isEmpty()
                        && "Default catalogue".equals(forms.draft(e.code()).changeNote);
                if (!retry) {
                    skipped.add(e.code());
                    continue;
                }
            } else {
                forms.createType(e.code(), e.coreKind(), new FormService.TypeData(e.groupCode(), e.name(), e.description(),
                        e.sortOrder(), true, e.cardTemplate(), e.yoksisMapping(), e.region(), e.sourceMapping()));
            }
            FormDefinition draft = forms.draft(e.code());
            draft.setSchema(e.schema());
            draft.changeNote = "Default catalogue";
            FormService.CheckResult check = forms.check(e.code());
            if (!check.publishable()) {
                failures.put(e.code(), check);
                continue;
            }
            forms.publish(e.code());
            installed.add(e.code());
        }
        audit.record(AuditEntry.of("form.catalog_install", "Catalog", region)
                .withChanges(Map.of("installed", installed.size(), "failed", failures.size())));
        return new InstallReport(installed, skipped, failures, lists);
    }
}
