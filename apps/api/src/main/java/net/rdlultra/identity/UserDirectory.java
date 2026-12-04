package net.rdlultra.identity;

import java.util.Optional;
import java.util.UUID;

/** Public API of the identity module. */
public interface UserDirectory {

    Optional<UserSummary> find(UUID userId);

    Optional<UserSummary> findByEmail(String email);

    Optional<UserSummary> findByPerson(UUID personId);

    /** Creates an active account with a password (used by installation setup). */
    UserSummary createActive(String email, String displayName, String locale, String rawPassword);

    /** Creates an invited account and e-mails an activation link. Idempotent per e-mail. */
    UserSummary invite(String email, String displayName, String locale, UUID personId);

    void linkPerson(UUID userId, UUID personId);

    /** KVKK erasure: disables and anonymises the account linked to the person and ends its sessions. */
    void eraseForPerson(UUID personId);

    /** One-time MFA enrolment token handed to the caller (installation setup for the first administrator). */
    String issueMfaEnrolmentToken(UUID userId);

    record UserSummary(UUID id, String email, String displayName, String locale, String status, UUID personId,
                       boolean mfaEnabled) {
    }
}
