package net.rdlultra.platform.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import net.rdlultra.platform.InstitutionInfo.Institution;
import net.rdlultra.platform.SettingsData;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Locales;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@RestController
class PlatformControllers {

    private final InstitutionService institutions;
    private final InstitutionLogoService logos;

    PlatformControllers(InstitutionService institutions, InstitutionLogoService logos) {
        this.institutions = institutions;
        this.logos = logos;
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

    /** Raw file body (application/octet-stream); the type is detected from the bytes. At most 512 KB is read. */
    @PostMapping("/api/v1/admin/institution/logo")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Institution uploadLogo(HttpServletRequest req) throws IOException {
        byte[] bytes;
        try (InputStream in = req.getInputStream()) {
            bytes = in.readNBytes(InstitutionLogoService.MAX_BYTES + 1);
        }
        return logos.replace(bytes);
    }

    @DeleteMapping("/api/v1/admin/institution/logo")
    @PreAuthorize("hasPermission('institution', 'platform.settings.manage')")
    Institution removeLogo() {
        return logos.remove();
    }

    /**
     * Public logo. Immutable caching: the URL carries the content version. SVG is sandboxed (no scripts, no
     * external loads) even when opened directly; nosniff keeps browsers from reinterpreting the type.
     */
    @GetMapping("/api/v1/public/institution/logo")
    ResponseEntity<byte[]> logo(@RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        var logo = logos.current().orElseThrow(() -> new DomainException.NotFound("Logo", "current"));
        String etag = "\"" + logo.sha256() + "\"";
        var cache = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();
        if (etag.equals(ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(cache).build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(logo.contentType()))
                .eTag(etag)
                .cacheControl(cache)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"logo\"")
                .body(logo.bytes());
    }
}
