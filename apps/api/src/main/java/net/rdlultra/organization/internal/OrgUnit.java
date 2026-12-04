package net.rdlultra.organization.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import net.rdlultra.organization.OrgDirectory.Unit;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.LocalizedText;
import org.hibernate.annotations.ColumnTransformer;

import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "org_unit")
class OrgUnit extends BaseEntity {

    @Column(name = "public_id", nullable = false, updatable = false)
    private String publicId = Ids.newPublicId();

    @Column(nullable = false)
    private String slug;

    private String code;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText name;

    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "short_name", columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText shortName;

    @Column(name = "unit_type", nullable = false)
    private String unitType;

    @Column(name = "parent_id")
    private UUID parentId;

    @ColumnTransformer(read = "path::text", write = "?::ltree")
    @Column(nullable = false, columnDefinition = "ltree")
    private String path;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "valid_from")
    private LocalDate validFrom;

    @Column(name = "valid_to")
    private LocalDate validTo;

    @Column(name = "yoksis_id")
    private String yoksisId;

    private String website;

    private String email;

    /** U1: folded default-locale name; unique among the active children of one parent. */
    @Column(name = "name_key")
    private String nameKey;

    void setNameKey(String nameKey) {
        this.nameKey = nameKey;
    }

    String getNameKey() {
        return nameKey;
    }

    protected OrgUnit() {
    }

    OrgUnit(String unitType, LocalizedText name, String slug) {
        this.unitType = unitType;
        this.name = name;
        this.slug = slug;
    }

    static String label(UUID id) {
        return id.toString().replace("-", "");
    }

    void placeUnder(OrgUnit parent) {
        this.parentId = parent == null ? null : parent.getId();
        this.path = parent == null ? label(getId()) : parent.path + "." + label(getId());
    }

    void update(LocalizedText name, LocalizedText shortName, String code, int sortOrder, String yoksisId,
                String website, String email, LocalDate validFrom) {
        this.name = name;
        this.shortName = shortName;
        this.code = code;
        this.sortOrder = sortOrder;
        this.yoksisId = yoksisId;
        this.website = website;
        this.email = email;
        this.validFrom = validFrom;
    }

    void changeSlug(String slug) {
        this.slug = slug;
    }

    void deactivate(LocalDate lastDay) {
        this.validTo = lastDay;
    }

    boolean activeOn(LocalDate day) {
        return !isDeleted() && (validTo == null || !validTo.isBefore(day)) && (validFrom == null || !validFrom.isAfter(day));
    }

    Unit toView(LocalDate today) {
        return new Unit(getId(), publicId, slug, name, unitType, parentId, path, activeOn(today));
    }

    String getPublicId() {
        return publicId;
    }

    String getSlug() {
        return slug;
    }

    String getCode() {
        return code;
    }

    LocalizedText getName() {
        return name;
    }

    LocalizedText getShortName() {
        return shortName;
    }

    String getUnitType() {
        return unitType;
    }

    UUID getParentId() {
        return parentId;
    }

    String getPath() {
        return path;
    }

    int getSortOrder() {
        return sortOrder;
    }

    LocalDate getValidFrom() {
        return validFrom;
    }

    LocalDate getValidTo() {
        return validTo;
    }

    String getYoksisId() {
        return yoksisId;
    }

    String getWebsite() {
        return website;
    }

    String getEmail() {
        return email;
    }
}
