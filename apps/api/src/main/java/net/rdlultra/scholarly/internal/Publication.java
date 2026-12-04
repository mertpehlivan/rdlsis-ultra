package net.rdlultra.scholarly.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.Ids;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "publication")
class Publication extends BaseEntity {

    enum Visibility { PUBLIC, INSTITUTION, PRIVATE }

    @Column(name = "public_id", nullable = false, updatable = false)
    String publicId = Ids.newPublicId();

    @Column(name = "record_type_code", nullable = false)
    String recordTypeCode;

    @Column(name = "schema_version", nullable = false)
    int schemaVersion;

    @Column(name = "publication_type", nullable = false)
    String publicationType;

    /** {"lang":"tr","tr":"…","en":"…"} — original language + translations with provenance. */
    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    String title;

    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "abstract", columnDefinition = "jsonb")
    String abstractText;

    Short year;

    @Column(name = "publication_date")
    String publicationDate;

    @Column(name = "venue_name")
    String venueName;

    String volume;
    String issue;
    String pages;
    String language;
    String scope;

    @Column(name = "peer_reviewed")
    Boolean peerReviewed;

    @Column(name = "open_access")
    String openAccess;

    String url;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    String[] keywords = new String[0];

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "smallint[]")
    Short[] sdgs = new Short[0];

    @Column(name = "is_retracted", nullable = false)
    boolean retracted;

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    String extra = "{}";

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false)
    Visibility visibility = Visibility.PUBLIC;

    @Column(nullable = false)
    String source = "MANUAL";

    @Column(name = "maw_publication_id")
    Long mawPublicationId;

    /** field → MANUAL | ADMIN | MAW (PLAN P4: manual corrections win over sync). */
    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "field_provenance", nullable = false, columnDefinition = "jsonb")
    String fieldProvenance = "{}";

    @Column(name = "search_text")
    String searchText;

    protected Publication() {
    }

    Publication(String recordTypeCode) {
        this.recordTypeCode = recordTypeCode;
    }
}

@Entity
@Table(name = "publication_identifier")
class PublicationIdentifier {

    @Id
    UUID id = Ids.newId();

    @Column(name = "publication_id", nullable = false)
    UUID publicationId;

    @Column(nullable = false)
    String scheme;

    @Column(nullable = false)
    String value;

    @Column(name = "deleted_at")
    Instant deletedAt;

    protected PublicationIdentifier() {
    }

    PublicationIdentifier(UUID publicationId, String scheme, String value) {
        this.publicationId = publicationId;
        this.scheme = scheme;
        this.value = value;
    }
}

@Entity
@Table(name = "publication_contributor")
class PublicationContributor {

    enum InstitutionMatch { UNKNOWN, MATCHED, NOT_MATCHED, CONFIRMED, REJECTED }

    @Id
    UUID id = Ids.newId();

    @Column(name = "publication_id", nullable = false)
    UUID publicationId;

    @Column(nullable = false)
    int position;

    @Column(nullable = false)
    String name;

    @Column(name = "person_id")
    UUID personId;

    String orcid;
    String role;

    @Column(name = "is_corresponding", nullable = false)
    boolean corresponding;

    @Column(name = "affiliation_text")
    String affiliationText;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "institution_match", nullable = false)
    InstitutionMatch institutionMatch = InstitutionMatch.UNKNOWN;

    @Column(nullable = false)
    boolean confirmed;

    protected PublicationContributor() {
    }

    PublicationContributor(UUID publicationId, int position, String name) {
        this.publicationId = publicationId;
        this.position = position;
        this.name = name;
    }
}

@Entity
@Table(name = "publication_relation")
class PublicationRelation {

    enum Kind { VERSION_OF, CORRECTION_OF, RETRACTION_OF, PART_OF, DATA_FOR, TRANSLATION_OF }

    @Id
    UUID id = Ids.newId();

    @Column(name = "from_id", nullable = false)
    UUID fromId;

    @Column(name = "to_id", nullable = false)
    UUID toId;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false)
    Kind kind;

    @Column(name = "created_at", nullable = false)
    Instant createdAt;

    @Column(name = "created_by")
    UUID createdBy;

    protected PublicationRelation() {
    }

    PublicationRelation(UUID fromId, UUID toId, Kind kind, UUID createdBy) {
        this.fromId = fromId;
        this.toId = toId;
        this.kind = kind;
        this.createdAt = Instant.now();
        this.createdBy = createdBy;
    }
}
