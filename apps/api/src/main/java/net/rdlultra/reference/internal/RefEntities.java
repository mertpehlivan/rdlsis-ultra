package net.rdlultra.reference.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import net.rdlultra.reference.ReferenceData.Item;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import org.hibernate.annotations.ColumnTransformer;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Entity
@Table(name = "ref_list")
class RefList {

    @Id
    private String code;

    @Version
    private long version;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText name;

    @ColumnTransformer(write = "?::jsonb")
    @Column(columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText description;

    @Column(nullable = false)
    private boolean hierarchical;

    @Column(name = "system_list", nullable = false)
    private boolean systemList;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected RefList() {
    }

    RefList(String code, LocalizedText name, LocalizedText description, boolean hierarchical) {
        this.code = code;
        this.name = name;
        this.description = description;
        this.hierarchical = hierarchical;
    }

    void update(LocalizedText name, LocalizedText description) {
        this.name = name;
        this.description = description;
        this.updatedAt = Instant.now();
    }

    String getCode() {
        return code;
    }

    long getVersion() {
        return version;
    }

    LocalizedText getName() {
        return name;
    }

    LocalizedText getDescription() {
        return description;
    }

    boolean isHierarchical() {
        return hierarchical;
    }

    boolean isSystemList() {
        return systemList;
    }
}

@Entity
@Table(name = "ref_item")
class RefItem extends BaseEntity {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    @Column(name = "list_code", nullable = false, updatable = false)
    private String listCode;

    @Column(nullable = false, updatable = false)
    private String code;

    @Column(name = "parent_code")
    private String parentCode;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(nullable = false)
    private boolean active = true;

    private String region;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText labels;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    private String meta = "{}";

    protected RefItem() {
    }

    RefItem(String listCode, String code) {
        this.listCode = listCode;
        this.code = code;
    }

    void update(String parentCode, int sortOrder, boolean active, String region, LocalizedText labels,
                Map<String, Object> meta) {
        this.parentCode = parentCode;
        this.sortOrder = sortOrder;
        this.active = active;
        this.region = region;
        this.labels = labels;
        this.meta = Json.write(meta == null ? Map.of() : meta);
    }

    Item toItem() {
        return new Item(listCode, code, parentCode, sortOrder, active, region, labels, Json.read(meta, MAP));
    }

    String getListCode() {
        return listCode;
    }

    String getCode() {
        return code;
    }
}
