package net.rdlultra.communication.internal;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface EmailTemplateRepository extends JpaRepository<EmailTemplate, UUID> {

    @Query("select t from EmailTemplate t where t.code = :code and t.locale = :locale and t.deletedAt is null")
    Optional<EmailTemplate> find(@Param("code") String code, @Param("locale") String locale);

    @Query("select t from EmailTemplate t where t.deletedAt is null order by t.code, t.locale")
    List<EmailTemplate> findAllActive();
}

interface EmailMessageRepository extends JpaRepository<EmailMessage, UUID> {

    @Query("select m from EmailMessage m where m.status = 'PENDING' and m.nextAttemptAt <= :now order by m.nextAttemptAt")
    List<EmailMessage> findDue(@Param("now") Instant now, Pageable pageable);
}

interface EmailCampaignRepository extends JpaRepository<EmailCampaign, UUID> {

    @Query("select c from EmailCampaign c where c.deletedAt is null order by c.createdAt desc")
    org.springframework.data.domain.Page<EmailCampaign> findActive(Pageable pageable);

    @Query("select c.id from EmailCampaign c where c.deletedAt is null and (c.status = 'SENDING' or (c.status = 'SCHEDULED' and c.scheduledAt <= :now))")
    List<UUID> findDue(@Param("now") Instant now);
}
