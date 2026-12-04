package net.rdlultra.shared.records;

import net.rdlultra.shared.text.Slugs;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** H1 automatic claim matching and LIKE escaping (review "public search wildcards"). */
class JoinRequestsMatchTest {

    @Test
    void slotMatchesNameVariantsOrOrcidOnly() {
        List<String> names = List.of("Can Demir", "Demir, Can", "Demir, C.", "C. Demir");
        assertThat(JoinRequests.matches("DEMİR, Can", null, names, null)).isTrue();
        assertThat(JoinRequests.matches("demir c", null, names, null)).isTrue();
        assertThat(JoinRequests.matches("Kara, Ayşe", null, names, null)).isFalse();
        assertThat(JoinRequests.matches("Someone", "0000-0002-1825-0097", names, "https://orcid.org/0000-0002-1825-0097")).isTrue();
        assertThat(JoinRequests.matches("Someone", "0000-0002-1825-0097", names, "0000-0001-5109-3700")).isFalse();
        assertThat(JoinRequests.matches("", null, names, null)).isFalse();
    }

    @Test
    void likeWildcardsAreEscaped() {
        assertThat(Slugs.likeEscape("a%b_c\\d")).isEqualTo("a\\%b\\_c\\\\d");
    }
}
