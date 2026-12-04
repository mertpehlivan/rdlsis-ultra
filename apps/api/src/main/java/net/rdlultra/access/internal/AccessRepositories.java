package net.rdlultra.access.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface RoleRepository extends JpaRepository<Role, UUID> {

    @Query("select r from Role r where r.code = :code and r.deletedAt is null")
    Optional<Role> findByCode(@Param("code") String code);

    @Query("select r from Role r where r.code in :codes and r.deletedAt is null")
    List<Role> findByCodes(@Param("codes") Collection<String> codes);

    @Query("select r from Role r where r.deletedAt is null order by r.code")
    List<Role> findAllActive();
}

interface RoleAssignmentRepository extends JpaRepository<RoleAssignment, UUID> {

    @Query("select a from RoleAssignment a where a.userId = :userId and a.deletedAt is null")
    List<RoleAssignment> findByUser(@Param("userId") UUID userId);

    @Query("select a from RoleAssignment a where a.roleCode in :codes and a.deletedAt is null")
    List<RoleAssignment> findByRoles(@Param("codes") Collection<String> codes);

    @Query("select a from RoleAssignment a where a.sourceRef = :ref and a.deletedAt is null")
    List<RoleAssignment> findBySourceRef(@Param("ref") UUID ref);
}
