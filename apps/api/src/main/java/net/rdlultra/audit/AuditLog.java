package net.rdlultra.audit;

import java.util.UUID;

/**
 * Public API of the audit module. Every write in the system records an entry here.
 * Changes touching a person are sealed with that person's data key so a KVKK/GDPR
 * erasure (crypto-shredding) makes them unreadable without rewriting history.
 */
public interface AuditLog {

    void record(AuditEntry entry);

    /** Destroys the person's data key; sealed audit payloads become unreadable. */
    void erasePerson(UUID personId);
}
