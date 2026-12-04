package net.rdlultra.communication.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.web.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Bulk e-mail administration. communication.manage is privileged: MFA-verified sessions only. */
@RestController
@RequestMapping("/api/v1/admin/communication")
class CampaignController {

    private final CampaignService service;

    CampaignController(CampaignService service) {
        this.service = service;
    }

    record CampaignInput(@NotBlank @Size(max = 200) String name, @NotNull LocalizedText subject,
                         @NotNull LocalizedText bodyText, LocalizedText bodyHtml,
                         @NotNull AudienceService.Audience audience, @Min(1) @Max(10000) Integer ratePerMinute) {
        CampaignService.Content content() {
            return new CampaignService.Content(name, subject, bodyText, bodyHtml, audience, ratePerMinute);
        }
    }

    record UpdateInput(@NotNull Long version, @NotNull @Valid CampaignInput campaign) {
    }

    record ScheduleInput(Instant at) {
    }

    record CampaignView(UUID id, long version, String name, String category, String status, LocalizedText subject,
                        LocalizedText bodyText, LocalizedText bodyHtml, AudienceService.Audience audience,
                        Integer ratePerMinute, int effectiveRatePerMinute, Instant scheduledAt, Instant startedAt,
                        Instant finishedAt, Integer recipientsTotal, Instant createdAt, Map<String, Object> metrics) {
    }

    @PostMapping("/audiences/preview")
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    Map<String, Object> preview(@RequestBody @NotNull AudienceService.Audience audience) {
        return service.preview(audience);
    }

    @GetMapping("/campaigns")
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    PageResponse<CampaignView> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(service.list(PageRequest.of(page, Math.min(size, 100))), c -> view(c, true)); // list rows carry sent/failed/queued counts
    }

    @PostMapping("/campaigns")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    CampaignView create(@Valid @RequestBody CampaignInput in) {
        return view(service.create(in.content()), true);
    }

    @GetMapping("/campaigns/{id}")
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    CampaignView get(@PathVariable UUID id) {
        return view(service.load(id), true);
    }

    @PutMapping("/campaigns/{id}")
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    CampaignView update(@PathVariable UUID id, @Valid @RequestBody UpdateInput in) {
        return view(service.update(id, in.version(), in.campaign().content()), true);
    }

    @PostMapping("/campaigns/{id}/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    void test(@PathVariable UUID id) {
        service.testToSelf(id, CurrentUser.require());
    }

    @PostMapping("/campaigns/{id}/schedule")
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    CampaignView schedule(@PathVariable UUID id, @RequestBody(required = false) ScheduleInput in) {
        service.schedule(id, in == null ? null : in.at());
        return view(service.load(id), true);
    }

    @PostMapping("/campaigns/{id}/cancel")
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    CampaignView cancel(@PathVariable UUID id) {
        service.cancel(id);
        return view(service.load(id), true);
    }

    @GetMapping("/campaigns/{id}/recipients")
    @PreAuthorize("hasPermission('institution', 'communication.manage')")
    List<Map<String, Object>> recipients(@PathVariable UUID id, @RequestParam(required = false) String status,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "100") int size) {
        service.load(id);
        return service.recipients(id, status, Math.max(page, 0), Math.min(Math.max(size, 1), 500));
    }

    private CampaignView view(EmailCampaign c, boolean metrics) {
        return new CampaignView(c.getId(), c.getVersion(), c.name, c.category, c.status.name(), c.subject, c.bodyText,
                c.bodyHtml, service.audienceOf(c), c.ratePerMinute, service.effectiveRate(c), c.scheduledAt, c.startedAt,
                c.finishedAt, c.recipientsTotal, c.getCreatedAt(), metrics ? service.metricsOf(c.getId()) : null);
    }
}

/**
 * Unsubscribe (signed link, no login) and the signed-in user's own e-mail preferences.
 * Only non-essential categories can be switched off; service mails are always delivered.
 */
@RestController
class EmailPreferenceController {

    private final EmailPreferences preferences;
    private final AuditLog audit;

    EmailPreferenceController(EmailPreferences preferences, AuditLog audit) {
        this.preferences = preferences;
        this.audit = audit;
    }

    record TokenInput(@NotBlank String token) {
    }

    record PreferencesView(String email, Map<String, Boolean> subscribed) {
    }

    record PreferencesInput(@NotNull Map<String, Boolean> subscribed) {
    }

    @GetMapping("/api/v1/public/email/unsubscribe/{token}")
    Map<String, Object> describe(@PathVariable String token) {
        EmailPreferences.Parsed p = preferences.parse(token)
                .orElseThrow(() -> new DomainException.Invalid("invalid_unsubscribe_token", "token"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("email", mask(p.email()));
        m.put("category", p.category());
        m.put("unsubscribed", preferences.isUnsubscribed(p.email(), p.category()));
        return m;
    }

    @PostMapping("/api/v1/public/email/unsubscribe")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unsubscribe(@Valid @RequestBody TokenInput in) {
        EmailPreferences.Parsed p = preferences.parse(in.token())
                .orElseThrow(() -> new DomainException.Invalid("invalid_unsubscribe_token", "token"));
        preferences.unsubscribe(p.email(), p.category());
        audit.record(AuditEntry.of("email.unsubscribe", "EmailPreference", null).withChanges(Map.of("category", p.category())));
    }

    @GetMapping("/api/v1/me/email-preferences")
    PreferencesView mine() {
        String email = CurrentUser.require().email();
        return view(email);
    }

    @PutMapping("/api/v1/me/email-preferences")
    PreferencesView update(@Valid @RequestBody PreferencesInput in) {
        String email = CurrentUser.require().email();
        Set<String> off = new LinkedHashSet<>();
        in.subscribed().forEach((category, on) -> {
            if (!EmailPreferences.CATEGORIES.contains(category)) {
                throw new DomainException.Invalid("unknown_mail_category", category);
            }
            if (Boolean.FALSE.equals(on)) {
                off.add(category);
            }
        });
        preferences.set(email, off);
        audit.record(AuditEntry.of("email.preferences", "EmailPreference", CurrentUser.require().userId())
                .withChanges(Map.of("unsubscribed", List.copyOf(off))));
        return view(email);
    }

    private PreferencesView view(String email) {
        Set<String> off = preferences.unsubscribed(email);
        Map<String, Boolean> m = new LinkedHashMap<>();
        EmailPreferences.CATEGORIES.forEach(c -> m.put(c, !off.contains(c) && !off.contains(EmailPreferences.ALL)));
        return new PreferencesView(email, m);
    }

    static String mask(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}
