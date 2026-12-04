package net.rdlultra.publicsite.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** L13: COAR codes from list meta are normalised (short code or full URI) and never emitted unescaped. */
class OaiCoarTest {

    @Test
    void coarCodeIsNormalised() {
        assertThat(OaiPmhController.coarCode("c_6501")).isEqualTo("c_6501");
        assertThat(OaiPmhController.coarCode("http://purl.org/coar/resource_type/c_1843")).isEqualTo("c_1843");
        assertThat(OaiPmhController.coarCode("c_1\"><x>")).isEqualTo("c_1843");
        assertThat(OaiPmhController.coarCode(null)).isNull();
        assertThat(OaiPmhController.esc("<a&\"")).doesNotContain("<").doesNotContain("\"");
    }
}
