package net.rdlultra.identity.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.communication.Mailer;
import net.rdlultra.identity.UserDirectory;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.Locales;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
class UserService implements UserDirectory {

    static final Duration INVITATION_TTL = Duration.ofDays(14);
    static final Duration RESET_TTL = Duration.ofHours(1);
    static final Duration MFA_ENROLMENT_TTL = Duration.ofHours(24);
    /** Account security page of the web panel (apps/web app/[locale]/panel/account/security); security notices link here. */
    static final String ACCOUNT_SECURITY_PATH = "/panel/account/security";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final UserAccountRepository users;
    private final UserTokenRepository tokens;
    private final PasswordEncoder encoder;
    private final Mailer mailer;
    private final AuditLog audit;
    private final Clock clock;
    /** Public base URL: database setting (AppSettings), read at use — environment value only as a first-boot seed. */
    private final net.rdlultra.platform.AppSettings appSettings;

    UserService(UserAccountRepository users, UserTokenRepository tokens, PasswordEncoder encoder, Mailer mailer,
                AuditLog audit, Clock clock, net.rdlultra.platform.AppSettings appSettings) {
        this.users = users;
        this.tokens = tokens;
        this.encoder = encoder;
        this.mailer = mailer;
        this.audit = audit;
        this.clock = clock;
        this.appSettings = appSettings;
    }

    @Override
    public Optional<UserSummary> find(UUID userId) {
        return users.findById(userId).filter(u -> !u.isDeleted()).map(UserAccount::toSummary);
    }

    @Override
    public Optional<UserSummary> findByEmail(String email) {
        return users.findByEmail(email).map(UserAccount::toSummary);
    }

    @Override
    public Optional<UserSummary> findByPerson(UUID personId) {
        return users.findByPersonId(personId).map(UserAccount::toSummary);
    }

    @Override
    @Transactional
    public UserSummary createActive(String email, String displayName, String locale, String rawPassword) {
        if (users.findByEmail(email).isPresent()) {
            throw new DomainException.Conflict("email_taken", email);
        }
        PasswordPolicy.check(rawPassword, email);
        UserAccount u = new UserAccount(email, displayName, Locales.normalize(locale), UserAccount.Status.ACTIVE);
        u.setPassword(encoder.encode(rawPassword), Instant.now(clock));
        users.save(u);
        audit.record(AuditEntry.of("user.create", "UserAccount", u.getId()).withChanges(emailAudit(u.getEmail(), null)));
        return u.toSummary();
    }

    @Override
    @Transactional
    public UserSummary invite(String email, String displayName, String locale, UUID personId) {
        UserAccount u = users.findByEmail(email).orElseGet(() -> {
            UserAccount created = new UserAccount(email, displayName, Locales.normalize(locale), UserAccount.Status.INVITED);
            created.linkPerson(personId);
            users.save(created);
            audit.record(AuditEntry.of("user.invite", "UserAccount", created.getId())
                    .withSubject(personId).withChanges(emailAudit(created.getEmail(), personId)));
            return created;
        });
        if (u.getStatus() == UserAccount.Status.INVITED) {
            issueToken(u, UserToken.Purpose.INVITATION, INVITATION_TTL, "identity.invitation", "auth/invitation");
        }
        return u.toSummary();
    }

    @Override
    @Transactional
    public void linkPerson(UUID userId, UUID personId) {
        UserAccount u = users.findById(userId).orElseThrow(() -> new DomainException.NotFound("UserAccount", userId));
        u.linkPerson(personId);
        audit.record(AuditEntry.of("user.link_person", "UserAccount", userId).withSubject(personId));
    }

    /**
     * Audit payloads carrying an e-mail address must be erasable (M6): with a person subject they are sealed with the
     * person's data key; without one only a hash is kept.
     */
    static Map<String, Object> emailAudit(String email, UUID personId) {
        return personId != null ? Map.of("email", email) : Map.of("emailSha256", Hashing.sha256Hex(email));
    }

    /** KVKK erasure of a person: the linked account is disabled, anonymised and all its sessions end (M6). */
    @Override
    @Transactional
    public void eraseForPerson(UUID personId) {
        users.findByPersonId(personId).ifPresent(u -> {
            u.anonymise(Instant.now(clock));
            tokens.invalidateAll(u.getId());
            audit.record(AuditEntry.of("user.erase", "UserAccount", u.getId()));
        });
    }

    @Transactional
    void requestPasswordReset(String email) {
        users.findByEmail(email)
                .filter(u -> u.getStatus() == UserAccount.Status.ACTIVE)
                .ifPresent(u -> issueToken(u, UserToken.Purpose.PASSWORD_RESET, RESET_TTL,
                        "identity.password_reset", "auth/reset"));
    }

    /** Consumes an invitation or reset token and sets the password. */
    @Transactional
    UserAccount completeWithToken(String rawToken, UserToken.Purpose purpose, String newPassword) {
        Instant now = Instant.now(clock);
        UserToken t = tokens.findByHash(Hashing.sha256Hex(rawToken))
                .filter(x -> x.getPurpose() == purpose && x.usableAt(now))
                .orElseThrow(() -> new DomainException.Invalid("token_invalid", "Token is invalid or expired"));
        UserAccount u = users.findById(t.getUserId()).orElseThrow();
        if (u.getStatus() == UserAccount.Status.DISABLED) {
            throw new DomainException.Forbidden("account_disabled", "Account disabled");
        }
        PasswordPolicy.check(newPassword, u.getEmail());
        u.setPassword(encoder.encode(newPassword), now);
        u.invalidateSessions(now); // M4: a reset ends every existing session
        t.use(now);
        tokens.invalidate(u.getId(), purpose);
        audit.record(AuditEntry.of(purpose == UserToken.Purpose.INVITATION ? "user.activate" : "user.password_reset",
                "UserAccount", u.getId()).withSubject(u.getPersonId()));
        return u;
    }

    /** Changes the password and ends every other session; returns the instant the calling session is renewed at. */
    @Transactional
    Instant changePassword(UUID userId, String current, String next) {
        UserAccount u = users.findById(userId).orElseThrow();
        if (u.getPasswordHash() == null || !encoder.matches(current, u.getPasswordHash())) {
            throw new DomainException.Invalid("password_incorrect", "Current password is incorrect");
        }
        PasswordPolicy.check(next, u.getEmail());
        Instant now = Instant.now(clock);
        u.setPassword(encoder.encode(next), now);
        u.invalidateSessions(now);
        audit.record(AuditEntry.of("user.password_change", "UserAccount", userId).withSubject(u.getPersonId()));
        return now;
    }

    /** Status change by an administrator; leaving ACTIVE ends all sessions (M4). */
    @Transactional
    void changeStatus(UserAccount u, UserAccount.Status status) {
        u.setStatus(status);
        if (status != UserAccount.Status.ACTIVE) {
            u.invalidateSessions(Instant.now(clock));
        }
    }

    /** Administrator MFA reset: secret removed, sessions ended, the user is told by e-mail (M4, M5). */
    @Transactional
    void resetMfa(UserAccount u) {
        u.disableMfa();
        u.invalidateSessions(Instant.now(clock));
        notify(u, "identity.mfa_reset");
    }

    /**
     * MFA enrolment token (M5). E-mailed to the account owner ({@code returnToCaller == false}) or handed to an
     * administrator / the installation operator, who passes it on out of band. Earlier enrolment tokens stay valid
     * until they expire or one of them is used.
     */
    @Override
    @Transactional
    public String issueMfaEnrolmentToken(UUID userId) {
        return issueMfaEnrolmentToken(userId, true);
    }

    @Transactional
    String issueMfaEnrolmentToken(UUID userId, boolean returnToCaller) {
        UserAccount u = users.findById(userId).filter(x -> !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("UserAccount", userId));
        if (returnToCaller) {
            String raw = Ids.newSecretToken();
            Instant now = Instant.now(clock);
            tokens.save(new UserToken(u.getId(), UserToken.Purpose.MFA_ENROLMENT, Hashing.sha256Hex(raw), now,
                    now.plus(MFA_ENROLMENT_TTL)));
            audit.record(AuditEntry.of("user.mfa_enrolment_token", "UserAccount", userId).withSubject(u.getPersonId())
                    .withChanges(Map.of("delivery", "issued")));
            return raw;
        }
        issueToken(u, UserToken.Purpose.MFA_ENROLMENT, MFA_ENROLMENT_TTL, "identity.mfa_enrolment", "panel/security/mfa");
        audit.record(AuditEntry.of("user.mfa_enrolment_token", "UserAccount", userId).withSubject(u.getPersonId())
                .withChanges(Map.of("delivery", "email")));
        return null;
    }

    /** Consumes a valid MFA enrolment token of the user; false when absent, used, expired or someone else's. */
    @Transactional
    boolean consumeMfaEnrolmentToken(UUID userId, String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        Instant now = Instant.now(clock);
        return tokens.findByHash(Hashing.sha256Hex(raw.strip()))
                .filter(t -> t.getPurpose() == UserToken.Purpose.MFA_ENROLMENT && t.getUserId().equals(userId) && t.usableAt(now))
                .map(t -> {
                    t.use(now);
                    return true;
                }).orElse(false);
    }

    /** Security notice to the account owner (MFA enabled / reset). */
    void notify(UserAccount u, String template) {
        mailer.send(template, u.getLocale(), u.getEmail(), Map.of("name", u.getDisplayName(),
                "link", appSettings.publicBaseUrl() + "/" + u.getLocale() + ACCOUNT_SECURITY_PATH,
                "expires", DATE.format(Instant.now(clock).atZone(ZoneId.of("Europe/Istanbul")))));
    }

    /**
     * Issues a one-time token. Earlier tokens of the same purpose stay valid until they expire or one is used
     * (security review L1: a flood of "forgot password" requests must not kill the link the user is about to use);
     * the request budget is enforced by the controllers.
     */
    private void issueToken(UserAccount u, UserToken.Purpose purpose, Duration ttl, String template, String path) {
        String raw = Ids.newSecretToken();
        Instant now = Instant.now(clock);
        Instant expires = now.plus(ttl);
        tokens.save(new UserToken(u.getId(), purpose, Hashing.sha256Hex(raw), now, expires));
        String link = appSettings.publicBaseUrl() + "/" + u.getLocale() + "/" + path + "/" + raw;
        mailer.send(template, u.getLocale(), u.getEmail(), Map.of(
                "name", u.getDisplayName(),
                "link", link,
                "expires", DATE.format(expires.atZone(ZoneId.of("Europe/Istanbul")))));
    }
}
