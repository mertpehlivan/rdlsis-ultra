package net.rdlultra.identity.internal;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

interface UserAccountRepository extends JpaRepository<UserAccount, UUID> {

    @Query("select u from UserAccount u where lower(u.email) = lower(:email) and u.deletedAt is null")
    Optional<UserAccount> findByEmail(@Param("email") String email);

    @Query("select u from UserAccount u where u.personId = :p and u.deletedAt is null")
    Optional<UserAccount> findByPersonId(@Param("p") UUID personId);

    @Query("""
            select u from UserAccount u
            where u.deletedAt is null
              and (:q = '' or lower(u.email) like concat('%', :q, '%')
                   or lower(u.displayName) like concat('%', :q, '%'))
            order by u.displayName
            """)
    Page<UserAccount> search(@Param("q") String q, Pageable pageable);
}

interface UserTokenRepository extends JpaRepository<UserToken, UUID> {

    @Query("select t from UserToken t where t.tokenHash = :hash")
    Optional<UserToken> findByHash(@Param("hash") String hash);

    @Modifying
    @Query("update UserToken t set t.usedAt = current_timestamp where t.userId = :userId and t.purpose = :purpose and t.usedAt is null")
    void invalidate(@Param("userId") UUID userId, @Param("purpose") UserToken.Purpose purpose);

    @Modifying
    @Query("update UserToken t set t.usedAt = current_timestamp where t.userId = :userId and t.usedAt is null")
    void invalidateAll(@Param("userId") UUID userId);
}
