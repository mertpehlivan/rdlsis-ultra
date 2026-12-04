package net.rdlultra.setup.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "setup_state")
class SetupState {

    @Id
    private short id = 1;

    @Column(name = "token_hash")
    private String tokenHash;

    @Column(name = "token_created_at")
    private Instant tokenCreatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    SetupState() {
    }

    boolean isCompleted() {
        return completedAt != null;
    }

    void issueToken(String hash, Instant at) {
        this.tokenHash = hash;
        this.tokenCreatedAt = at;
    }

    String getTokenHash() {
        return tokenHash;
    }

    void complete(Instant at) {
        this.completedAt = at;
        this.tokenHash = null;
    }
}
