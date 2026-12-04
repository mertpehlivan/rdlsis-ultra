package net.rdlultra.organization.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.Ids;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "unit_lineage")
class UnitLineage {

    enum Kind { MERGE, SPLIT, RENAME, TRANSFER }

    @Id
    private UUID id = Ids.newId();

    @Column(name = "predecessor_id", nullable = false)
    private UUID predecessorId;

    @Column(name = "successor_id", nullable = false)
    private UUID successorId;

    @Column(nullable = false)
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private Kind kind;

    @Column(name = "effective_date", nullable = false)
    private LocalDate effectiveDate;

    private String note;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by")
    private UUID createdBy;

    protected UnitLineage() {
    }

    UnitLineage(UUID predecessorId, UUID successorId, Kind kind, LocalDate effectiveDate, String note, UUID createdBy) {
        this.predecessorId = predecessorId;
        this.successorId = successorId;
        this.kind = kind;
        this.effectiveDate = effectiveDate;
        this.note = note;
        this.createdAt = Instant.now();
        this.createdBy = createdBy;
    }

    UUID getPredecessorId() {
        return predecessorId;
    }

    UUID getSuccessorId() {
        return successorId;
    }

    Kind getKind() {
        return kind;
    }

    LocalDate getEffectiveDate() {
        return effectiveDate;
    }

    String getNote() {
        return note;
    }
}
