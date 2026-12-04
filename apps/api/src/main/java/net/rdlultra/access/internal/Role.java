package net.rdlultra.access.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.LocalizedText;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.LinkedHashSet;
import java.util.Set;

@Entity
@Table(name = "role")
class Role extends BaseEntity {

    @Column(nullable = false, updatable = false)
    private String code;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText name;

    @ColumnTransformer(write = "?::jsonb")
    @Column(columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText description;

    @Column(name = "system_role", nullable = false)
    private boolean systemRole;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private String[] permissions = new String[0];

    protected Role() {
    }

    Role(String code, LocalizedText name, LocalizedText description, boolean systemRole, Set<String> permissions) {
        this.code = code;
        this.systemRole = systemRole;
        update(name, description, permissions);
    }

    void update(LocalizedText name, LocalizedText description, Set<String> permissions) {
        this.name = name;
        this.description = description;
        this.permissions = permissions.stream().sorted().toArray(String[]::new);
    }

    String getCode() {
        return code;
    }

    LocalizedText getName() {
        return name;
    }

    LocalizedText getDescription() {
        return description;
    }

    boolean isSystemRole() {
        return systemRole;
    }

    Set<String> getPermissions() {
        return new LinkedHashSet<>(Set.of(permissions));
    }
}
