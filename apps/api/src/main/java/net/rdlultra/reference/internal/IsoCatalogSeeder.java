package net.rdlultra.reference.internal;

import net.rdlultra.shared.domain.LocalizedText;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Seeds ISO 3166-1 countries and ISO 639-1 languages with names in tr/en/az from the JDK's CLDR data
 * (complete and authoritative; no hand-maintained lists). Insert-only: admin edits are preserved.
 */
@Component
@Order(5)
class IsoCatalogSeeder implements ApplicationRunner {

    private static final Locale TR = Locale.of("tr");
    private static final Locale EN = Locale.ENGLISH;
    private static final Locale AZ = Locale.of("az");
    /** Commonly used research languages are listed first. */
    private static final Set<String> TOP_LANGUAGES = Set.of("tr", "en", "az", "ru", "de", "fr", "ar", "fa", "es", "it");

    private final ReferenceService service;
    private final RefItemRepository items;

    IsoCatalogSeeder(ReferenceService service, RefItemRepository items) {
        this.service = service;
        this.items = items;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (items.findByList("country").isEmpty()) {
            for (String cc : Locale.getISOCountries()) {
                Locale l = Locale.of("", cc);
                service.upsert("country", cc, null, 0, true, null,
                        LocalizedText.of(l.getDisplayCountry(TR), l.getDisplayCountry(EN), l.getDisplayCountry(AZ)),
                        Map.of("alpha2", cc));
            }
        }
        if (items.findByList("language").isEmpty()) {
            Arrays.stream(Locale.getISOLanguages()).forEach(code -> {
                Locale l = Locale.of(code);
                String en = l.getDisplayLanguage(EN);
                if (en.equals(code)) {
                    return; // no CLDR name: skip rather than store a code as a label
                }
                service.upsert("language", code, null, TOP_LANGUAGES.contains(code) ? 0 : 100, true, null,
                        LocalizedText.of(capitalize(l.getDisplayLanguage(TR), TR), en, capitalize(l.getDisplayLanguage(AZ), AZ)),
                        Map.of("iso639_1", code));
            });
        }
    }

    private static String capitalize(String s, Locale locale) {
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(locale) + s.substring(1);
    }
}
