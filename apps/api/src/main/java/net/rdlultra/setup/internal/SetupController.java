package net.rdlultra.setup.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import net.rdlultra.ops.SetupOps;
import net.rdlultra.platform.AppSettingsAdmin;
import net.rdlultra.platform.SettingsData;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * Setup wizard API (agent-protocol §9.8). Unauthenticated; every call needs the one-time setup token (until the
 * installation is completed) or the finish ticket (after). Throttled per client address: wrong tokens/tickets count
 * against {@code app.security.setup-attempts-per-ip} per 15 min, all wizard calls against a wider budget.
 */
@RestController
@RequestMapping("/api/v1/setup")
class SetupController {

    private static final int WIZARD_CALLS_FACTOR = 60;

    private final SetupService setup;
    private final SetupWizardService wizard;
    private final net.rdlultra.shared.security.RateLimiter limiter;
    private final int attemptsPerIp;

    SetupController(SetupService setup, SetupWizardService wizard, net.rdlultra.shared.security.RateLimiter limiter,
                    @org.springframework.beans.factory.annotation.Value("${app.security.setup-attempts-per-ip:20}") int attemptsPerIp) {
        this.setup = setup;
        this.wizard = wizard;
        this.limiter = limiter;
        this.attemptsPerIp = attemptsPerIp;
    }

    /** L1/L10: the setup token is a bearer secret — guessing it is throttled per client. */
    private void budget(HttpServletRequest req) {
        limiter.hit("setup", req.getRemoteAddr(), attemptsPerIp, Duration.ofMinutes(15));
    }

    /**
     * Wizard calls (drafts, tests, job polling): a wide per-address budget for all calls; a wrong token additionally
     * counts against the narrow guessing budget, which, once exhausted, blocks the address.
     */
    private void requireToken(String token, HttpServletRequest req) {
        String ip = req.getRemoteAddr();
        limiter.hit("setup-wizard", ip, attemptsPerIp * WIZARD_CALLS_FACTOR, Duration.ofMinutes(15));
        if (limiter.count("setup", ip) >= attemptsPerIp) {
            budget(req); // throws 429 with Retry-After
        }
        if (!setup.tokenValid(token)) {
            budget(req);
            throw new DomainException.Forbidden(setup.isCompleted() ? "setup_completed" : "setup_token_invalid",
                    "Invalid setup token");
        }
    }

    private void requireTicket(String ticket, HttpServletRequest req) {
        String ip = req.getRemoteAddr();
        limiter.hit("setup-wizard", ip, attemptsPerIp * WIZARD_CALLS_FACTOR, Duration.ofMinutes(15));
        if (limiter.count("setup", ip) >= attemptsPerIp) {
            budget(req);
        }
        if (!wizard.ticketValid(ticket)) {
            budget(req);
            throw new DomainException.Forbidden("setup_ticket_invalid", "Invalid or expired finish ticket");
        }
    }

    record Status(boolean completed) {
    }

    record AdminInput(@NotBlank @Email String email, @NotBlank @Size(max = 200) String displayName,
                      @NotBlank String password) {
        @Override
        public String toString() {
            return "AdminInput[email=" + email + ", displayName=" + displayName + ", password=[REDACTED]]";
        }
    }

    record CompleteRequest(@NotBlank String token, @NotNull @Valid SettingsData institution,
                           @NotNull @Valid AdminInput admin) {
    }

    @GetMapping("/status")
    Status status() {
        return new Status(setup.isCompleted());
    }

    record TokenCheck(@NotBlank String token) {
    }

    @PostMapping("/verify-token")
    Map<String, Boolean> verifyToken(@Valid @RequestBody TokenCheck in, HttpServletRequest req) {
        budget(req);
        return Map.of("valid", setup.tokenValid(in.token()));
    }

    /**
     * Completes the installation (200 with the result: catalogue install report — T1 — and the first
     * administrator's one-time MFA enrolment token — M5; shown once in the setup wizard), then moves the wizard's
     * drafts into the settings and issues the finish ticket.
     */
    @PostMapping("/complete")
    SetupService.SetupResult complete(@Valid @RequestBody CompleteRequest in, HttpServletRequest req) {
        budget(req);
        return setup.completeAndInstall(in.token(), in.institution(), in.admin().email(), in.admin().displayName(),
                in.admin().password());
    }

    // ------------------------------------------------------------------ drafts (§9.8)

    record DraftUpdate(String token, Integer step, String section, Map<String, Object> data, Boolean skip) {
        @Override
        public String toString() {
            return "DraftUpdate[step=" + step + ", section=" + section + "]"; // data may carry secrets
        }
    }

    @PostMapping("/draft")
    Map<String, Object> draft(@Valid @RequestBody TokenCheck in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return wizard.draft();
    }

    @PutMapping("/draft")
    Map<String, Object> saveDraft(@RequestBody DraftUpdate in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return wizard.saveDraft(in.step(), in.section(), in.data(), in.skip());
    }

    record RorQuery(String token, String query) {
    }

    @PostMapping("/ror")
    Map<String, Object> ror(@RequestBody RorQuery in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return wizard.ror(in.query());
    }

    record DnsQuery(String token, String domain) {
    }

    @PostMapping("/dns")
    Map<String, Object> dns(@RequestBody DnsQuery in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return wizard.dns(in.domain(), req.getServerName());
    }

    record SiteInput(String token, Map<String, Object> site, Map<String, Object> tls, String expectSha256) {
    }

    @PostMapping("/site/preview")
    Map<String, Object> sitePreview(@RequestBody SiteInput in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return wizard.sitePreview(in.site(), in.tls());
    }

    @PostMapping("/site/apply")
    ResponseEntity<Map<String, Object>> siteApply(@RequestBody SiteInput in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(wizard.siteApply(in.site(), in.tls(), in.expectSha256()));
    }

    record MailTestInput(String token, String to, AppSettingsAdmin.MailInput mail) {
    }

    @PostMapping("/mail/test")
    Map<String, Object> mailTest(@RequestBody MailTestInput in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return wizard.mailTest(in.to(), in.mail(), req.getLocale() == null ? null : req.getLocale().getLanguage());
    }

    record MawTestInput(String token, AppSettingsAdmin.MawInput maw) {
    }

    @PostMapping("/maw/test")
    Map<String, Object> mawTest(@RequestBody MawTestInput in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return wizard.mawTest(in.maw());
    }

    @PostMapping("/offsite/test")
    ResponseEntity<Map<String, Object>> offsiteTest(@Valid @RequestBody TokenCheck in, HttpServletRequest req) {
        requireToken(in.token(), req);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(wizard.offsiteTest());
    }

    record JobQuery(String token, String ticket, UUID jobId) {
    }

    @PostMapping("/job")
    Map<String, Object> job(@RequestBody JobQuery in, HttpServletRequest req) {
        if (in.ticket() != null && !in.ticket().isBlank()) {
            requireTicket(in.ticket(), req);
        } else {
            requireToken(in.token(), req);
        }
        if (in.jobId() == null) {
            throw new DomainException.Invalid("invalid_params", "jobId required");
        }
        return wizard.job(in.jobId());
    }

    record TicketInput(String ticket) {
    }

    @PostMapping("/summary")
    Map<String, Object> summary(@RequestBody TicketInput in, HttpServletRequest req) {
        requireTicket(in.ticket(), req);
        return wizard.summary();
    }

    @PostMapping("/first-backup")
    ResponseEntity<Map<String, Object>> firstBackup(@RequestBody TicketInput in, HttpServletRequest req) {
        requireTicket(in.ticket(), req);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(wizard.firstBackup());
    }

    /** Host agent / ROR problems keep their code and status (502/503/409 …). */
    @ExceptionHandler(SetupOps.AgentProblem.class)
    ProblemDetail agentProblem(SetupOps.AgentProblem e) {
        HttpStatus status = HttpStatus.resolve(e.status());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status == null ? HttpStatus.BAD_GATEWAY : status, e.getMessage());
        pd.setType(URI.create("https://rdlultra.net/problems/" + e.getCode()));
        pd.setTitle(e.getCode());
        pd.setProperty("code", e.getCode());
        return pd;
    }
}
