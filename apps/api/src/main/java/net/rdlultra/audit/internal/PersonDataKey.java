package net.rdlultra.audit.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Per-person data encryption key, wrapped by the KEK. Destroying it shreds the person's sealed data. */
@Entity
@Table(name = "person_data_key")
class PersonDataKey {

    @Id
    @Column(name = "person_id")
    private UUID personId;

    @Column(name = "wrapped_key")
    private byte[] wrappedKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "destroyed_at")
    private Instant destroyedAt;

    protected PersonDataKey() {
    }

    PersonDataKey(UUID personId, byte[] wrappedKey, Instant createdAt) {
        this.personId = personId;
        this.wrappedKey = wrappedKey;
        this.createdAt = createdAt;
    }

    UUID getPersonId() {
        return personId;
    }

    byte[] getWrappedKey() {
        return wrappedKey;
    }

    boolean isDestroyed() {
        return destroyedAt != null;
    }

    void destroy(Instant at) {
        this.wrappedKey = null;
        this.destroyedAt = at;
    }
}
