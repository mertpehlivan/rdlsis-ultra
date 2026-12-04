package net.rdlultra.activities.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import net.rdlultra.records.CoreKind;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.Ids;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Typed storage for every non-publication CV record (projects, IP, supervision, teaching, awards,
 * activities). Analytic fields are real columns; institution-specific fields live in {@code extra}.
 */
@Entity
@Table(name = "cv_record")
class CvRecord extends BaseEntity {

    enum Visibility { PUBLIC, INSTITUTION, PRIVATE }

    @Column(name = "public_id", nullable = false, updatable = false)
    String publicId = Ids.newPublicId();

    @Column(name = "record_type_code", nullable = false, updatable = false)
    String recordTypeCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "core_kind", nullable = false, updatable = false)
    CoreKind coreKind;

    @Column(name = "schema_version", nullable = false)
    int schemaVersion;

    @ColumnTransformer(write = "?::jsonb")
    @Column(columnDefinition = "jsonb")
    String title;

    @Column(name = "sub_type")
    String subType;

    @Column(name = "period_start")
    String periodStart;

    @Column(name = "period_end")
    String periodEnd;

    @Column(name = "period_ongoing", nullable = false)
    boolean periodOngoing;

    @Column(name = "event_date")
    String eventDate;

    String institution;

    @Column(name = "country_code")
    String countryCode;

    @Column(name = "role_code")
    String roleCode;

    @Column(name = "scope_code")
    String scopeCode;

    @Column(name = "status_code")
    String statusCode;

    String funder;

    @Column(name = "funder_ror")
    String funderRor;

    @Column(name = "programme_code")
    String programmeCode;

    @Column(name = "grant_number")
    String grantNumber;

    BigDecimal amount;

    String currency;

    @Column(name = "office_code")
    String officeCode;

    @Column(name = "application_number")
    String applicationNumber;

    @Column(name = "application_date")
    String applicationDate;

    @Column(name = "registration_number")
    String registrationNumber;

    @Column(name = "registration_date")
    String registrationDate;

    @Column(name = "student_name")
    String studentName;

    @Column(name = "advisor_role")
    String advisorRole;

    @Column(name = "internal_student")
    Boolean internalStudent;

    @Column(name = "course_code")
    String courseCode;

    @Column(name = "academic_year")
    String academicYear;

    @Column(name = "semester_code")
    String semesterCode;

    @Column(name = "weekly_theory_hours")
    BigDecimal weeklyTheoryHours;

    @Column(name = "weekly_practice_hours")
    BigDecimal weeklyPracticeHours;

    @Column(name = "student_count")
    Integer studentCount;

    String grantor;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "smallint[]")
    Short[] sdgs = new Short[0];

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    String extra = "{}";

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Visibility visibility = Visibility.PUBLIC;

    @Column(nullable = false)
    String source = "MANUAL";

    protected CvRecord() {
    }

    CvRecord(String recordTypeCode, CoreKind coreKind) {
        this.recordTypeCode = recordTypeCode;
        this.coreKind = coreKind;
    }
}

@Entity
@Table(name = "record_participant")
class RecordParticipant {

    @Id
    UUID id = Ids.newId();

    @Column(name = "record_id", nullable = false)
    UUID recordId;

    @Column(nullable = false)
    int position;

    @Column(nullable = false)
    String name;

    @Column(name = "person_id")
    UUID personId;

    String orcid;

    String role;

    @Column(nullable = false)
    boolean confirmed;

    protected RecordParticipant() {
    }

    RecordParticipant(UUID recordId, int position, String name) {
        this.recordId = recordId;
        this.position = position;
        this.name = name;
    }
}
