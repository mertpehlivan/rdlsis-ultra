package net.rdlultra.setup.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import net.rdlultra.platform.SettingsData;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/setup")
class SetupController {

    private final SetupService setup;
    private final net.rdlultra.shared.security.RateLimiter limiter;
    private final int attemptsPerIp;

    SetupController(SetupService setup, net.rdlultra.shared.security.RateLimiter limiter,
                    @org.springframework.beans.factory.annotation.Value("${app.security.setup-attempts-per-ip:20}") int attemptsPerIp) {
        this.setup = setup;
        this.limiter = limiter;
        this.attemptsPerIp = attemptsPerIp;
    }

    /** L1/L10: the setup token is a bearer secret — guessing it is throttled per client. */
    private void budget(jakarta.servlet.http.HttpServletRequest req) {
        limiter.hit("setup", req.getRemoteAddr(), attemptsPerIp, java.time.Duration.ofMinutes(15));
    }

    record Status(boolean completed) {
    }

    record AdminInput(@NotBlank @Email String email, @NotBlank @Size(max = 200) String displayName,
                      @NotBlank String password) {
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
    java.util.Map<String, Boolean> verifyToken(@Valid @RequestBody TokenCheck in, jakarta.servlet.http.HttpServletRequest req) {
        budget(req);
        return java.util.Map.of("valid", setup.tokenValid(in.token()));
    }

    /**
     * Completes the installation (200 with the result: catalogue install report — T1 — and the first
     * administrator's one-time MFA enrolment token — M5; shown once in the setup wizard).
     */
    @PostMapping("/complete")
    SetupService.SetupResult complete(@Valid @RequestBody CompleteRequest in, jakarta.servlet.http.HttpServletRequest req) {
        budget(req);
        return setup.completeAndInstall(in.token(), in.institution(), in.admin().email(), in.admin().displayName(),
                in.admin().password());
    }
}
