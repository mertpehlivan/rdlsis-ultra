package net.rdlultra.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import net.rdlultra.access.AccessService;
import net.rdlultra.access.Grant;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private static final String PENDING_MFA = "rdlultra.pendingMfaUser";
    /** Session attribute: epoch millis of authentication, compared with {@code user_account.sessions_valid_from}. */
    static final String AUTHENTICATED_AT = "rdlultra.authenticatedAt";
    /** Constant-time stand-in so that unknown accounts cost one bcrypt comparison too (L3). */
    private final String dummyHash;
    private static final String MFA_PURPOSE = "mfa-secret";

    private final UserAccountRepository users;
    private final UserService userService;
    private final PasswordEncoder encoder;
    private final LoginThrottle throttle;
    private final TotpService totp;
    private final MasterKey masterKey;
    private final AccessService access;
    private final SecurityContextRepository contextRepository;
    private final AuditLog audit;
    private final Clock clock;
    private final net.rdlultra.platform.AppSettings settings;
    @org.springframework.beans.factory.annotation.Value("${app.security.require-mfa-for-privileged:true}")
    private boolean mfaRequired;

    AuthController(UserAccountRepository users, UserService userService, PasswordEncoder encoder,
                   LoginThrottle throttle, TotpService totp, MasterKey masterKey, AccessService access,
                   SecurityContextRepository contextRepository, AuditLog audit, Clock clock,
                   net.rdlultra.platform.AppSettings settings) {
        this.users = users;
        this.userService = userService;
        this.encoder = encoder;
        this.dummyHash = encoder.encode(java.util.UUID.randomUUID().toString());
        this.throttle = throttle;
        this.totp = totp;
        this.masterKey = masterKey;
        this.access = access;
        this.contextRepository = contextRepository;
        this.audit = audit;
        this.clock = clock;
        this.settings = settings;
    }

    record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {
    }

    record LoginResult(String status) {
    }

    record MfaCode(@NotBlank String code) {
    }

    record ForgotRequest(@NotBlank @Email String email) {
    }

    record TokenPasswordRequest(@NotBlank String token, @NotBlank String password) {
    }

    record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {
    }

    record MfaSetup(String secret, String otpauthUri) {
    }

    /** Password re-authentication; {@code enrolmentToken} is required for privileged accounts (M5). */
    record MfaSetupRequest(@NotBlank String password, String enrolmentToken) {
    }

    record PasswordConfirm(@NotBlank String password) {
    }

    record GrantView(String permission, UUID scopeUnitId) {
    }

    /**
     * @param mfaSetupRequired the account must set up MFA (privileged permissions, or every account under MFA policy
     *                         {@code all})
     * @param mfaTokenRequired setting up MFA needs an enrolment token (privileged accounts only, M5)
     */
    record Me(boolean authenticated, UUID id, String email, String displayName, String locale, UUID personId,
              boolean mfaEnabled, boolean mfaVerified, boolean mfaSetupRequired, boolean mfaTokenRequired,
              List<GrantView> grants) {
        static Me anonymous() {
            return new Me(false, null, null, null, null, null, false, false, false, false, List.of());
        }
    }

    /** Ensures the XSRF-TOKEN cookie exists before the first unsafe request. */
    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName());
    }

    @PostMapping("/login")
    @Transactional
    LoginResult login(@Valid @RequestBody LoginRequest in, HttpServletRequest req, HttpServletResponse res) {
        String ip = req.getRemoteAddr();
        throttle.checkAllowed(in.email(), ip);
        UserAccount u = users.findByEmail(in.email()).orElse(null);
        // always one bcrypt comparison, whether or not the account exists (no timing-based enumeration, L3)
        boolean passwordOk = encoder.matches(in.password(),
                u != null && u.getPasswordHash() != null ? u.getPasswordHash() : dummyHash);
        boolean ok = passwordOk && u != null && u.getStatus() == UserAccount.Status.ACTIVE && u.getPasswordHash() != null;
        if (!ok) {
            throttle.recordFailure(in.email(), ip);
            audit.record(AuditEntry.of("auth.login_failed", "UserAccount", u == null ? null : u.getId()));
            throw new DomainException.Invalid("invalid_credentials", "Invalid e-mail or password");
        }
        throttle.reset(in.email());
        if (u.isMfaEnabled()) {
            HttpSession session = req.getSession(true);
            req.changeSessionId();
            session.setAttribute(PENDING_MFA, u.getId().toString()); // plain JSON value (session serializer)
            return new LoginResult("MFA_REQUIRED");
        }
        establish(u, false, req, res);
        return new LoginResult("AUTHENTICATED");
    }

    @PostMapping("/mfa/verify")
    @Transactional
    LoginResult verifyMfa(@Valid @RequestBody MfaCode in, HttpServletRequest req, HttpServletResponse res) {
        HttpSession session = req.getSession(false);
        Object pendingAttr = session == null ? null : session.getAttribute(PENDING_MFA);
        UUID pending = pendingAttr == null ? null : UUID.fromString(pendingAttr.toString());
        if (pending == null) {
            throw new DomainException.Invalid("mfa_not_pending", "No MFA challenge in progress");
        }
        UserAccount u = users.findById(pending).orElseThrow();
        throttle.checkAllowed(u.getEmail(), req.getRemoteAddr());
        if (u.getStatus() != UserAccount.Status.ACTIVE || u.getMfaSecretSealed() == null) {
            session.removeAttribute(PENDING_MFA);
            throw new DomainException.Invalid("mfa_not_pending", "No MFA challenge in progress");
        }
        String secret = masterKey.openString(u.getMfaSecretSealed(), MFA_PURPOSE);
        long step = totp.matchStep(secret, in.code(), u.getMfaLastStep());
        if (step == TotpService.NO_MATCH) {
            throttle.recordFailure(u.getEmail(), req.getRemoteAddr());
            throw new DomainException.Invalid("mfa_invalid", "Invalid verification code");
        }
        u.acceptTotpStep(step); // a code is accepted once (L2)
        session.removeAttribute(PENDING_MFA);
        establish(u, true, req, res);
        return new LoginResult("AUTHENTICATED");
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s != null) {
            s.invalidate();
        }
        SecurityContextHolder.clearContext();
    }

    @GetMapping("/me")
    Me me() {
        return CurrentUser.get().map(p -> {
            UserAccount u = users.findById(p.userId()).orElse(null);
            if (u == null) {
                return Me.anonymous();
            }
            List<GrantView> grants = access.grantsOf(p.userId()).stream()
                    .map((Grant g) -> new GrantView(g.permission().code(), g.scopeUnitId()))
                    .sorted((a, b) -> a.permission().compareTo(b.permission()))
                    .toList();
            boolean privileged = mfaRequired && access.requiresMfa(p.userId());
            boolean setupRequired = !u.isMfaEnabled() && (privileged || settings.general().mfaForAll());
            return new Me(true, u.getId(), u.getEmail(), u.getDisplayName(), u.getLocale(), u.getPersonId(),
                    u.isMfaEnabled(), p.mfaVerified(), setupRequired, !u.isMfaEnabled() && privileged, grants);
        }).orElse(Me.anonymous());
    }

    @PostMapping("/password/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void forgot(@Valid @RequestBody ForgotRequest in, HttpServletRequest req) {
        throttle.checkBudget("forgot", req.getRemoteAddr(), in.email()); // L1
        userService.requestPasswordReset(in.email()); // always 202: no account enumeration
    }

    @PostMapping("/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@Valid @RequestBody TokenPasswordRequest in, HttpServletRequest req) {
        throttle.checkBudget("token", req.getRemoteAddr(), null);
        userService.completeWithToken(in.token(), UserToken.Purpose.PASSWORD_RESET, in.password());
    }

    @PostMapping("/invitation/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acceptInvitation(@Valid @RequestBody TokenPasswordRequest in, HttpServletRequest req) {
        throttle.checkBudget("token", req.getRemoteAddr(), null);
        userService.completeWithToken(in.token(), UserToken.Purpose.INVITATION, in.password());
    }

    /** Ends every other session of the user (M4); the calling session stays signed in. */
    @PostMapping("/password/change")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@Valid @RequestBody ChangePasswordRequest in, HttpServletRequest req) {
        Instant at = userService.changePassword(CurrentUser.require().userId(), in.currentPassword(), in.newPassword());
        HttpSession s = req.getSession(false);
        if (s != null) {
            s.setAttribute(AUTHENTICATED_AT, at.toEpochMilli());
        }
    }

    record Preferences(@NotBlank String locale) {
    }

    @PutMapping("/me/preferences")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void preferences(@Valid @RequestBody Preferences in) {
        UserAccount u = users.findById(CurrentUser.require().userId()).orElseThrow();
        if (!net.rdlultra.shared.domain.Locales.isSupported(in.locale())) {
            throw new DomainException.Invalid("unsupported_locale", in.locale());
        }
        u.updateProfile(u.getDisplayName(), in.locale());
        audit.record(AuditEntry.of("user.preferences", "UserAccount", u.getId()).withChanges(Map.of("locale", in.locale())));
    }

    /**
     * E-mails a one-time MFA enrolment token to the account address (M5). Needed by accounts holding privileged
     * permissions: a stolen password alone must not be enough to bind the attacker's authenticator.
     */
    @PostMapping("/mfa/enrolment-token")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    void mfaEnrolmentToken(@Valid @RequestBody PasswordConfirm in, HttpServletRequest req) {
        UserAccount u = reauthenticate(in.password(), req);
        if (u.isMfaEnabled()) {
            throw new DomainException.Conflict("mfa_already_enabled", "MFA already enabled");
        }
        throttle.checkBudget("mfa-enrol", req.getRemoteAddr(), u.getEmail());
        userService.issueMfaEnrolmentToken(u.getId(), false);
    }

    /**
     * Stages a new TOTP secret. Requires the current password; privileged accounts (MFA mandatory) additionally need
     * an enrolment token from their mailbox, an administrator or the installation setup (M5).
     */
    @PostMapping("/mfa/setup")
    @Transactional
    MfaSetup mfaSetup(@Valid @RequestBody MfaSetupRequest in, HttpServletRequest req) {
        UserAccount u = reauthenticate(in.password(), req);
        if (u.isMfaEnabled()) {
            throw new DomainException.Conflict("mfa_already_enabled", "MFA already enabled");
        }
        if (mfaRequired && access.requiresMfa(u.getId())) {
            if (in.enrolmentToken() == null || in.enrolmentToken().isBlank()) {
                throw new DomainException.Forbidden("mfa_enrolment_token_required",
                        "Privileged accounts need an MFA enrolment token (e-mailed or issued by an administrator)");
            }
            if (!userService.consumeMfaEnrolmentToken(u.getId(), in.enrolmentToken())) {
                throttle.recordFailure(u.getEmail(), req.getRemoteAddr());
                throw new DomainException.Invalid("mfa_enrolment_token_invalid", "Enrolment token is invalid or expired");
            }
        }
        String secret = totp.newSecret();
        u.stageMfaSecret(masterKey.sealString(secret, MFA_PURPOSE));
        return new MfaSetup(secret, totp.otpauthUri(secret, u.getEmail(), "RDL Ultra"));
    }

    @PostMapping("/mfa/enable")
    @Transactional
    LoginResult mfaEnable(@Valid @RequestBody MfaCode in, HttpServletRequest req, HttpServletResponse res) {
        UserAccount u = users.findById(CurrentUser.require().userId()).orElseThrow();
        if (u.getMfaSecretSealed() == null) {
            throw new DomainException.Invalid("mfa_not_staged", "Start MFA setup first");
        }
        long step = totp.matchStep(masterKey.openString(u.getMfaSecretSealed(), MFA_PURPOSE), in.code(), null);
        if (step == TotpService.NO_MATCH) {
            throw new DomainException.Invalid("mfa_invalid", "Invalid verification code");
        }
        u.enableMfa();
        u.acceptTotpStep(step);
        audit.record(AuditEntry.of("user.mfa_enable", "UserAccount", u.getId()).withSubject(u.getPersonId()));
        userService.notify(u, "identity.mfa_enabled");
        establish(u, true, req, res);
        return new LoginResult("AUTHENTICATED");
    }

    private UserAccount reauthenticate(String password, HttpServletRequest req) {
        UserAccount u = users.findById(CurrentUser.require().userId()).orElseThrow();
        throttle.checkAllowed(u.getEmail(), req.getRemoteAddr());
        if (u.getPasswordHash() == null || !encoder.matches(password, u.getPasswordHash())) {
            throttle.recordFailure(u.getEmail(), req.getRemoteAddr());
            throw new DomainException.Invalid("password_incorrect", "Current password is incorrect");
        }
        return u;
    }

    private void establish(UserAccount u, boolean mfaVerified, HttpServletRequest req, HttpServletResponse res) {
        req.getSession(true);
        req.changeSessionId();
        // session idle lifetime: application setting (Sistem → Yapılandırma), applied from the next sign-in on
        req.getSession().setMaxInactiveInterval(settings.general().sessionIdleMinutes() * 60);
        req.getSession().setAttribute(AUTHENTICATED_AT, Instant.now(clock).toEpochMilli());
        UltraPrincipal principal = new UltraPrincipal(u.getId(), u.getEmail(), u.getDisplayName(), u.getLocale(),
                u.getPersonId(), mfaVerified);
        var auth = UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.setContext(ctx);
        contextRepository.saveContext(ctx, req, res);
        u.recordLogin(Instant.now(clock));
        audit.record(AuditEntry.of("auth.login", "UserAccount", u.getId()));
    }
}
