package net.rdlultra.records.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.records.CoreKind;
import net.rdlultra.records.ExtraDataStore;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.records.RecordForms;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

interface RecordTypeRepository extends JpaRepository<RecordType, UUID> {

    @Query("select t from RecordType t where t.code = :code and t.deletedAt is null")
    Optional<RecordType> findByCode(@Param("code") String code);

    @Query("select t from RecordType t where t.deletedAt is null order by t.groupCode, t.sortOrder, t.code")
    List<RecordType> findAllActive();
}

interface FormDefinitionRepository extends JpaRepository<FormDefinition, UUID> {

    @Query("select f from FormDefinition f where f.recordTypeCode = :code and f.status = :status and f.deletedAt is null")
    Optional<FormDefinition> find(@Param("code") String code, @Param("status") FormDefinition.Status status);

    @Query("select f from FormDefinition f where f.recordTypeCode = :code and f.deletedAt is null order by f.schemaVersion desc")
    List<FormDefinition> history(@Param("code") String code);

    @Query("select coalesce(max(f.schemaVersion), 0) from FormDefinition f where f.recordTypeCode = :code")
    int maxVersion(@Param("code") String code);
}

interface FormSnapshotRepository extends JpaRepository<FormSnapshot, UUID> {
}

/** Published once a new form version is live (consumers: web form cache, analytics). */
record FormPublished(String recordTypeCode, int schemaVersion) {
}

@Service
@Transactional(readOnly = true)
class FormService implements RecordForms {

    private final RecordTypeRepository types;
    private final FormDefinitionRepository definitions;
    private final FormSnapshotRepository snapshots;
    private final org.springframework.beans.factory.ObjectProvider<ExtraDataStore> stores;
    private final ReferenceData reference;
    private final InstitutionInfo institution;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    FormService(RecordTypeRepository types, FormDefinitionRepository definitions, FormSnapshotRepository snapshots,
                org.springframework.beans.factory.ObjectProvider<ExtraDataStore> stores, ReferenceData reference, InstitutionInfo institution, AuditLog audit,
                ApplicationEventPublisher events, Clock clock) {
        this.types = types;
        this.definitions = definitions;
        this.snapshots = snapshots;
        this.stores = stores;
        this.reference = reference;
        this.institution = institution;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- RecordForms

    @Override
    public Optional<RecordTypeInfo> type(String code) {
        return types.findByCode(code).map(RecordType::toInfo);
    }

    @Override
    public List<RecordTypeInfo> types() {
        return types.findAllActive().stream().map(RecordType::toInfo).toList();
    }

    @Override
    public Optional<PublishedForm> published(String code) {
        return definitions.find(code, FormDefinition.Status.PUBLISHED)
                .map(f -> new PublishedForm(code, f.schemaVersion, f.schema()));
    }

    @Override
    public ValidationResult validate(String code, Map<String, Object> data) {
        RecordType type = loadType(code);
        if (!type.active) {
            throw new DomainException.Invalid("record_type_inactive", code);
        }
        PublishedForm form = published(code)
                .orElseThrow(() -> new DomainException.Invalid("form_not_published", code));
        DataValidator.Outcome o = new DataValidator(reference).validate(form.schema(), data);
        Map<String, Object> core = new LinkedHashMap<>();
        Map<String, Object> extra = new LinkedHashMap<>();
        Map<String, FieldDef> byKey = form.schema().byKey();
        o.normalized().forEach((k, v) -> {
            FieldDef f = byKey.get(k);
            if (f.core() != null) {
                core.put(f.core(), v);
            } else {
                extra.put(k, v);
            }
        });
        return new ValidationResult(form.schemaVersion(), o.errors(), core, extra);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<String> recordTypeForPublicationType(String publicationTypeCode) {
        List<RecordType> pubTypes = types.findAllActive().stream()
                .filter(t -> t.active && t.coreKind == CoreKind.PUBLICATION && published(t.code).isPresent()).toList();
        for (RecordType t : pubTypes) {
            Map<String, Object> m = Json.read(t.sourceMapping, Map.class);
            if (m.get("publicationTypes") instanceof List<?> l && l.contains(publicationTypeCode)) {
                return Optional.of(t.code);
            }
        }
        for (RecordType t : pubTypes) {
            if (Boolean.TRUE.equals(Json.read(t.sourceMapping, Map.class).get("fallback"))) {
                return Optional.of(t.code);
            }
        }
        return pubTypes.stream().findFirst().map(t -> t.code);
    }

    // ---------------------------------------------------------------- types

    record TypeData(String groupCode, LocalizedText name, LocalizedText description, int sortOrder, boolean active,
                    Map<String, Object> cardTemplate, Map<String, Object> yoksisMapping, String region,
                    Map<String, Object> sourceMapping) {
        TypeData(String groupCode, LocalizedText name, LocalizedText description, int sortOrder, boolean active,
                 Map<String, Object> cardTemplate, Map<String, Object> yoksisMapping, String region) {
            this(groupCode, name, description, sortOrder, active, cardTemplate, yoksisMapping, region, null);
        }
    }

    @Transactional
    RecordType createType(String code, CoreKind kind, TypeData d) {
        if (types.findByCode(code).isPresent()) {
            throw new DomainException.Conflict("record_type_exists", code);
        }
        requireTranslations(d.name(), "name");
        RecordType t = new RecordType(code, kind);
        apply(t, d);
        types.save(t);
        FormDefinition draft = new FormDefinition(code, 1, new FormSchema(CoreLabels.starterFields(kind), List.of()));
        draft.changeNote = "Initial version";
        definitions.save(draft);
        audit.record(AuditEntry.of("recordtype.create", "RecordType", code).withChanges(Map.of("coreKind", kind.name())));
        return t;
    }

    @Transactional
    RecordType updateType(String code, long version, TypeData d) {
        RecordType t = loadType(code);
        if (t.getVersion() != version) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        requireTranslations(d.name(), "name");
        apply(t, d);
        audit.record(AuditEntry.of("recordtype.update", "RecordType", code));
        return t;
    }

    private void apply(RecordType t, TypeData d) {
        t.groupCode = d.groupCode();
        t.name = d.name();
        t.description = d.description();
        t.sortOrder = d.sortOrder();
        t.active = d.active();
        t.cardTemplate = Json.write(d.cardTemplate() == null ? Map.of() : d.cardTemplate());
        // absent (null) settings keep their stored value so partial editors cannot wipe them
        if (d.yoksisMapping() != null) {
            t.yoksisMapping = Json.write(d.yoksisMapping());
        }
        if (d.region() != null) {
            t.region = d.region();
        }
        if (d.sourceMapping() != null) {
            t.sourceMapping = Json.write(d.sourceMapping());
        }
    }

    RecordType loadType(String code) {
        return types.findByCode(code).orElseThrow(() -> new DomainException.NotFound("RecordType", code));
    }

    // ---------------------------------------------------------------- drafts

    List<FormDefinition> history(String code) {
        loadType(code);
        return definitions.history(code);
    }

    /** Returns the draft, creating one from the published version when none exists. */
    @Transactional
    FormDefinition draft(String code) {
        loadType(code);
        return definitions.find(code, FormDefinition.Status.DRAFT).orElseGet(() -> {
            FormSchema base = published(code).map(PublishedForm::schema).orElse(new FormSchema(List.of(), List.of()));
            return definitions.save(new FormDefinition(code, definitions.maxVersion(code) + 1, base));
        });
    }

    @Transactional
    FormDefinition saveDraft(String code, long version, FormSchema schema, List<Transforms.Op> ops, String note) {
        FormDefinition d = draft(code);
        if (d.getVersion() != version) {
            throw new DomainException.Conflict("stale_version", "The draft was changed by someone else");
        }
        d.setSchema(schema);
        d.setOps(ops);
        d.changeNote = note;
        audit.record(AuditEntry.of("form.draft_save", "FormDefinition", code + "@" + d.schemaVersion));
        return d;
    }

    record CheckResult(List<FieldError> schemaErrors, List<FieldError> compatibilityProblems,
                       long recordsToMigrate) {
        boolean publishable() {
            return schemaErrors.isEmpty() && compatibilityProblems.isEmpty();
        }
    }

    CheckResult check(String code) {
        RecordType type = loadType(code);
        FormDefinition d = definitions.find(code, FormDefinition.Status.DRAFT)
                .orElseThrow(() -> new DomainException.Invalid("no_draft", code));
        List<FieldError> schemaErrors = new SchemaValidator(reference).validate(d.schema(), type.coreKind, requiredLocales());
        List<FieldError> compat = published(code)
                .map(p -> Transforms.uncovered(p.schema(), d.schema(), d.ops()))
                .orElse(List.of());
        long affected = stores.orderedStream().filter(s -> s.handles(code))
                .mapToLong(s -> s.countBelow(code, d.schemaVersion)).sum();
        return new CheckResult(schemaErrors, compat, affected);
    }

    /**
     * Publishes the draft: validation + compatibility gate, retire previous, snapshot, then migrate
     * existing data with the compiled transforms.
     */
    @Transactional
    FormDefinition publish(String code) {
        CheckResult result = check(code);
        if (!result.publishable()) {
            throw new PublishBlocked(result);
        }
        FormDefinition draft = definitions.find(code, FormDefinition.Status.DRAFT).orElseThrow();
        definitions.find(code, FormDefinition.Status.PUBLISHED).ifPresent(p -> {
            p.status = FormDefinition.Status.RETIRED;
            definitions.saveAndFlush(p);
        });
        draft.status = FormDefinition.Status.PUBLISHED;
        draft.publishedAt = Instant.now(clock);
        draft.publishedBy = CurrentUser.id().orElse(null);
        definitions.saveAndFlush(draft);
        snapshot("publish " + code + "@" + draft.schemaVersion);
        var transform = Transforms.compile(draft.ops());
        long migrated = stores.orderedStream().filter(s -> s.handles(code))
                .mapToLong(s -> s.migrate(code, draft.schemaVersion, transform)).sum();
        audit.record(AuditEntry.of("form.publish", "FormDefinition", code + "@" + draft.schemaVersion)
                .withChanges(Map.of("migratedRecords", migrated, "note", String.valueOf(draft.changeNote))));
        events.publishEvent(new FormPublished(code, draft.schemaVersion));
        return draft;
    }

    /** Rollback = a new draft that copies an older version (history is never rewritten). */
    @Transactional
    FormDefinition rollback(String code, int toVersion) {
        FormDefinition source = definitions.history(code).stream().filter(f -> f.schemaVersion == toVersion)
                .findFirst().orElseThrow(() -> new DomainException.NotFound("FormDefinition", code + "@" + toVersion));
        definitions.find(code, FormDefinition.Status.DRAFT).ifPresent(definitions::delete);
        definitions.flush();
        FormDefinition d = new FormDefinition(code, definitions.maxVersion(code) + 1, source.schema());
        d.changeNote = "Rollback to version " + toVersion;
        audit.record(AuditEntry.of("form.rollback_draft", "FormDefinition", code + "@" + toVersion));
        return definitions.save(d);
    }

    /** Full snapshot of every record type and its published schema (automatic backup on publish). */
    @Transactional
    void snapshot(String reason) {
        List<Map<String, Object>> content = new ArrayList<>();
        for (RecordType t : types.findAllActive()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", t.toInfo());
            published(t.code).ifPresent(p -> m.put("published", p));
            content.add(m);
        }
        String json = Json.write(content);
        snapshots.save(new FormSnapshot(Instant.now(clock), CurrentUser.id().orElse(null), reason,
                Hashing.sha256Hex(json), json));
    }

    List<String> requiredLocales() {
        return institution.current().map(InstitutionInfo.Institution::requiredLocales).orElse(List.of(Locales.TR));
    }

    private void requireTranslations(LocalizedText t, String field) {
        if (t == null || !t.hasAll(requiredLocales())) {
            throw new DomainException.Invalid("missing_required_translation", field);
        }
    }

    List<RecordType> allTypes() {
        return types.findAllActive().stream().sorted(Comparator.comparing((RecordType t) -> t.groupCode)
                .thenComparingInt(t -> t.sortOrder)).toList();
    }

    static class PublishBlocked extends DomainException {
        final transient CheckResult result;

        PublishBlocked(CheckResult result) {
            super("publish_blocked", "Draft has schema errors or uncovered incompatible changes");
            this.result = result;
        }
    }
}
