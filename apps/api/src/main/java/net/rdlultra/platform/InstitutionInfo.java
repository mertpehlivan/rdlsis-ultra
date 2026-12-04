package net.rdlultra.platform;

import net.rdlultra.shared.domain.LocalizedText;

import java.util.List;
import java.util.Optional;

/** Public API: read-only view of the installed institution's configuration. */
public interface InstitutionInfo {

    Optional<Institution> current();

    record Institution(LocalizedText name, String shortName, String rorId, String countryCode, String regionProfile,
                       String defaultLocale, List<String> requiredLocales, List<String> fallbackChain,
                       String primaryColor, String logoUrl, String publicBaseUrl, String contactEmail,
                       List<String> nameVariants, boolean publicProfileDefault) {

        public String displayName(String locale) {
            return name.resolve(locale, fallbackChain);
        }
    }
}
