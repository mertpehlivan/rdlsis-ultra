package net.rdlultra.records.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.records.CoreKind;
import net.rdlultra.records.FieldType;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.reference.ReferenceAdmin;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Portable form packages (.rdlpack, PLAN §7.4): record types + published schemas + every reference
 * list they depend on, with a format version and a checksum. Import always lands as drafts.
 */
@Service
class FormPackService {

    static final int FORMAT = 1;
    static final String MIN_APP_VERSION = "0.1.0";

    private final FormService forms;
    private final ReferenceData reference;
    private final ReferenceAdmin referenceAdmin;
    private final InstitutionInfo institution;
    private final AuditLog audit;
    private final Clock clock;

    FormPackService(FormService forms, ReferenceData reference, ReferenceAdmin referenceAdmin,
                    InstitutionInfo institution, AuditLog audit, Clock clock) {
        this.forms = forms;
        this.reference = reference;
        this.referenceAdmin = referenceAdmin;
        this.institution = institution;
        this.audit = audit;
        this.clock = clock;
    }

    record PackType(String code, CoreKind coreKind, String groupCode, LocalizedText name, LocalizedText description,
                    int sortOrder, Map<String, Object> cardTemplate, int schemaVersion, FormSchema schema) {
    }

    record PackList(String code, List<ReferenceData.Item> items) {
    }

    record Payload(int format, String minAppVersion, Instant exportedAt, String sourceInstitution,
                   List<PackType> recordTypes, List<PackList> referenceLists) {
    }

    record Pack(Payload payload, String checksum) {
    }

    Pack export(List<String> codes) {
        List<PackType> out = new ArrayList<>();
        Set<String> lists = new LinkedHashSet<>();
        for (RecordType t : forms.allTypes()) {
            if (codes != null && !codes.isEmpty() && !codes.contains(t.code)) {
                continue;
            }
            var p = forms.published(t.code).orElse(null);
            if (p == null) {
                continue;
            }
            collectLists(p.schema().fields(), lists);
            out.add(new PackType(t.code, t.coreKind, t.groupCode, t.name, t.description, t.sortOrder,
                    t.cardTemplateMap(), p.schemaVersion(), p.schema()));
        }
        List<PackList> refs = lists.stream().map(l -> new PackList(l, reference.items(l))).toList();
        Payload payload = new Payload(FORMAT, MIN_APP_VERSION, Instant.now(clock),
                institution.current().map(i -> i.rorId() == null ? i.shortName() : i.rorId()).orElse(null), out, refs);
        return new Pack(payload, Hashing.sha256Hex(Json.write(payload)));
    }

    private static void collectLists(List<FieldDef> fields, Set<String> lists) {
        for (FieldDef f : fields) {
            if (f.type() == FieldType.REF && f.list() != null) {
                lists.add(f.list());
            }
            collectLists(f.fields(), lists);
        }
    }

    enum TypeState { NEW, SAME, DIFFERENT, CORE_KIND_CONFLICT }

    record TypeAnalysis(String code, TypeState state, int incomingVersion) {
    }

    record ListAnalysis(String code, boolean listExists, int newItems, int changedLabels) {
    }

    record Analysis(boolean checksumValid, boolean formatSupported, List<TypeAnalysis> types, List<ListAnalysis> lists) {
    }

    Analysis analyze(Pack pack) {
        boolean checksum = Objects.equals(pack.checksum(), Hashing.sha256Hex(Json.write(pack.payload())));
        boolean format = pack.payload().format() <= FORMAT;
        List<TypeAnalysis> types = new ArrayList<>();
        for (PackType t : pack.payload().recordTypes()) {
            var existing = forms.type(t.code());
            TypeState state;
            if (existing.isEmpty()) {
                state = TypeState.NEW;
            } else if (existing.get().coreKind() != t.coreKind()) {
                state = TypeState.CORE_KIND_CONFLICT;
            } else {
                var published = forms.published(t.code());
                state = published.isPresent() && Json.write(published.get().schema()).equals(Json.write(t.schema()))
                        ? TypeState.SAME : TypeState.DIFFERENT;
            }
            types.add(new TypeAnalysis(t.code(), state, t.schemaVersion()));
        }
        List<ListAnalysis> lists = new ArrayList<>();
        for (PackList l : pack.payload().referenceLists()) {
            boolean exists = referenceAdmin.listExists(l.code());
            int added = 0;
            int changed = 0;
            for (ReferenceData.Item it : l.items()) {
                var cur = reference.item(l.code(), it.code());
                if (cur.isEmpty()) {
                    added++;
                } else if (!Objects.equals(cur.get().labels(), it.labels())) {
                    changed++;
                }
            }
            lists.add(new ListAnalysis(l.code(), exists, added, changed));
        }
        return new Analysis(checksum, format, types, lists);
    }

    enum TypeDecision { SKIP, IMPORT_AS_DRAFT }

    enum ListDecision { SKIP, ADD_MISSING, ADD_AND_UPDATE_LABELS }

    @Transactional
    Map<String, Object> apply(Pack pack, Map<String, TypeDecision> typeDecisions, Map<String, ListDecision> listDecisions) {
        Analysis a = analyze(pack);
        if (!a.checksumValid()) {
            throw new DomainException.Invalid("pack_checksum_invalid", "Package checksum does not match its content");
        }
        if (!a.formatSupported()) {
            throw new DomainException.Invalid("pack_format_unsupported", String.valueOf(pack.payload().format()));
        }
        int listsTouched = 0;
        for (PackList l : pack.payload().referenceLists()) {
            ListDecision d = listDecisions.getOrDefault(l.code(), ListDecision.ADD_MISSING);
            if (d == ListDecision.SKIP) {
                continue;
            }
            referenceAdmin.ensureList(l.code(), LocalizedText.of(l.code(), l.code(), l.code()), false);
            for (ReferenceData.Item it : l.items()) {
                boolean exists = reference.item(l.code(), it.code()).isPresent();
                if (!exists || d == ListDecision.ADD_AND_UPDATE_LABELS) {
                    referenceAdmin.upsert(l.code(), it.code(), it.parentCode(), it.sortOrder(), it.active(),
                            it.region(), it.labels(), it.meta());
                }
            }
            listsTouched++;
        }
        int imported = 0;
        for (PackType t : pack.payload().recordTypes()) {
            if (typeDecisions.getOrDefault(t.code(), TypeDecision.SKIP) != TypeDecision.IMPORT_AS_DRAFT) {
                continue;
            }
            var existing = forms.type(t.code());
            if (existing.isPresent() && existing.get().coreKind() != t.coreKind()) {
                throw new DomainException.Conflict("core_kind_conflict", t.code());
            }
            if (existing.isEmpty()) {
                forms.createType(t.code(), t.coreKind(), new FormService.TypeData(t.groupCode(), t.name(),
                        t.description(), t.sortOrder(), true, t.cardTemplate(), Map.of(), null));
            }
            FormDefinition draft = forms.draft(t.code());
            draft.setSchema(t.schema());
            draft.changeNote = "Imported from package (source " + pack.payload().sourceInstitution() + ", v"
                    + t.schemaVersion() + ")";
            imported++;
        }
        audit.record(AuditEntry.of("form.pack_import", "FormPack", pack.checksum())
                .withChanges(Map.of("types", imported, "lists", listsTouched)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("importedTypesAsDrafts", imported);
        result.put("referenceListsTouched", listsTouched);
        return result;
    }
}
