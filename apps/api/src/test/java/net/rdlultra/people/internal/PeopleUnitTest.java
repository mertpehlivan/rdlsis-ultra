package net.rdlultra.people.internal;

import net.rdlultra.shared.text.Slugs;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PeopleUnitTest {

    @Test
    void orcidChecksum() {
        assertThat(PeopleService.orcidChecksumValid("0000-0002-1825-0097")).isTrue();
        assertThat(PeopleService.orcidChecksumValid("0000-0001-5109-3700")).isTrue();
        assertThat(PeopleService.orcidChecksumValid("0000-0002-1694-233X")).isTrue();
        assertThat(PeopleService.orcidChecksumValid("0000-0002-1825-0098")).isFalse();
    }

    @Test
    void orcidUrlIsNormalised() {
        assertThat(PeopleService.normalizeIdentifier("orcid", " https://orcid.org/0000-0002-1694-233x "))
                .isEqualTo("0000-0002-1694-233X");
    }

    @Test
    void azerbaijaniNameVariants() {
        var v = NameVariants.generate("Elnur", "Əliyev");
        assertThat(v).contains("Əliyev, E.", "Aliyev, E.", "Eliyev, E.");
        var x = NameVariants.generate("Xədicə", "Qasımova");
        assertThat(x).contains("Gasimova, K.", "Qasımova, X.");
    }

    @Test
    void turkishFoldingForSlugsAndSearch() {
        assertThat(Slugs.slugify("Ayşe Çiğdem Işık Öztürk", 100)).isEqualTo("ayse-cigdem-isik-ozturk");
        assertThat(Slugs.fold("İSTANBUL")).isEqualTo("istanbul");
        assertThat(Slugs.fold("Əliyev")).isEqualTo("eliyev");
    }
}
