package net.rdlultra.support.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;
import net.rdlultra.shared.web.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Signed-in requester: own tickets only. */
@RestController
@RequestMapping("/api/v1/support/tickets")
class SupportRequesterController {

    private final SupportService service;

    SupportRequesterController(SupportService service) {
        this.service = service;
    }

    record CreateRequest(@NotBlank String categoryCode, @NotBlank @Size(max = 300) String subject,
                         @NotBlank @Size(max = 20000) String body) {
    }

    record MessageRequest(@NotBlank @Size(max = 20000) String body) {
    }

    record TicketRow(UUID id, String reference, String status, String categoryCode, String subject, Instant createdAt,
                     Instant updatedAt) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    SupportService.TicketView create(@Valid @RequestBody CreateRequest in) {
        UltraPrincipal me = CurrentUser.require();
        return service.view(service.createPortal(me, in.categoryCode(), in.subject(), in.body()), false);
    }

    @GetMapping
    PageResponse<TicketRow> mine(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(service.mine(CurrentUser.require().userId(), PageRequest.of(page, Math.min(size, 100))),
                t -> new TicketRow(t.getId(), t.reference, t.status.name(), t.categoryCode, t.subject, t.getCreatedAt(),
                        t.getUpdatedAt()));
    }

    @GetMapping("/{id}")
    SupportService.TicketView get(@PathVariable UUID id) {
        return service.view(service.loadForRequester(id, CurrentUser.require().userId()), false);
    }

    @PostMapping("/{id}/messages")
    SupportService.TicketView reply(@PathVariable UUID id, @Valid @RequestBody MessageRequest in) {
        UUID me = CurrentUser.require().userId();
        SupportTicket t = service.loadForRequester(id, me);
        service.requesterReply(t, me, in.body());
        return service.view(service.load(id), false);
    }

    @PostMapping("/{id}/close")
    SupportService.TicketView close(@PathVariable UUID id) {
        SupportTicket t = service.loadForRequester(id, CurrentUser.require().userId());
        service.requesterClose(t);
        return service.view(service.load(id), false);
    }
}

/**
 * Anonymous contact form and follow-up (PLAN §13): no captcha; honeypot + signed time token + per-IP and
 * per-address rate limits + e-mail verification before staff can see the message. The only e-mail an
 * unverified address can receive is the fixed verification template (no open relay).
 */
@RestController
@RequestMapping("/api/v1/public/contact")
class ContactFormController {

    private final SupportService service;
    private final ContactFormGuard guard;
    private final Duration verificationValidity;

    ContactFormController(SupportService service, ContactFormGuard guard,
                          @org.springframework.beans.factory.annotation.Value("${app.support.contact.verification-validity:PT24H}")
                          Duration verificationValidity) {
        this.service = service;
        this.guard = guard;
        this.verificationValidity = verificationValidity;
    }

    /** {@code website} is the honeypot: hidden in the form, humans leave it empty. */
    record ContactRequest(@NotBlank String token, String website, @Size(max = 200) String name,
                          @NotBlank @Email @Size(max = 320) String email, String categoryCode,
                          @NotBlank @Size(max = 300) String subject, @NotBlank @Size(max = 10000) String body,
                          String locale) {
    }

    record TokenRequest(@NotBlank String token) {
    }

    record MessageRequest(@NotBlank @Size(max = 10000) String body) {
    }

    /** Active request categories for the public contact form. */
    @GetMapping("/categories")
    List<Map<String, Object>> categories(@RequestParam(defaultValue = "tr") String locale) {
        return service.categories(locale);
    }

    @GetMapping("/token")
    ContactFormGuard.IssuedToken token() {
        return guard.issue();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, String> submit(@Valid @RequestBody ContactRequest in, HttpServletRequest req) {
        guard.checkIp(req.getRemoteAddr());
        if (in.website() != null && !in.website().isBlank()) {
            return Map.of("status", "verification_sent"); // honeypot: indistinguishable answer, nothing stored or sent
        }
        guard.checkToken(in.token());
        guard.checkEmail(in.email());
        service.createFromContactForm(in.email(), in.name(), in.locale(), in.categoryCode(), in.subject(), in.body(),
                verificationValidity);
        return Map.of("status", "verification_sent");
    }

    @PostMapping("/verify")
    Map<String, String> verify(@Valid @RequestBody TokenRequest in, HttpServletRequest req) {
        guard.checkAnonymousAction(req.getRemoteAddr(), "verify", 30);
        SupportTicket t = service.verify(in.token());
        return Map.of("reference", t.reference);
    }

    @GetMapping("/tickets/{trackingToken}")
    SupportService.TicketView track(@PathVariable String trackingToken, HttpServletRequest req) {
        guard.checkAnonymousAction(req.getRemoteAddr(), "track", 120);
        return service.view(service.byTrackingToken(trackingToken), false);
    }

    @PostMapping("/tickets/{trackingToken}/messages")
    SupportService.TicketView reply(@PathVariable String trackingToken, @Valid @RequestBody MessageRequest in,
                                    HttpServletRequest req) {
        guard.checkAnonymousAction(req.getRemoteAddr(), "track-reply", 20);
        SupportTicket t = service.byTrackingToken(trackingToken);
        service.requesterReply(t, null, in.body());
        return service.view(service.load(t.getId()), false);
    }
}

/** Colleagues of the support desk (assignment picker). */
@RestController
@RequestMapping("/api/v1/admin/support")
class SupportStaffDirectoryController {

    private final SupportService service;

    SupportStaffDirectoryController(SupportService service) {
        this.service = service;
    }

    @GetMapping("/staff")
    @PreAuthorize("hasPermission('institution', 'support.manage')")
    List<Map<String, Object>> staff() {
        return service.staff();
    }
}

/** Support desk (support.manage). */
@RestController
@RequestMapping("/api/v1/admin/support/tickets")
class SupportStaffController {

    private final SupportService service;

    SupportStaffController(SupportService service) {
        this.service = service;
    }

    record StaffMessageRequest(@NotBlank @Size(max = 20000) String body, Boolean internal, SupportTicket.Status status) {
    }

    record AssignRequest(UUID assigneeUserId) {
    }

    record StatusRequest(@NotNull SupportTicket.Status status, @Size(max = 2000) String note) {
    }

    record PriorityRequest(@NotNull SupportTicket.Priority priority) {
    }

    @GetMapping
    @PreAuthorize("hasPermission('institution', 'support.manage')")
    Map<String, Object> list(@RequestParam(required = false) SupportTicket.Status status,
                             @RequestParam(required = false) String assignee,
                             @RequestParam(required = false) String category,
                             @RequestParam(required = false) Boolean overdue, @RequestParam(required = false) String q,
                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.staffList(new SupportService.StaffFilter(status == null ? null : status.name(), assignee, category,
                overdue, q), CurrentUser.require().userId(), Math.max(page, 0), Math.min(Math.max(size, 1), 200));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasPermission('institution', 'support.manage')")
    SupportService.TicketView get(@PathVariable UUID id) {
        return service.view(service.loadForStaff(id), true);
    }

    @PostMapping("/{id}/messages")
    @PreAuthorize("hasPermission('institution', 'support.manage')")
    SupportService.TicketView message(@PathVariable UUID id, @Valid @RequestBody StaffMessageRequest in) {
        service.staffMessage(id, CurrentUser.require().userId(), in.body(), Boolean.TRUE.equals(in.internal()), in.status());
        return service.view(service.load(id), true);
    }

    @PostMapping("/{id}/assign")
    @PreAuthorize("hasPermission('institution', 'support.manage')")
    SupportService.TicketView assign(@PathVariable UUID id, @RequestBody AssignRequest in) {
        service.assign(id, in.assigneeUserId());
        return service.view(service.load(id), true);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasPermission('institution', 'support.manage')")
    SupportService.TicketView status(@PathVariable UUID id, @Valid @RequestBody StatusRequest in) {
        service.setStatus(id, in.status(), in.note(), CurrentUser.require().userId());
        return service.view(service.load(id), true);
    }

    @PostMapping("/{id}/priority")
    @PreAuthorize("hasPermission('institution', 'support.manage')")
    SupportService.TicketView priority(@PathVariable UUID id, @Valid @RequestBody PriorityRequest in) {
        service.setPriority(id, in.priority());
        return service.view(service.load(id), true);
    }
}
