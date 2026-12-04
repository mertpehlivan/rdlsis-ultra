package net.rdlultra.shared.records;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.text.Identifiers;
import net.rdlultra.shared.text.Slugs;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Security review H1: shared-record slots (publication authors, project participants…) can no longer be taken over
 * by anyone. A claim links the caller directly only when the slot's name matches one of the person's name variants
 * or the slot's ORCID is the person's ORCID; otherwise it becomes a join request that a confirmed contributor (or a
 * manager acting for the requester) approves. Table {@code record_join_request}; used by scholarly and activities.
 */
@Component
public class JoinRequests {

    public enum Kind { PUBLICATION, CV_RECORD }

    public record Request(UUID id, Instant createdAt, Kind kind, UUID recordId, UUID personId, Integer position,
                          String status, UUID requestedByUser, UUID decidedByUser, Instant decidedAt) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public JoinRequests(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Opens a pending request (idempotent: an existing pending request of the person is returned). */
    public UUID open(Kind kind, UUID recordId, UUID personId, Integer position, UUID requestedByUser) {
        Optional<Request> pending = pending(kind, recordId, personId);
        if (pending.isPresent()) {
            return pending.get().id();
        }
        UUID id = Ids.newId();
        jdbc.update("""
                insert into record_join_request (id, created_at, record_kind, record_id, person_id, position, status,
                  requested_by_user) values (?, ?, ?, ?, ?, ?, 'PENDING', ?)""",
                id, Timestamp.from(Instant.now(clock)), kind.name(), recordId, personId, position, requestedByUser);
        return id;
    }

    public Optional<Request> find(UUID id) {
        return jdbc.query("select * from record_join_request where id = ?", (rs, i) -> map(rs), id).stream().findFirst();
    }

    public Optional<Request> pending(Kind kind, UUID recordId, UUID personId) {
        return jdbc.query("""
                select * from record_join_request where record_kind = ? and record_id = ? and person_id = ?
                and status = 'PENDING'""", (rs, i) -> map(rs), kind.name(), recordId, personId).stream().findFirst();
    }

    /** Pending requests on the given records (the inbox of their contributors). */
    public List<Request> pendingFor(Kind kind, Collection<UUID> recordIds) {
        if (recordIds.isEmpty()) {
            return List.of();
        }
        String ids = "{" + String.join(",", recordIds.stream().map(UUID::toString).toList()) + "}";
        return jdbc.query("""
                select * from record_join_request where record_kind = ? and record_id = any (cast(? as uuid[]))
                and status = 'PENDING' order by created_at""", (rs, i) -> map(rs), kind.name(), ids);
    }

    /** Requests made by (or for) the person. */
    public List<Request> byPerson(Kind kind, UUID personId) {
        return jdbc.query("select * from record_join_request where record_kind = ? and person_id = ? order by created_at desc limit 200",
                (rs, i) -> map(rs), kind.name(), personId);
    }

    public void decide(UUID id, String status, UUID decidedByUser) {
        int n = jdbc.update("""
                update record_join_request set status = ?, decided_by_user = ?, decided_at = ?
                where id = ? and status = 'PENDING'""", status, decidedByUser, Timestamp.from(Instant.now(clock)), id);
        if (n == 0) {
            throw new DomainException.Conflict("join_request_closed", "The request was already decided");
        }
    }

    /**
     * Automatic match: the slot ORCID equals the person's ORCID, or the folded slot name equals one of the person's
     * folded names / bibliographic name variants (initials and transliterations included).
     */
    public static boolean matches(String slotName, String slotOrcid, Collection<String> personNames, String personOrcid) {
        if (slotOrcid != null && personOrcid != null
                && Identifiers.normalizeOrcid(slotOrcid).equals(Identifiers.normalizeOrcid(personOrcid))) {
            return true;
        }
        String key = key(slotName);
        return !key.isEmpty() && personNames.stream().anyMatch(n -> key.equals(key(n)));
    }

    static String key(String name) {
        if (name == null) {
            return "";
        }
        return Slugs.fold(name).replaceAll("[^a-z0-9]+", " ").strip();
    }

    private static Request map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp decided = rs.getTimestamp("decided_at");
        Object pos = rs.getObject("position");
        return new Request(rs.getObject("id", UUID.class), rs.getTimestamp("created_at").toInstant(),
                Kind.valueOf(rs.getString("record_kind")), rs.getObject("record_id", UUID.class),
                rs.getObject("person_id", UUID.class), pos == null ? null : ((Number) pos).intValue(),
                rs.getString("status"), rs.getObject("requested_by_user", UUID.class),
                rs.getObject("decided_by_user", UUID.class), decided == null ? null : decided.toInstant());
    }
}
