package net.rdlultra.audit.internal;

import jakarta.servlet.http.HttpServletRequest;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.crypto.Aead;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
class AuditLogService implements AuditLog {

    private static final String KEY_PURPOSE = "person-data-key";

    private final AuditEventRepository events;
    private final PersonDataKeyRepository keys;
    private final MasterKey masterKey;
    private final Clock clock;

    AuditLogService(AuditEventRepository events, PersonDataKeyRepository keys, MasterKey masterKey, Clock clock) {
        this.events = events;
        this.keys = keys;
        this.masterKey = masterKey;
        this.clock = clock;
    }

    /** Joins the caller's transaction so the audit row commits or rolls back with the change. */
    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void record(AuditEntry entry) {
        String plain = null;
        byte[] sealed = null;
        if (entry.changes() != null && !entry.changes().isEmpty()) {
            String json = Json.write(entry.changes());
            if (entry.subjectPersonId() != null) {
                byte[] dek = dataKeyFor(entry.subjectPersonId());
                sealed = dek == null ? null : Aead.encrypt(dek, json.getBytes(StandardCharsets.UTF_8),
                        entry.subjectPersonId().toString().getBytes(StandardCharsets.UTF_8));
            } else {
                plain = json;
            }
        }
        UUID actor = CurrentUser.id().orElse(null);
        events.save(new AuditEvent(Instant.now(clock), actor, null, entry.action(), entry.entityType(),
                entry.entityId(), entry.subjectPersonId(), plain, sealed, entry.reason(), clientIp()));
    }

    @Override
    @Transactional
    public void erasePerson(UUID personId) {
        keys.findById(personId).ifPresent(k -> k.destroy(Instant.now(clock)));
        record(new AuditEntry("person.erase", "Person", personId.toString(), null, null, "KVKK erasure"));
    }

    /** Decrypts a sealed payload; empty when the key has been destroyed. */
    Optional<Map<String, Object>> openChanges(AuditEvent e) {
        if (e.getChanges() != null) {
            return Optional.of(Json.read(e.getChanges(), Map.class));
        }
        if (e.getChangesSealed() == null || e.getSubjectPersonId() == null) {
            return Optional.empty();
        }
        return keys.findById(e.getSubjectPersonId())
                .filter(k -> !k.isDestroyed())
                .map(k -> {
                    byte[] dek = masterKey.open(k.getWrappedKey(), KEY_PURPOSE);
                    byte[] plain = Aead.decrypt(dek, e.getChangesSealed(),
                            e.getSubjectPersonId().toString().getBytes(StandardCharsets.UTF_8));
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = Json.read(new String(plain, StandardCharsets.UTF_8), Map.class);
                    return m;
                });
    }

    private byte[] dataKeyFor(UUID personId) {
        PersonDataKey k = keys.findById(personId).orElseGet(() -> keys.save(
                new PersonDataKey(personId, masterKey.seal(Aead.newKey(), KEY_PURPOSE), Instant.now(clock))));
        return k.isDestroyed() ? null : masterKey.open(k.getWrappedKey(), KEY_PURPOSE);
    }

    private static String clientIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest req = attrs.getRequest();
            return req.getRemoteAddr();
        }
        return null;
    }
}
