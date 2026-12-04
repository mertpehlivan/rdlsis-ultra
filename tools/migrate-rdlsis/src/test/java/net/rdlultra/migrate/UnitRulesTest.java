package net.rdlultra.migrate;

import net.rdlultra.migrate.catalog.Catalog;
import net.rdlultra.migrate.catalog.RefData;
import net.rdlultra.migrate.catalog.Validator;
import net.rdlultra.migrate.migrate.Values;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure rules (no database). */
class UnitRulesTest {

    @Test
    void turkishAndAzerbaijaniFoldingMatchesUltra() {
        assertEquals("ismail-caglar", Text.slugify("İsmail Çağlar", 120));
        assertEquals("sule-isik", Text.slugify("ŞULE IŞIK", 120));
        assertEquals("eli-hesenov", Text.slugify("Əli Həsənov", 120));
        assertEquals(Text.key("MÜHENDİSLİK FAKÜLTESİ"), Text.key("Mühendislik Fakültesi"));
        assertTrue(Text.nameVariants("Əli", "Həsənov").contains("Hasanov, A."));
    }

    @Test
    void identifiersAreNormalisedAndChecksummed() {
        assertEquals("10.1234/abc.2021.001", Text.normalizeDoi("https://doi.org/10.1234/ABC.2021.001").orElseThrow());
        assertTrue(Text.normalizeDoi("not a doi").isEmpty());
        assertTrue(Text.isValidOrcid("0000-0002-1825-0097"));
        assertFalse(Text.isValidOrcid("0000-0002-1825-0098"));
        assertTrue(Text.isValidOrcid(Text.orcidFromDigits("000000031415926")));
        assertTrue(Text.isValidIsbn("978-0-306-40615-7"));
        assertEquals("WOS:000123456700001", Text.normalizeWosUt("wos:000123456700001"));
        assertEquals("2-s2.0-85100000001", Text.normalizeScopusEid("85100000001"));
    }

    @Test
    void moneyIsNeverGuessedFromFreeText() {
        assertEquals(new Values.Money("12500.00", "TRY"), Values.money("12500 TRY"));
        assertEquals(new Values.Money("75000.50", "USD"), Values.money(Map.of("en", "75000.5 USD", "tr", "75000.5 USD")));
        assertNull(Values.money("1.500.000 TL"));
        assertNull(Values.money("1,5 milyon TL"));
        assertNull(Values.money("150000"));
        assertNull(Values.money("100 XYZ"));
    }

    @Test
    void sdgAndDatesAreParsedStrictly() {
        assertEquals(List.of(3, 9), Values.sdgs(List.of("SDG 3", 9, "SDG-3", "x")));
        assertEquals("2022-09-15", Values.date("2022-09-15T00:00:00Z"));
        assertEquals("2021", Values.date(2021));
        assertNull(Values.date("Eylül 2021"));
    }

    @Test
    void portedValidatorBehavesLikeUltras() {
        Catalog catalog = Catalog.load(Path.of(System.getProperty("ultra.catalog", "../../catalog")));
        RefData ref = RefData.fromCatalog(catalog);
        Validator v = new Validator(ref);
        Catalog.FormDef project = catalog.form("core:project");
        Validator.Outcome o = v.validate(project.fields(), Map.of(
                "title", Map.of("lang", "tr", "tr", "Proje"),
                "budget", Map.of("amount", "100", "currency", "try"),
                "period", Map.of("start", "2020"),
                "unknown", "x"));
        assertTrue(o.errors().stream().anyMatch(e -> e.code().equals("unknown_field")));
        assertTrue(o.errors().stream().anyMatch(e -> e.path().equals("period.start") && e.code().equals("date_precision")));
        assertTrue(o.errors().stream().anyMatch(e -> e.path().equals("role") && e.code().equals("required")));
        assertEquals(Map.of("amount", "100.00", "currency", "TRY"), o.normalized().get("budget"));
        Validator.Split split = Validator.split(project.fields(), o.normalized());
        assertTrue(split.core().containsKey("budget"));
        assertTrue(split.core().containsKey("title"));
    }

    @Test
    void every93RdlsisCategoryHasAMappingDecision() {
        net.rdlultra.migrate.migrate.Mapping m = new net.rdlultra.migrate.migrate.Mapping(null);
        assertEquals(93, m.categoryNames().size());
        Catalog catalog = Catalog.load(Path.of(System.getProperty("ultra.catalog", "../../catalog")));
        for (String c : m.categoryNames()) {
            Map<String, Object> rule = m.category(c);
            if (rule.get("type") != null) {
                assertTrue(catalog.form((String) rule.get("type")) != null, c + " → unknown type " + rule.get("type"));
            }
        }
    }
}
