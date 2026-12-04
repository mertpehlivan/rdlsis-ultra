package net.rdlultra.identity.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import net.rdlultra.identity.UserDirectory.UserSummary;
import net.rdlultra.shared.domain.BaseEntity;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Entity
@Table(name = "user_account")
class UserAccount extends BaseEntity {

    enum Status { INVITED, ACTIVE, DISABLED }

    @Column(nullable = false)
    private String email;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    @Column(name = "password_hash")
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(nullable = false)
    private String locale;

    @Column(name = "person_id")
    private UUID personId;

    @Column(name = "mfa_secret_sealed")
    private byte[] mfaSecretSealed;

    @Column(name = "mfa_enabled", nullable = false)
    private boolean mfaEnabled;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "password_changed_at")
    private Instant passwordChangedAt;

    /** Sessions authenticated before this instant are rejected (disable, password reset/change, MFA reset, erasure). */
    @Column(name = "sessions_valid_from")
    private Instant sessionsValidFrom;

    /** Last accepted TOTP time step; a code of the same or an older step is refused (replay). */
    @Column(name = "mfa_last_step")
    private Long mfaLastStep;

    protected UserAccount() {
    }

    UserAccount(String email, String displayName, String locale, Status status) {
        this.email = normalizeEmail(email);
        this.displayName = displayName.strip();
        this.locale = locale;
        this.status = status;
    }

    static String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    void setPassword(String hash, Instant at) {
        this.passwordHash = hash;
        this.passwordChangedAt = at;
        if (status == Status.INVITED) {
            this.status = Status.ACTIVE;
        }
    }

    void recordLogin(Instant at) {
        this.lastLoginAt = at;
    }

    void stageMfaSecret(byte[] sealed) {
        this.mfaSecretSealed = sealed;
        this.mfaEnabled = false;
    }

    void enableMfa() {
        this.mfaEnabled = true;
    }

    void disableMfa() {
        this.mfaEnabled = false;
        this.mfaSecretSealed = null;
        this.mfaLastStep = null;
    }

    void acceptTotpStep(long step) {
        this.mfaLastStep = step;
    }

    Long getMfaLastStep() {
        return mfaLastStep;
    }

    /** Ends every session authenticated before {@code at}. */
    void invalidateSessions(Instant at) {
        this.sessionsValidFrom = at;
    }

    Instant getSessionsValidFrom() {
        return sessionsValidFrom;
    }

    /** KVKK erasure of the linked person: the account is disabled and stripped of personal data. */
    void anonymise(Instant at) {
        this.email = "erased-" + getId() + "@invalid";
        this.displayName = "—";
        this.passwordHash = null;
        this.mfaSecretSealed = null;
        this.mfaEnabled = false;
        this.mfaLastStep = null;
        this.status = Status.DISABLED;
        this.sessionsValidFrom = at;
        markDeleted(at);
    }

    void setStatus(Status status) {
        this.status = status;
    }

    void updateProfile(String displayName, String locale) {
        this.displayName = displayName.strip();
        this.locale = locale;
    }

    void linkPerson(UUID personId) {
        this.personId = personId;
    }

    UserSummary toSummary() {
        return new UserSummary(getId(), email, displayName, locale, status.name(), personId, mfaEnabled);
    }

    String getEmail() {
        return email;
    }

    String getDisplayName() {
        return displayName;
    }

    String getPasswordHash() {
        return passwordHash;
    }

    Status getStatus() {
        return status;
    }

    String getLocale() {
        return locale;
    }

    UUID getPersonId() {
        return personId;
    }

    byte[] getMfaSecretSealed() {
        return mfaSecretSealed;
    }

    boolean isMfaEnabled() {
        return mfaEnabled;
    }

    Instant getLastLoginAt() {
        return lastLoginAt;
    }
}
