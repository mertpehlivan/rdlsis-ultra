package net.rdlultra.records;

import net.rdlultra.shared.domain.LocalizedText;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Public API of the form engine. Every write path (UI, import, MAW) validates through
 * {@link #validate} — rdl-sis had no server-side validation at all.
 */
public interface RecordForms {

    Optional<RecordTypeInfo> type(String code);

    List<RecordTypeInfo> types();

    Optional<PublishedForm> published(String recordTypeCode);

    /**
     * Validates and normalises a record payload against the published form of its type.
     * Normalised values are canonical (trimmed strings, lower-case DOI, ISO dates, decimal money).
     */
    ValidationResult validate(String recordTypeCode, Map<String, Object> data);

    /** Record type an imported work of this publication type is stored under (source_mapping, then fallback). */
    Optional<String> recordTypeForPublicationType(String publicationTypeCode);

    record RecordTypeInfo(String code, CoreKind coreKind, String groupCode, LocalizedText name,
                          LocalizedText description, int sortOrder, boolean active, Map<String, Object> cardTemplate,
                          Map<String, Object> yoksisMapping, String region, Map<String, Object> sourceMapping) {
    }

    record PublishedForm(String recordTypeCode, int schemaVersion, FormSchema schema) {
    }

    record FieldError(String path, String code) {
    }

    /**
     * @param core  normalised values bound to core columns (by core field name)
     * @param extra normalised institution-specific values (stored in {@code extra} jsonb)
     */
    record ValidationResult(int schemaVersion, List<FieldError> errors, Map<String, Object> core,
                            Map<String, Object> extra) {
        public boolean valid() {
            return errors.isEmpty();
        }
    }
}
