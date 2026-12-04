package net.rdlultra.communication.internal;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Security review: mail subject CR/LF injection, campaign HTML allow-list. */
class MailSafetyTest {

    @Test
    void subjectIsOneLine() {
        String s = MailService.subject("Merhaba {{name}}", Map.of("name", "Ali\r\nBcc: evil@example.org"));
        assertThat(s).doesNotContain("\r").doesNotContain("\n").isEqualTo("Merhaba Ali Bcc: evil@example.org");
    }

    @Test
    void campaignHtmlIsReducedToAnAllowList() {
        String dirty = "<p onclick=\"x()\">Merhaba {{name}}</p><script>alert(1)</script>"
                + "<a href=\"javascript:alert(1)\">x</a><a href=\"https://example.org\">ok</a>"
                + "<img src=\"https://example.org/a.png\"><iframe src=\"https://evil\"></iframe><style>p{}</style>";
        String clean = CampaignService.sanitizeHtml(dirty);
        assertThat(clean).contains("<p>Merhaba {{name}}</p>").contains("href=\"https://example.org\"")
                .contains("<img src=\"https://example.org/a.png\">")
                .doesNotContain("script").doesNotContain("onclick").doesNotContain("javascript")
                .doesNotContain("iframe").doesNotContain("style");
    }
}
