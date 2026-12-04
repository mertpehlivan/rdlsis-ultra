package net.rdlultra.people.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.BaseEntity;

import java.time.LocalDate;
import java.util.UUID;

/** Membership of a person in a unit with a staff position (kadro) over a period. */
@Entity
@Table(name = "affiliation")
class Affiliation extends BaseEntity {

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @Column(name = "unit_id", nullable = false)
    UUID unitId;

    @Column(name = "staff_position", nullable = false)
    String staffPosition;

    @Column(name = "is_primary", nullable = false)
    boolean primary;

    @Column(name = "fte_percent", nullable = false)
    short ftePercent = 100;

    @Column(name = "start_date", nullable = false)
    LocalDate startDate;

    @Column(name = "end_date")
    LocalDate endDate;

    /** Ş2: start date is an estimate (e.g. migrated from an account creation date). */
    @Column(name = "start_date_estimated", nullable = false)
    boolean startDateEstimated;

    /** Kadro türü (list employment_type: permanent / assignment / visiting). */
    @Column(name = "employment_type")
    String employmentType;

    /** Uzmanlık alanı of the appointment (free text). */
    String specialty;

    protected Affiliation() {
    }

    Affiliation(UUID personId, UUID unitId, String staffPosition, boolean primary, short ftePercent,
                LocalDate startDate, LocalDate endDate) {
        this.personId = personId;
        this.unitId = unitId;
        this.staffPosition = staffPosition;
        this.primary = primary;
        this.ftePercent = ftePercent;
        this.startDate = startDate;
        this.endDate = endDate;
    }

    boolean activeOn(LocalDate day) {
        return !isDeleted() && !startDate.isAfter(day) && (endDate == null || !endDate.isBefore(day));
    }
}

/** Conferred academic title (ÜAK / AAK) — distinct from the staff position. */
@Entity
@Table(name = "academic_title_award")
class AcademicTitleAward extends BaseEntity {

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @Column(name = "title_code", nullable = false)
    String titleCode;

    /** Ş1: null = date unknown; ordered as the oldest award of the person. */
    @Column(name = "conferred_on")
    LocalDate conferredOn;

    String field;

    protected AcademicTitleAward() {
    }

    AcademicTitleAward(UUID personId, String titleCode, LocalDate conferredOn, String field) {
        this.personId = personId;
        this.titleCode = titleCode;
        this.conferredOn = conferredOn;
        this.field = field;
    }
}

@Entity
@Table(name = "degree")
class Degree extends BaseEntity {

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @Column(name = "level_code", nullable = false)
    String levelCode;

    String field;

    /** Ş7: may be unknown (doctorate known only from the title). */
    @Column(name = "institution_name")
    String institutionName;

    @Column(name = "institution_ror")
    String institutionRor;

    @Column(name = "country_code")
    String countryCode;

    Short year;

    @Column(name = "thesis_title")
    String thesisTitle;

    @Column(name = "faculty_name")
    String facultyName;

    @Column(name = "department_name")
    String departmentName;

    @Column(name = "start_year")
    Short startYear;

    /** list thesis_status (ongoing / graduated / discontinued). */
    @Column(name = "thesis_status")
    String thesisStatus;

    @Column(name = "supervisor_name")
    String supervisorName;

    protected Degree() {
    }

    Degree(UUID personId) {
        this.personId = personId;
    }
}

/** Administrative appointment (dean, head of department…) — the source of derived permissions (K20). */
@Entity
@Table(name = "admin_appointment")
class AdminAppointment extends BaseEntity {

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @Column(name = "position_code", nullable = false)
    String positionCode;

    @Column(name = "unit_id", nullable = false)
    UUID unitId;

    @Column(name = "start_date", nullable = false)
    LocalDate startDate;

    @Column(name = "end_date")
    LocalDate endDate;

    @Column(nullable = false)
    boolean acting;

    protected AdminAppointment() {
    }

    AdminAppointment(UUID personId, String positionCode, UUID unitId, LocalDate startDate, LocalDate endDate,
                     boolean acting) {
        this.personId = personId;
        this.positionCode = positionCode;
        this.unitId = unitId;
        this.startDate = startDate;
        this.endDate = endDate;
        this.acting = acting;
    }

    boolean activeOn(LocalDate day) {
        return !isDeleted() && !startDate.isAfter(day) && (endDate == null || !endDate.isBefore(day));
    }
}

@Entity
@Table(name = "person_identifier")
class PersonIdentifier extends BaseEntity {

    enum Verification { SELF, ADMIN, SOURCE, ORCID_OAUTH }

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @Column(nullable = false)
    String scheme;

    @Column(nullable = false)
    String value;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Verification verification;

    String source;

    protected PersonIdentifier() {
    }

    PersonIdentifier(UUID personId, String scheme, String value, Verification verification, String source) {
        this.personId = personId;
        this.scheme = scheme;
        this.value = value;
        this.verification = verification;
        this.source = source;
    }
}
