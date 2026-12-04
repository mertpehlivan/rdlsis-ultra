package net.rdlultra.scholarly;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Public write API for external sources (MAW). Unlike the researcher form path, the source payload
 * is already structured; manual/admin corrections are never overwritten (PLAN P4) — such fields are
 * reported back as "kept" so they can surface in the override-drift report.
 */
public interface PublicationIngest {

    Optional<UUID> findExisting(Long mawPublicationId, String doi, String wosUt, String scopusEid, String pmid);

    UpsertResult upsert(UUID ownerPersonId, String recordTypeCode, SourcePublication source);

    /** The source no longer returns the work for this person (not a deletion; shown to the researcher). */
    void markRemovedAtSource(UUID publicationId, UUID personId);

    /** Inbox approval when the source did not identify the owner: link the person at an author position. */
    void linkPerson(UUID publicationId, UUID personId, int position);

    /** Batch undo of an auto-apply: removes the person's link (the canonical work stays). */
    void unlinkPerson(UUID publicationId, UUID personId);

    record UpsertResult(UUID publicationId, boolean created, List<String> keptManualFields, boolean ownerLinked) {
    }

    record SourceAuthor(String name, Integer position, String orcid, boolean corresponding, String affiliation,
                        boolean owner) {
    }

    record SourceMetric(String source, String externalId, Integer citations, Integer citationsAlt, boolean active,
                        Instant lastSeenAt, Map<Integer, Integer> citationsByYear) {
    }

    record SourceQuartile(String source, String bestQuartile, Integer metricYear, Integer pubYear, boolean proxyYear,
                          BigDecimal value) {
    }

    record SourcePublication(Long mawPublicationId, String publicationType, Map<String, Object> title, Integer year,
                             String publicationDate, String venue, String volume, String issue, String pages,
                             String language, String doi, String wosUt, String scopusEid, String pmid, String openalexId,
                             String isbn, String issn, Map<String, Object> abstractText, List<String> keywords,
                             String openAccess, String url, boolean retracted, List<Integer> sdgs, BigDecimal fwci,
                             BigDecimal citationPercentile, List<SourceAuthor> authors, List<SourceMetric> metrics,
                             List<SourceQuartile> quartiles, List<String> indexCodes,
                             /* source-reported total author count incl. external authors (null = unknown) */
                             Integer authorCount,
                             /* ISO 3166-1 alpha-2 countries of the work's affiliations (OpenAlex via MAW); null = unknown */
                             List<String> countries) {
    }
}
