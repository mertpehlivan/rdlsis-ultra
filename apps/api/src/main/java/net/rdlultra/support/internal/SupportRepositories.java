package net.rdlultra.support.internal;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface SupportTicketRepository extends JpaRepository<SupportTicket, UUID> {

    @Query("select t from SupportTicket t where t.requesterUserId = :u and t.deletedAt is null order by t.createdAt desc")
    Page<SupportTicket> findByRequester(@Param("u") UUID userId, Pageable pageable);

    @Query("select t from SupportTicket t where t.verificationHash = :h and t.deletedAt is null")
    Optional<SupportTicket> findByVerificationHash(@Param("h") String hash);

    @Query("select t from SupportTicket t where t.trackingHash = :h and t.deletedAt is null")
    Optional<SupportTicket> findByTrackingHash(@Param("h") String hash);
}

interface SupportMessageRepository extends JpaRepository<SupportMessage, UUID> {

    @Query("select m from SupportMessage m where m.ticketId = :t order by m.createdAt, m.id")
    List<SupportMessage> findByTicket(@Param("t") UUID ticketId);
}
