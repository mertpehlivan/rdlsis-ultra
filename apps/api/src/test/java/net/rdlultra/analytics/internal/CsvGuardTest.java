package net.rdlultra.analytics.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** L5: CSV formula injection guard covers TAB and CR as leading characters too. */
class CsvGuardTest {

    @Test
    void leadingFormulaCharactersAreNeutralised() {
        assertThat(ExportWriter.csvCell("=1+1")).isEqualTo("'=1+1");
        assertThat(ExportWriter.csvCell("\t=1+1")).startsWith("'\t");
        assertThat(ExportWriter.csvCell("\r=1+1")).startsWith("\"'\r");
        assertThat(ExportWriter.csvCell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(ExportWriter.csvCell("-12.5")).isEqualTo("-12.5");
        assertThat(ExportWriter.csvCell("plain")).isEqualTo("plain");
    }
}
