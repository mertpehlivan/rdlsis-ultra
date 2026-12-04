package net.rdlultra.scholarly.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** L6: only absolute http(s) URLs from MAW are stored. */
class IngestUrlTest {

    @Test
    void onlyHttpUrls() {
        assertThat(PublicationIngestService.httpUrl("https://example.org/paper.pdf")).isEqualTo("https://example.org/paper.pdf");
        assertThat(PublicationIngestService.httpUrl(" http://example.org/x ")).isEqualTo("http://example.org/x");
        assertThat(PublicationIngestService.httpUrl("javascript:alert(1)")).isNull();
        assertThat(PublicationIngestService.httpUrl("data:text/html,x")).isNull();
        assertThat(PublicationIngestService.httpUrl("ftp://example.org/x")).isNull();
        assertThat(PublicationIngestService.httpUrl("not a url")).isNull();
    }
}
