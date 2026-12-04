package net.rdlultra.people.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.BaseEntity;

import java.time.LocalDate;
import java.util.UUID;

/** Ş3: employment outside the institution (CV data). Dates have month precision; month may be unknown. */
@Entity
@Table(name = "employment_history")
class EmploymentHistory extends BaseEntity {

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @Column(name = "employer_name", nullable = false)
    String employerName;

    @Column(name = "employer_ror")
    String employerRor;

    @Column(name = "country_code")
    String countryCode;

    @Column(name = "position_title")
    String positionTitle;

    @Column(name = "sector_code")
    String sectorCode;

    @Column(name = "start_year")
    Short startYear;

    @Column(name = "start_month")
    Short startMonth;

    @Column(name = "end_year")
    Short endYear;

    @Column(name = "end_month")
    Short endMonth;

    String department;

    @Column(name = "duty_category")
    String dutyCategory;

    @Column(name = "institution_type")
    String institutionType;

    String description;

    /** The duty was held while employed at a university (rdl-sis "university_staff"). */
    @Column(name = "university_staff")
    Boolean universityStaff;

    protected EmploymentHistory() {
    }

    EmploymentHistory(UUID personId) {
        this.personId = personId;
    }

    /** Sort key: start (year*100+month); unknown start sorts last. */
    int startKey() {
        return startYear == null ? Integer.MIN_VALUE : startYear * 100 + (startMonth == null ? 0 : startMonth);
    }
}

/** Ş5: language proficiency (CEFR self-assessment per skill) and an optional exam result. */
@Entity
@Table(name = "language_skill")
class LanguageSkill extends BaseEntity {

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @Column(name = "language_code", nullable = false)
    String languageCode;

    @Column(name = "native", nullable = false)
    boolean nativeSpeaker;

    String reading;
    String writing;
    String speaking;
    String listening;

    @Column(name = "exam_code")
    String examCode;

    @Column(name = "exam_score")
    String examScore;

    @Column(name = "exam_date")
    LocalDate examDate;

    /** rdl-sis "exam period" (free text, e.g. "YDS 2021/1"). */
    @Column(name = "exam_period")
    String examPeriod;

    protected LanguageSkill() {
    }

    LanguageSkill(UUID personId) {
        this.personId = personId;
    }
}

/** T4: a research area of a person — free text per locale, keywords and an optional OECD FORD code. */
@Entity
@Table(name = "person_research_area")
class ResearchArea extends BaseEntity {

    @Column(name = "person_id", nullable = false, updatable = false)
    UUID personId;

    @org.hibernate.annotations.ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    net.rdlultra.shared.domain.LocalizedText area;

    @org.hibernate.annotations.ColumnTransformer(write = "?::jsonb")
    @Column(name = "sub_area", columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    net.rdlultra.shared.domain.LocalizedText subArea;

    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    String[] keywords = new String[0];

    @Column(name = "classification_code")
    String classificationCode;

    @Column(name = "sort_order", nullable = false)
    int sortOrder;

    protected ResearchArea() {
    }

    ResearchArea(UUID personId) {
        this.personId = personId;
    }
}
