package net.rdlultra.records;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Field types of the form engine. Stored values are canonical (codes, ISO dates, structured money),
 * never display labels (rdl-sis stored label objects and free-form strings).
 */
public enum FieldType {
    TEXT, LOCALIZED_TEXT, TEXTAREA, NUMBER, BOOLEAN, URL, EMAIL,
    /** ISO date with precision: "2024", "2024-05" or "2024-05-17". */
    DATE,
    /** {"start": date, "end": date|null, "ongoing": bool}. */
    DATE_RANGE,
    YEAR,
    /** "2025-2026". */
    ACADEMIC_YEAR,
    /** {"amount": "12500.00", "currency": "TRY"} — ISO 4217, decimal string. */
    MONEY,
    DOI, ISBN, ISSN, ORCID,
    /** Code(s) from a reference list ({@code list}); {@code multiple} for arrays. */
    REF,
    /** Array of {name, personId?, orcid?, role?, order} — authors, participants, inventors. */
    CONTRIBUTORS,
    PERSON, UNIT, FILE, TAGS,
    /** Array of SDG numbers 1–17. */
    SDG,
    /** Repeating group of nested fields. */
    REPEATER;

    @JsonValue
    public String json() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    @com.fasterxml.jackson.annotation.JsonCreator
    public static FieldType of(String s) {
        return valueOf(s.toUpperCase(java.util.Locale.ROOT));
    }
}
