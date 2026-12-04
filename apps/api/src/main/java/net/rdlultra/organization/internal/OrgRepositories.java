package net.rdlultra.organization.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface OrgUnitRepository extends JpaRepository<OrgUnit, UUID> {

    @Query("select u from OrgUnit u where u.deletedAt is null order by u.sortOrder, u.slug")
    List<OrgUnit> findAllActive();

    @Query("select u from OrgUnit u where u.slug = :slug and u.deletedAt is null")
    Optional<OrgUnit> findBySlug(@Param("slug") String slug);

    @Query("select count(u) > 0 from OrgUnit u where u.parentId is null and u.deletedAt is null")
    boolean rootExists();

    @Query(value = "select id from org_unit where path <@ cast(:path as ltree) and deleted_at is null", nativeQuery = true)
    List<UUID> subtreeIds(@Param("path") String path);

    @Query(value = "select exists(select 1 from org_unit u, org_unit r where u.id = :unit and r.id = :root and u.path <@ r.path)",
            nativeQuery = true)
    boolean isWithin(@Param("unit") UUID unit, @Param("root") UUID root);

    /** Re-roots a subtree after a move: replaces the old prefix with the new one. */
    @Modifying
    @Query(value = """
            update org_unit set path = cast(:newPrefix as ltree) || subpath(path, nlevel(cast(:oldPrefix as ltree)))
            where path <@ cast(:oldPrefix as ltree) and path <> cast(:oldPrefix as ltree)
            """, nativeQuery = true)
    int rebaseDescendants(@Param("oldPrefix") String oldPrefix, @Param("newPrefix") String newPrefix);

    /** U1: active sibling with the same folded name (root level: parent null). */
    @Query(value = """
            select id from org_unit where deleted_at is null and valid_to is null and name_key = :key
              and coalesce(parent_id, '00000000-0000-0000-0000-000000000000'::uuid)
                = coalesce(cast(:parent as uuid), '00000000-0000-0000-0000-000000000000'::uuid)
              and id <> :self limit 1""", nativeQuery = true)
    List<UUID> findSibling(@Param("parent") String parentId, @Param("key") String nameKey, @Param("self") UUID self);

    @Query("select count(u) from OrgUnit u where u.parentId = :id and u.deletedAt is null")
    long countChildren(@Param("id") UUID id);
}
