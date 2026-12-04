package net.rdlultra.ingestion.internal;

import net.rdlultra.Fixtures;
import net.rdlultra.IntegrationTest;
import net.rdlultra.TestClient;
import net.rdlultra.scholarly.PublicationIngest.SourcePublication;
import net.rdlultra.shared.text.Slugs;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Ş6: rejection memory for works without DOI/UT/EID, by folded title key. */
@IntegrationTest
class RejectionTitleKeyTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    HarvestService harvest;

    private static SourcePublication work(long mawId, String title, Integer year, String doi) {
        return new SourcePublication(mawId, "core:article", Map.of("lang", "tr", "tr", title), year, null, null, null, null,
                null, "tr", doi, null, null, null, null, null, null, null, null, null, null, false, null, null, null, null,
                null, null, null, null, null);
    }

    @Test
    void titleKeyFormatMatchesRdlSis() {
        assertThat(Slugs.titleKey("Başka Birinin Makalesi: İLK Bölüm!", 2020)).isEqualTo("baskabirininmakalesiilkbolum|2020");
        assertThat(Slugs.titleKey("Əlaqəli şəbəkələr və təhlil", null)).isEqualTo("elaqelisebekelervetehlil|");
        assertThat(Slugs.titleKey("Kısa", 2020)).as("too short to match safely").isNull();
        assertThat(HarvestService.titleKey(work(1, "Urban Heat Islands in Ankara", 2021, null))).isEqualTo("urbanheatislandsinankara|2021");
    }

    @Test
    void rejectedTitleIsRememberedOnlyWhenADoiIsMissing() throws Exception {
        TestClient admin = TestClient.admin(mvc);
        String n = Fixtures.uniq();
        String unit = Fixtures.unit(admin, "core:faculty", Fixtures.rootUnit(admin), "Sosyal Bilimler " + n);
        UUID person = UUID.fromString((String) Fixtures.person(admin, "Ece", "Tan" + n, unit, "core:professor", Map.of()).get("id"));
        // migrated rejection (rdl-sis kept only the title key) and one with a DOI
        jdbc.update("""
                insert into rejected_match (id, person_id, title_key, reason, created_at) values (?, ?, ?, 'NOT_MINE', ?)""",
                UUID.randomUUID(), person, "kentselisiadalarivesehirplanlamasi|2019", Timestamp.from(Instant.now()));
        jdbc.update("""
                insert into rejected_match (id, person_id, doi, title_key, reason, created_at) values (?, ?, ?, ?, 'NOT_MINE', ?)""",
                UUID.randomUUID(), person, "10.5555/rejected." + n, "deprembolgesindeyapistoku|", Timestamp.from(Instant.now()));

        assertThat(harvest.rejected(person, work(9001, "Kentsel Isı Adaları ve Şehir Planlaması", 2019, null)))
                .as("same folded title + year, no DOI").isTrue();
        assertThat(harvest.rejected(person, work(9002, "Kentsel ısı adaları ve şehir planlaması", 2019, "10.5555/other." + n)))
                .as("incoming DOI, rejection without DOI: title still matches").isTrue();
        assertThat(harvest.rejected(person, work(9003, "Kentsel Isı Adaları ve Şehir Planlaması", 2020, null)))
                .as("different year").isFalse();
        assertThat(harvest.rejected(person, work(9004, "Deprem bölgesinde yapı stoku", 2018, null)))
                .as("rejection without year matches any year when a DOI is missing").isTrue();
        assertThat(harvest.rejected(person, work(9005, "Deprem bölgesinde yapı stoku", 2018, "10.5555/different." + n)))
                .as("two different DOIs are two different works").isFalse();
    }
}
