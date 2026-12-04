package net.rdlultra.access.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import net.rdlultra.access.AccessService.AssignmentSource;
import net.rdlultra.shared.domain.BaseEntity;

import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "role_assignment")
class RoleAssignment extends BaseEntity {

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "role_code", nullable = false)
    private String roleCode;

    @Column(name = "scope_unit_id")
    private UUID scopeUnitId;

    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;

    @Column(name = "valid_to")
    private LocalDate validTo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AssignmentSource source;

    @Column(name = "source_ref")
    private UUID sourceRef;

    private String reason;

    protected RoleAssignment() {
    }

    RoleAssignment(UUID userId, String roleCode, UUID scopeUnitId, LocalDate validFrom, LocalDate validTo,
                   AssignmentSource source, UUID sourceRef, String reason) {
        this.userId = userId;
        this.roleCode = roleCode;
        this.scopeUnitId = scopeUnitId;
        this.validFrom = validFrom;
        this.validTo = validTo;
        this.source = source;
        this.sourceRef = sourceRef;
        this.reason = reason;
    }

    boolean activeOn(LocalDate day) {
        return !isDeleted() && !validFrom.isAfter(day) && (validTo == null || !validTo.isBefore(day));
    }

    void endOn(LocalDate lastDay) {
        if (validTo == null || validTo.isAfter(lastDay)) {
            this.validTo = lastDay;
        }
    }

    UUID getUserId() {
        return userId;
    }

    String getRoleCode() {
        return roleCode;
    }

    UUID getScopeUnitId() {
        return scopeUnitId;
    }

    LocalDate getValidFrom() {
        return validFrom;
    }

    LocalDate getValidTo() {
        return validTo;
    }

    AssignmentSource getSource() {
        return source;
    }

    UUID getSourceRef() {
        return sourceRef;
    }

    String getReason() {
        return reason;
    }
}
