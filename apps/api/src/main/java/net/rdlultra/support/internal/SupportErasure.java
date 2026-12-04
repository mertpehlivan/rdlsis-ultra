package net.rdlultra.support.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.PeopleEvents;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * KVKK/GDPR erasure of a person also scrubs their support data: tickets they requested (by person, by their
 * user accounts, or by those accounts' e-mail addresses on contact-form tickets) keep only the reference,
 * category, status and dates; requester e-mail, name, subject and text, the requester's messages and every
 * message they authored become a redacted marker. Tracking and verification tokens are removed. Idempotent.
 */
@Component
class SupportErasure {

    static final String REDACTED = "[silindi / erased / silinib]";
    static final String REDACTED_EMAIL = "erased@invalid";

    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    SupportErasure(JdbcTemplate jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @ApplicationModuleListener
    void on(PeopleEvents.PersonErased e) {
        erase(e.personId());
    }

    int erase(UUID personId) {
        List<Map<String, Object>> accounts = jdbc.queryForList("select id, lower(email) as email from user_account where person_id = ?",
                personId);
        List<UUID> users = accounts.stream().map(a -> (UUID) a.get("id")).toList();
        List<String> emails = accounts.stream().map(a -> (String) a.get("email")).filter(java.util.Objects::nonNull).toList();
        String userArr = "{" + String.join(",", users.stream().map(UUID::toString).toList()) + "}";
        String mailArr = "{" + String.join(",", emails.stream().map(m -> "\"" + m.replace("\"", "") + "\"").toList()) + "}";
        List<UUID> tickets = jdbc.queryForList("""
                select id from support_ticket where requester_person_id = ? or requester_user_id = any(?::uuid[])
                  or lower(requester_email) = any(?::text[])""", UUID.class, personId, userArr, mailArr);
        String ticketArr = "{" + String.join(",", tickets.stream().map(UUID::toString).toList()) + "}";
        int t = jdbc.update("""
                update support_ticket set requester_email = ?, requester_name = null, subject = ?, body = ?,
                  requester_person_id = null, tracking_hash = null, tracking_token_sealed = null, verification_hash = null,
                  verification_expires_at = null, updated_at = now() where id = any(?::uuid[])""",
                REDACTED_EMAIL, REDACTED, REDACTED, ticketArr);
        int m = jdbc.update("""
                update support_message set body = ? where (ticket_id = any(?::uuid[]) and author_kind = 'REQUESTER')
                  or author_user_id = any(?::uuid[])""", REDACTED, ticketArr, userArr);
        if (t + m > 0) {
            audit.record(AuditEntry.of("support.erase", "Person", personId).withSubject(personId)
                    .withChanges(Map.of("tickets", t, "messages", m)).withReason("KVKK erasure"));
        }
        return t;
    }
}
