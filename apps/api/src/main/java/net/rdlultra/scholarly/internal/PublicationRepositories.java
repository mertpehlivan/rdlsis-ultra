package net.rdlultra.scholarly.internal;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface PublicationRepository extends JpaRepository<Publication, UUID> {

    @Query(value = """
            select p.* from publication p
            where p.deleted_at is null and exists (
              select 1 from publication_contributor c where c.publication_id = p.id and c.person_id = :person)
            order by p.year desc nulls last, p.created_at desc
            """, countQuery = """
            select count(*) from publication p
            where p.deleted_at is null and exists (
              select 1 from publication_contributor c where c.publication_id = p.id and c.person_id = :person)
            """, nativeQuery = true)
    Page<Publication> findByPerson(@Param("person") UUID personId, Pageable pageable);

    @Query("select p from Publication p where p.publicId = :pid and p.deletedAt is null")
    Optional<Publication> findByPublicId(@Param("pid") String publicId);

    @Query("select count(p) from Publication p where p.recordTypeCode = :type and p.schemaVersion < :v and p.deletedAt is null")
    long countBelow(@Param("type") String type, @Param("v") int version);

    @Query("select p from Publication p where p.recordTypeCode = :type and p.schemaVersion < :v and p.deletedAt is null")
    List<Publication> findBelow(@Param("type") String type, @Param("v") int version, Pageable pageable);
}

interface PublicationIdentifierRepository extends JpaRepository<PublicationIdentifier, UUID> {

    @Query("select i from PublicationIdentifier i where i.scheme = :s and i.value = :v and i.deletedAt is null")
    Optional<PublicationIdentifier> find(@Param("s") String scheme, @Param("v") String value);

    @Query("select i from PublicationIdentifier i where i.publicationId = :p and i.deletedAt is null order by i.scheme")
    List<PublicationIdentifier> findByPublication(@Param("p") UUID publicationId);

    @Modifying
    @Query("update PublicationIdentifier i set i.deletedAt = current_timestamp where i.publicationId = :p and i.scheme = :s and i.deletedAt is null")
    void retire(@Param("p") UUID publicationId, @Param("s") String scheme);
}

interface PublicationContributorRepository extends JpaRepository<PublicationContributor, UUID> {

    @Query("select c from PublicationContributor c where c.publicationId = :p order by c.position")
    List<PublicationContributor> findByPublication(@Param("p") UUID publicationId);

    @Modifying
    @Query("delete from PublicationContributor c where c.publicationId = :p")
    void deleteByPublication(@Param("p") UUID publicationId);
}

interface PublicationRelationRepository extends JpaRepository<PublicationRelation, UUID> {

    @Query("select r from PublicationRelation r where r.fromId = :p or r.toId = :p")
    List<PublicationRelation> findInvolving(@Param("p") UUID publicationId);
}
