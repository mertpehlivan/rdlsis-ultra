package net.rdlultra.shared.logging;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PersonalDataMaskingTest {

    @Test
    void masksEmailsAndIdentityNumbers() {
        assertThat(PersonalDataMasking.mask("Invitation sent to ayse.yilmaz@example.edu.tr"))
                .isEqualTo("Invitation sent to a***@example.edu.tr");
        // 10000000146 is a checksum-valid TC kimlik number
        assertThat(PersonalDataMasking.isTcKimlik("10000000146")).isTrue();
        assertThat(PersonalDataMasking.mask("tckn=10000000146 ok")).isEqualTo("tckn=[TCKN] ok");
        assertThat(PersonalDataMasking.mask("other 12345678901")).isEqualTo("other [11-DIGITS]");
    }

    @Test
    void keepsOrcidUuidsAndTimestamps() {
        String s = "ORCID 0000-0002-1825-0097 person 0190a4b2-7c3e-7d11-8f00-123456789abc at 1730800000000";
        assertThat(PersonalDataMasking.mask(s)).isEqualTo(s);
        assertThat(PersonalDataMasking.mask(null)).isNull();
    }
}
