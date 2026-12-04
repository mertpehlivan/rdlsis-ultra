package net.rdlultra.records;

import java.util.Map;

/**
 * Typed core storage behind a record type (PLAN §7.1). Core fields are locked: an institution may
 * relabel, reorder or hide them but cannot delete them or change their type, because MAW sync,
 * SEO metadata and statistics depend on them. Everything else lives in validated {@code extra}.
 */
public enum CoreKind {

    PUBLICATION(Map.ofEntries(
            Map.entry("title", FieldType.LOCALIZED_TEXT),
            Map.entry("publication_type", FieldType.REF),
            Map.entry("year", FieldType.YEAR),
            Map.entry("publication_date", FieldType.DATE),
            Map.entry("contributors", FieldType.CONTRIBUTORS),
            Map.entry("venue", FieldType.TEXT),
            Map.entry("doi", FieldType.DOI),
            Map.entry("isbn", FieldType.ISBN),
            Map.entry("issn", FieldType.ISSN),
            Map.entry("volume", FieldType.TEXT),
            Map.entry("issue", FieldType.TEXT),
            Map.entry("pages", FieldType.TEXT),
            Map.entry("language", FieldType.REF),
            Map.entry("abstract", FieldType.LOCALIZED_TEXT),
            Map.entry("keywords", FieldType.TAGS),
            Map.entry("scope", FieldType.REF),
            Map.entry("peer_reviewed", FieldType.BOOLEAN),
            Map.entry("open_access", FieldType.REF),
            Map.entry("url", FieldType.URL),
            Map.entry("sdgs", FieldType.SDG))),

    PROJECT(Map.ofEntries(
            Map.entry("title", FieldType.LOCALIZED_TEXT),
            Map.entry("project_type", FieldType.REF),
            Map.entry("period", FieldType.DATE_RANGE),
            Map.entry("funder", FieldType.TEXT),
            Map.entry("funder_ror", FieldType.TEXT),
            Map.entry("programme", FieldType.REF),
            Map.entry("grant_number", FieldType.TEXT),
            Map.entry("budget", FieldType.MONEY),
            Map.entry("role", FieldType.REF),
            Map.entry("scope", FieldType.REF),
            Map.entry("status", FieldType.REF),
            Map.entry("participants", FieldType.CONTRIBUTORS),
            Map.entry("sdgs", FieldType.SDG))),

    INTELLECTUAL_PROPERTY(Map.ofEntries(
            Map.entry("title", FieldType.LOCALIZED_TEXT),
            Map.entry("ip_type", FieldType.REF),
            Map.entry("office", FieldType.REF),
            Map.entry("application_number", FieldType.TEXT),
            Map.entry("application_date", FieldType.DATE),
            Map.entry("registration_number", FieldType.TEXT),
            Map.entry("registration_date", FieldType.DATE),
            Map.entry("status", FieldType.REF),
            Map.entry("inventors", FieldType.CONTRIBUTORS))),

    SUPERVISION(Map.ofEntries(
            Map.entry("student_name", FieldType.TEXT),
            Map.entry("thesis_title", FieldType.LOCALIZED_TEXT),
            Map.entry("degree_level", FieldType.REF),
            Map.entry("advisor_role", FieldType.REF),
            Map.entry("period", FieldType.DATE_RANGE),
            Map.entry("institution", FieldType.TEXT),
            Map.entry("internal_student", FieldType.BOOLEAN))),

    TEACHING(Map.ofEntries(
            Map.entry("course_name", FieldType.LOCALIZED_TEXT),
            Map.entry("course_code", FieldType.TEXT),
            Map.entry("academic_year", FieldType.ACADEMIC_YEAR),
            Map.entry("semester", FieldType.REF),
            Map.entry("level", FieldType.REF),
            Map.entry("weekly_theory_hours", FieldType.NUMBER),
            Map.entry("weekly_practice_hours", FieldType.NUMBER),
            Map.entry("student_count", FieldType.NUMBER))),

    AWARD(Map.ofEntries(
            Map.entry("title", FieldType.LOCALIZED_TEXT),
            Map.entry("award_type", FieldType.REF),
            Map.entry("grantor", FieldType.TEXT),
            Map.entry("scope", FieldType.REF),
            Map.entry("date", FieldType.DATE),
            Map.entry("amount", FieldType.MONEY),
            Map.entry("recipients", FieldType.CONTRIBUTORS))),

    /** Long-tail CV activities (editorial roles, refereeing, talks, memberships …). */
    ACTIVITY(Map.ofEntries(
            Map.entry("title", FieldType.LOCALIZED_TEXT),
            Map.entry("period", FieldType.DATE_RANGE),
            Map.entry("institution", FieldType.TEXT),
            Map.entry("country", FieldType.REF),
            Map.entry("role", FieldType.REF),
            Map.entry("scope", FieldType.REF),
            Map.entry("sdgs", FieldType.SDG)));

    private final Map<String, FieldType> coreFields;

    CoreKind(Map<String, FieldType> coreFields) {
        this.coreFields = coreFields;
    }

    public Map<String, FieldType> coreFields() {
        return coreFields;
    }
}
