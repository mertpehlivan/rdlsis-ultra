package net.rdlultra.platform.internal;

import jakarta.validation.Valid;
import net.rdlultra.platform.InstitutionInfo.Institution;
import net.rdlultra.platform.SettingsData;
import net.rdlultra.shared.domain.Locales;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@RestController
class PlatformControllers {

    private final InstitutionService institutions;

    PlatformControllers(InstitutionService institutions) {
        this.institutions = institutions;
    }

    /** Public runtime configuration for the web app (branding, locales, capabilities). K8: no build-time branding. */
    record PublicConfig(boolean setupCompleted, Institution institution, List<String> supportedLocales,
                        Map<String, Boolean> capabilities) {
    }

    @GetMapping("/api/v1/public/config")
    ResponseEntity<PublicConfig> publicConfig() {
        var inst = institutions.current();
        PublicConfig body = new PublicConfig(inst.isPresent(), inst.orElse(null),
                supported(inst.map(Institution::defaultLocale).orElse(Locales.TR)),
                Map.of("publicStatistics", true, "oaiPmh", false, "theses", false));
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic()).body(body);
    }

    private static List<String> supported(String defaultLocale) {
        List<String> out = new java.util.ArrayList<>(List.of(Locales.TR, Locales.EN, Locales.AZ));
        out.remove(defaultLocale);
        out.addFirst(defaultLocale);
        return out;
    }

    @GetMapping("/api/v1/admin/institution")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    SettingsData get() {
        return institutions.current().map(i -> new SettingsData(i.name(), i.shortName(), i.rorId(), i.countryCode(),
                i.regionProfile(), i.defaultLocale(), i.requiredLocales(), i.fallbackChain(), i.primaryColor(),
                i.publicBaseUrl(), i.contactEmail(), i.nameVariants(), i.publicProfileDefault())).orElseThrow();
    }

    @PutMapping("/api/v1/admin/institution")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Institution update(@Valid @RequestBody SettingsData data) {
        return institutions.update(data);
    }
}
