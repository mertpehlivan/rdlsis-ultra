package net.rdlultra.identity.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.identity.UserDirectory.UserSummary;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.web.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Account administration. Security review M2: accounts are not unit-scoped (one account may hold roles anywhere),
 * so every endpoint here requires {@code identity.users.manage} granted institution-wide — a unit-scoped grant does
 * not open them. Scoped user creation goes through {@code PeopleAdminController.invite} (people scope check).
 */
@RestController
@RequestMapping("/api/v1/admin/users")
class UserAdminController {

    private final UserAccountRepository users;
    private final UserService service;
    private final AuditLog audit;

    UserAdminController(UserAccountRepository users, UserService service, AuditLog audit) {
        this.users = users;
        this.service = service;
        this.audit = audit;
    }

    record UserView(UUID id, long version, String email, String displayName, String locale, String status,
                    UUID personId, boolean mfaEnabled, Instant lastLoginAt) {
        static UserView of(UserAccount u) {
            return new UserView(u.getId(), u.getVersion(), u.getEmail(), u.getDisplayName(), u.getLocale(),
                    u.getStatus().name(), u.getPersonId(), u.isMfaEnabled(), u.getLastLoginAt());
        }
    }

    record InviteRequest(@NotBlank @Email String email, @NotBlank @Size(max = 200) String displayName,
                         String locale, UUID personId) {
    }

    record UpdateRequest(@NotBlank @Size(max = 200) String displayName, @NotBlank String locale,
                         @NotNull UserAccount.Status status, @NotNull Long version) {
    }

    record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    /** Lightweight id -> name lookup for audit and assignment screens. */
    record UserRef(UUID id, String email, String displayName) {
    }

    @GetMapping("/lookup")
    @PreAuthorize("hasPermission('institution', 'identity.users.manage') or hasPermission('institution', 'audit.view')")
    List<UserRef> lookup(@RequestParam List<UUID> ids) {
        return users.findAllById(ids.stream().limit(200).toList()).stream()
                .map(u -> new UserRef(u.getId(), u.getEmail(), u.getDisplayName())).toList();
    }

    record BulkStatusRequest(@NotNull List<UUID> ids, @NotNull UserAccount.Status status, @NotBlank String reason) {
    }

    @GetMapping
    @PreAuthorize("hasPermission('institution', 'identity.users.manage')")
    PageResponse<UserView> list(@RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
                                @RequestParam(defaultValue = "50") int size) {
        String query = q == null ? "" : q.strip().toLowerCase(java.util.Locale.ROOT);
        return PageResponse.of(users.search(query, PageRequest.of(page, Math.min(size, 200))), UserView::of);
    }

    @PostMapping("/invite")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission('institution', 'identity.users.manage')")
    UserSummary invite(@Valid @RequestBody InviteRequest in) {
        return service.invite(in.email(), in.displayName(), in.locale() == null ? Locales.TR : in.locale(), in.personId());
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasPermission('institution', 'identity.users.manage')")
    @Transactional
    UserView update(@PathVariable UUID id, @Valid @RequestBody UpdateRequest in) {
        UserAccount u = load(id);
        if (u.getVersion() != in.version()) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        Map<String, Object> changes = Map.of(
                "displayName", List.of(u.getDisplayName(), in.displayName()),
                "status", List.of(u.getStatus().name(), in.status().name()));
        u.updateProfile(in.displayName(), Locales.normalize(in.locale()));
        if (in.status() == UserAccount.Status.INVITED && u.getStatus() != UserAccount.Status.INVITED) {
            throw new DomainException.Invalid("status_not_assignable", "INVITED");
        }
        if (in.status() != UserAccount.Status.INVITED) {
            service.changeStatus(u, in.status());
        }
        audit.record(AuditEntry.of("user.update", "UserAccount", id).withSubject(u.getPersonId()).withChanges(changes));
        return UserView.of(u);
    }

    @PostMapping("/bulk-status")
    @PreAuthorize("hasPermission('institution', 'identity.users.manage')")
    @Transactional
    Map<String, Integer> bulkStatus(@Valid @RequestBody BulkStatusRequest in) {
        if (in.status() == UserAccount.Status.INVITED) {
            throw new DomainException.Invalid("status_not_assignable", "INVITED");
        }
        int n = 0;
        for (UUID id : in.ids()) {
            UserAccount u = load(id);
            service.changeStatus(u, in.status());
            audit.record(AuditEntry.of("user.status", "UserAccount", id).withSubject(u.getPersonId())
                    .withChanges(Map.of("status", in.status().name())).withReason(in.reason()));
            n++;
        }
        return Map.of("updated", n);
    }

    @PostMapping("/{id}/reset-mfa")
    @PreAuthorize("hasPermission('institution', 'identity.users.manage')")
    @Transactional
    void resetMfa(@PathVariable UUID id, @Valid @RequestBody ReasonRequest in) {
        UserAccount u = load(id);
        service.resetMfa(u);
        audit.record(AuditEntry.of("user.mfa_reset", "UserAccount", id).withSubject(u.getPersonId()).withReason(in.reason()));
    }

    record EnrolmentTokenView(String token, Instant expiresAt) {
    }

    /**
     * Administrator-issued MFA enrolment token (M5) for users who cannot receive the e-mailed one. Shown once;
     * the administrator hands it over out of band. Audited.
     */
    @PostMapping("/{id}/mfa-enrolment-token")
    @PreAuthorize("hasPermission('institution', 'identity.users.manage')")
    @Transactional
    EnrolmentTokenView mfaEnrolmentToken(@PathVariable UUID id) {
        UserAccount u = load(id);
        if (u.isMfaEnabled()) {
            throw new DomainException.Conflict("mfa_already_enabled", "MFA already enabled");
        }
        String token = service.issueMfaEnrolmentToken(id, true);
        return new EnrolmentTokenView(token, Instant.now().plus(UserService.MFA_ENROLMENT_TTL));
    }

    @PostMapping("/{id}/send-reset-link")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("hasPermission('institution', 'identity.users.manage')")
    void sendResetLink(@PathVariable UUID id) {
        UserAccount u = load(id);
        if (u.getStatus() == UserAccount.Status.DISABLED) {
            throw new DomainException.Conflict("account_disabled", "Account is disabled");
        }
        if (u.getStatus() == UserAccount.Status.INVITED) {
            service.invite(u.getEmail(), u.getDisplayName(), u.getLocale(), u.getPersonId());
        } else {
            service.requestPasswordReset(u.getEmail());
        }
    }

    private UserAccount load(UUID id) {
        return users.findById(id).filter(u -> !u.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("UserAccount", id));
    }
}
