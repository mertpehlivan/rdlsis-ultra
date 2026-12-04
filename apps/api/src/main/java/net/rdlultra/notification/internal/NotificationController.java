package net.rdlultra.notification.internal;

import jakarta.validation.Valid;
import net.rdlultra.access.AccessService;
import net.rdlultra.access.Permission;
import net.rdlultra.shared.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The signed-in user's notification centre and preferences. */
@RestController
@RequestMapping("/api/v1/me")
class NotificationController {

    private final NotificationService service;
    private final AccessService access;

    NotificationController(NotificationService service, AccessService access) {
        this.service = service;
        this.access = access;
    }

    record PreferencesView(Map<String, NotificationService.Channel> types, String digest, String statsDigest) {
        static PreferencesView of(NotificationService.Prefs p, java.util.function.Predicate<NotificationType> visible) {
            Map<String, NotificationService.Channel> m = new LinkedHashMap<>();
            p.types().forEach((t, c) -> {
                if (visible.test(t)) {
                    m.put(t.name(), c);
                }
            });
            return new PreferencesView(m, p.digest(), p.statsDigest());
        }
    }

    /**
     * Audience-restricted types (support desk: support.manage; system operations: platform.ops.manage) are shown only
     * to users who hold the permission.
     */
    private java.util.function.Predicate<NotificationType> visibleTypes() {
        UUID me = CurrentUser.require().userId();
        Map<Permission, Boolean> held = new java.util.EnumMap<>(Permission.class);
        return t -> t.audience() == null || held.computeIfAbsent(t.audience(), p -> access.hasAnywhere(me, p));
    }

    record PreferencesInput(Map<String, NotificationService.Channel> types, String digest, String statsDigest) {
    }

    @GetMapping("/notifications")
    Map<String, Object> list(@RequestParam(defaultValue = "false") boolean unreadOnly,
                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var me = CurrentUser.require();
        return service.list(me.userId(), unreadOnly, Math.max(page, 0), Math.min(Math.max(size, 1), 100), me.locale());
    }

    @GetMapping("/notifications/unread-count")
    Map<String, Long> unread() {
        return Map.of("unread", service.unread(CurrentUser.require().userId()));
    }

    @PostMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@PathVariable UUID id) {
        service.markRead(CurrentUser.require().userId(), id);
    }

    @PostMapping("/notifications/read-all")
    Map<String, Integer> readAll() {
        return Map.of("updated", service.markAllRead(CurrentUser.require().userId()));
    }

    @GetMapping("/notification-preferences")
    PreferencesView preferences() {
        return PreferencesView.of(service.prefs(CurrentUser.require().userId()), visibleTypes());
    }

    @PutMapping("/notification-preferences")
    PreferencesView update(@Valid @RequestBody PreferencesInput in) {
        var visible = visibleTypes();
        if (in.types() != null && in.types().keySet().stream().anyMatch(k -> !visible.test(NotificationType.parse(k)))) {
            throw new net.rdlultra.shared.domain.DomainException.Invalid("unknown_notification_type", "restricted type");
        }
        return PreferencesView.of(service.savePrefs(CurrentUser.require().userId(), in.types(), in.digest(), in.statsDigest()), visible);
    }
}
