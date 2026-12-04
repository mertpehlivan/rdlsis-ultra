package net.rdlultra.platform;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.domain.Locales;

import java.util.List;

/** Editable institution settings (validated input and persisted shape). */
public record SettingsData(
        @NotNull LocalizedText name,
        @Size(max = 40) String shortName,
        @Pattern(regexp = "^(https://ror\\.org/)?0[a-z0-9]{6}[0-9]{2}$") String rorId,
        @NotBlank @Pattern(regexp = "^[A-Z]{2}$") String countryCode,
        @NotBlank @Pattern(regexp = "^(TR|AZ)$") String regionProfile,
        @NotBlank String defaultLocale,
        @NotEmpty List<String> requiredLocales,
        @NotEmpty List<String> fallbackChain,
        @Pattern(regexp = "^#[0-9a-fA-F]{6}$") String primaryColor,
        @Size(max = 255) String publicBaseUrl,
        @Email String contactEmail,
        List<@Size(max = 200) String> nameVariants,
        /** M7: public profile of NEW people (null = keep current; installation default false = opt-in). */
        Boolean publicProfileDefault) {

    /** Cross-field rules: locales supported and the institution name present in every required locale. */
    public void validate() {
        if (!Locales.isSupported(defaultLocale)) {
            throw new DomainException.Invalid("unsupported_locale", defaultLocale);
        }
        for (String l : requiredLocales) {
            if (!Locales.isSupported(l)) {
                throw new DomainException.Invalid("unsupported_locale", l);
            }
        }
        if (!requiredLocales.contains(defaultLocale)) {
            throw new DomainException.Invalid("default_locale_not_required", defaultLocale);
        }
        if (!name.hasAll(requiredLocales)) {
            throw new DomainException.Invalid("missing_required_translation", "name");
        }
    }
}
