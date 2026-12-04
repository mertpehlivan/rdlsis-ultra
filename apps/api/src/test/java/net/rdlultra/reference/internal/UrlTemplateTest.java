package net.rdlultra.reference.internal;

import net.rdlultra.shared.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Review: identifier URL templates are rendered as links — only absolute http(s) templates are accepted. */
class UrlTemplateTest {

    @Test
    void onlyHttpTemplates() {
        assertThatCode(() -> ReferenceService.checkUrlTemplates(Map.of("url", "https://orcid.org/{v}"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> ReferenceService.checkUrlTemplates(Map.of("url", "javascript:alert('{v}')")))
                .isInstanceOf(DomainException.Invalid.class);
        assertThatThrownBy(() -> ReferenceService.checkUrlTemplates(Map.of("url", "//evil.example/{v}")))
                .isInstanceOf(DomainException.Invalid.class);
        assertThatThrownBy(() -> ReferenceService.checkUrlTemplates(Map.of("url", "data:text/html,{v}")))
                .isInstanceOf(DomainException.Invalid.class);
    }
}
