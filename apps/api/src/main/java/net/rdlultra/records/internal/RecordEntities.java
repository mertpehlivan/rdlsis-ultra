package net.rdlultra.records.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import net.rdlultra.records.CoreKind;
import net.rdlultra.records.FormSchema;
import net.rdlultra.records.RecordForms.RecordTypeInfo;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import org.hibernate.annotations.ColumnTransformer;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "record_type")
class RecordType extends BaseEntity {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    @Column(nullable = false, updatable = false)
    String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "core_kind", nullable = false, updatable = false)
    CoreKind coreKind;

    @Column(name = "group_code", nullable = false)
    String groupCode;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    LocalizedText name;

    @ColumnTransformer(write = "?::jsonb")
    @Column(columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    LocalizedText description;

    @Column(name = "sort_order", nullable = false)
    int sortOrder;

    @Column(nullable = false)
    boolean active = true;

    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "card_template", nullable = false, columnDefinition = "jsonb")
    String cardTemplate = "{}";

    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "yoksis_mapping", nullable = false, columnDefinition = "jsonb")
    String yoksisMapping = "{}";

    String region;

    /** {"publicationTypes":["core:article",…],"fallback":bool} — where imported works land. */
    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "source_mapping", nullable = false, columnDefinition = "jsonb")
    String sourceMapping = "{}";

    protected RecordType() {
    }

    RecordType(String code, CoreKind coreKind) {
        this.code = code;
        this.coreKind = coreKind;
    }

    Map<String, Object> cardTemplateMap() {
        return Json.read(cardTemplate, MAP);
    }

    RecordTypeInfo toInfo() {
        return new RecordTypeInfo(code, coreKind, groupCode, name, description, sortOrder, active, cardTemplateMap(),
                Json.read(yoksisMapping, MAP), region, Json.read(sourceMapping, MAP));
    }
}

@Entity
@Table(name = "form_definition")
class FormDefinition extends BaseEntity {

    enum Status { DRAFT, PUBLISHED, RETIRED }

    private static final TypeReference<List<Transforms.Op>> OPS = new TypeReference<>() {
    };

    @Column(name = "record_type_code", nullable = false, updatable = false)
    String recordTypeCode;

    @Column(name = "schema_version", nullable = false, updatable = false)
    int schemaVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Status status = Status.DRAFT;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    String schema;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    String transforms = "[]";

    @Column(name = "change_note")
    String changeNote;

    @Column(name = "published_at")
    Instant publishedAt;

    @Column(name = "published_by")
    UUID publishedBy;

    protected FormDefinition() {
    }

    FormDefinition(String recordTypeCode, int schemaVersion, FormSchema schema) {
        this.recordTypeCode = recordTypeCode;
        this.schemaVersion = schemaVersion;
        this.schema = Json.write(schema);
    }

    FormSchema schema() {
        return Json.read(schema, FormSchema.class);
    }

    void setSchema(FormSchema s) {
        this.schema = Json.write(s);
    }

    List<Transforms.Op> ops() {
        return Json.read(transforms, OPS);
    }

    void setOps(List<Transforms.Op> ops) {
        this.transforms = Json.write(ops == null ? List.of() : ops);
    }
}

@Entity
@Table(name = "form_snapshot")
class FormSnapshot {

    @Id
    UUID id = Ids.newId();

    @Column(name = "created_at", nullable = false)
    Instant createdAt;

    @Column(name = "created_by")
    UUID createdBy;

    @Column(nullable = false)
    String reason;

    @Column(nullable = false)
    String checksum;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    String content;

    protected FormSnapshot() {
    }

    FormSnapshot(Instant createdAt, UUID createdBy, String reason, String checksum, String content) {
        this.createdAt = createdAt;
        this.createdBy = createdBy;
        this.reason = reason;
        this.checksum = checksum;
        this.content = content;
    }
}
