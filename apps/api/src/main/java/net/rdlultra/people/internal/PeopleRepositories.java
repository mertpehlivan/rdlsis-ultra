package net.rdlultra.people.internal;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface PersonRepository extends JpaRepository<Person, UUID> {

    @Query("select p from Person p where p.slug = :slug and p.deletedAt is null")
    Optional<Person> findBySlug(@Param("slug") String slug);

    /** Search by folded name text, optionally restricted to people with a membership in given units. */
    @Query(value = """
            select p.* from person p
            where p.deleted_at is null
              and (:q is null or p.search_text like concat('%', :q, '%'))
              and (:anyUnit = false or exists (
                    select 1 from affiliation a where a.person_id = p.id and a.deleted_at is null
                      and a.unit_id in (:units)
                      and (a.end_date is null or a.end_date >= current_date)))
              and (:status is null or p.status = :status)
            order by p.family_name, p.given_name
            """,
            countQuery = """
            select count(*) from person p
            where p.deleted_at is null
              and (:q is null or p.search_text like concat('%', :q, '%'))
              and (:anyUnit = false or exists (
                    select 1 from affiliation a where a.person_id = p.id and a.deleted_at is null
                      and a.unit_id in (:units)
                      and (a.end_date is null or a.end_date >= current_date)))
              and (:status is null or p.status = :status)
            """,
            nativeQuery = true)
    Page<Person> search(@Param("q") String q, @Param("anyUnit") boolean anyUnit, @Param("units") Collection<UUID> units,
                        @Param("status") String status, Pageable pageable);
}

interface AffiliationRepository extends JpaRepository<Affiliation, UUID> {

    @Query("select a from Affiliation a where a.personId = :p and a.deletedAt is null order by a.startDate desc")
    List<Affiliation> findByPerson(@Param("p") UUID personId);

    @Query("select a from Affiliation a where a.unitId = :u and a.deletedAt is null")
    List<Affiliation> findByUnit(@Param("u") UUID unitId);
}

interface AcademicTitleRepository extends JpaRepository<AcademicTitleAward, UUID> {

    @Query("select t from AcademicTitleAward t where t.personId = :p and t.deletedAt is null order by t.conferredOn desc nulls last, t.createdAt desc")
    List<AcademicTitleAward> findByPerson(@Param("p") UUID personId);
}

interface DegreeRepository extends JpaRepository<Degree, UUID> {

    @Query("select d from Degree d where d.personId = :p and d.deletedAt is null order by d.year desc nulls last")
    List<Degree> findByPerson(@Param("p") UUID personId);
}

interface AppointmentRepository extends JpaRepository<AdminAppointment, UUID> {

    @Query("select a from AdminAppointment a where a.personId = :p and a.deletedAt is null order by a.startDate desc")
    List<AdminAppointment> findByPerson(@Param("p") UUID personId);
}

interface PersonIdentifierRepository extends JpaRepository<PersonIdentifier, UUID> {

    @Query("select i from PersonIdentifier i where i.personId = :p and i.deletedAt is null order by i.scheme")
    List<PersonIdentifier> findByPerson(@Param("p") UUID personId);

    @Query("select i from PersonIdentifier i where i.scheme = :s and lower(i.value) = lower(:v) and i.deletedAt is null")
    Optional<PersonIdentifier> findByValue(@Param("s") String scheme, @Param("v") String value);
}

interface EmploymentRepository extends JpaRepository<EmploymentHistory, UUID> {

    @Query("""
            select e from EmploymentHistory e where e.personId = :p and e.deletedAt is null
            order by e.startYear desc nulls last, e.startMonth desc nulls last""")
    List<EmploymentHistory> findByPerson(@Param("p") UUID personId);
}

interface LanguageSkillRepository extends JpaRepository<LanguageSkill, UUID> {

    @Query("select l from LanguageSkill l where l.personId = :p and l.deletedAt is null order by l.nativeSpeaker desc, l.languageCode")
    List<LanguageSkill> findByPerson(@Param("p") UUID personId);
}

interface ResearchAreaRepository extends JpaRepository<ResearchArea, UUID> {

    @Query("select r from ResearchArea r where r.personId = :p and r.deletedAt is null order by r.sortOrder, r.createdAt")
    java.util.List<ResearchArea> findByPerson(@Param("p") UUID personId);
}
