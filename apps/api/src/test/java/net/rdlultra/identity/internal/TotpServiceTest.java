package net.rdlultra.identity.internal;

import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** Security review L2: a TOTP code is accepted once; drift of one step either way still works. */
class TotpServiceTest {

    @Test
    void codesAreSingleUseAndOlderStepsAreRefused() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T10:00:15Z"), ZoneOffset.UTC);
        TotpService totp = new TotpService(clock);
        String secret = totp.newSecret();
        long now = clock.millis() / 1000 / 30;
        String code = new DefaultCodeGenerator(HashingAlgorithm.SHA1).generate(secret, now);

        long step = totp.matchStep(secret, code, null);
        assertThat(step).isEqualTo(now);
        // replay of the same code (same step) is refused
        assertThat(totp.matchStep(secret, code, step)).isEqualTo(TotpService.NO_MATCH);
        // the previous step's code is older than the last accepted one → refused
        String previous = new DefaultCodeGenerator(HashingAlgorithm.SHA1).generate(secret, now - 1);
        assertThat(totp.matchStep(secret, previous, step)).isEqualTo(TotpService.NO_MATCH);
        // the next step (clock drift) is still accepted once
        String next = new DefaultCodeGenerator(HashingAlgorithm.SHA1).generate(secret, now + 1);
        assertThat(totp.matchStep(secret, next, step)).isEqualTo(now + 1);
        assertThat(totp.matchStep(secret, "12345", null)).isEqualTo(TotpService.NO_MATCH);
    }
}
