package net.rdlultra.shared.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LocalizedTextTest {

    @Test
    void resolvesRequestedLocaleFirst() {
        var t = LocalizedText.of("Fakülte", "Faculty", "Fakültə");
        assertThat(t.resolve("az")).isEqualTo("Fakültə");
        assertThat(t.resolve("en-GB")).isEqualTo("Faculty");
    }

    @Test
    void fallsBackAlongTheChain() {
        var t = LocalizedText.of("Bölüm", null, null);
        assertThat(t.resolve("az", List.of("en", "tr"))).isEqualTo("Bölüm");
        var u = LocalizedText.of(null, "Department", null);
        assertThat(u.resolve("az", List.of("tr", "en"))).isEqualTo("Department");
    }

    @Test
    void blankValuesAreTreatedAsMissing() {
        var t = LocalizedText.of("  ", "Rector", "");
        assertThat(t.has("tr")).isFalse();
        assertThat(t.hasAll(List.of("en"))).isTrue();
        assertThat(t.toMap()).containsOnlyKeys("en");
    }

    @Test
    void unknownLocaleNormalisesToEnglish() {
        assertThat(Locales.normalize("ru")).isEqualTo("en");
        assertThat(Locales.normalize(null)).isEqualTo("tr");
    }
}
