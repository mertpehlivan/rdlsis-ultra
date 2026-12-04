package net.rdlultra.identity.internal;

import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import dev.samstevens.totp.exceptions.CodeGenerationException;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;

/**
 * RFC 6238 TOTP (SHA-1, 6 digits, 30 s) — compatible with common authenticator apps. One step of clock drift is
 * accepted either way. {@link #matchStep} returns the matched time step so the caller can refuse a step that was
 * already used (replay protection, security review L2).
 */
@Component
class TotpService {

    static final long PERIOD_SECONDS = 30;
    static final long NO_MATCH = -1;

    private final DefaultSecretGenerator secrets = new DefaultSecretGenerator(32);
    private final DefaultCodeGenerator generator = new DefaultCodeGenerator(HashingAlgorithm.SHA1);
    private final Clock clock;

    TotpService(Clock clock) {
        this.clock = clock;
    }

    String newSecret() {
        return secrets.generate();
    }

    /** Time step of the code (drift ±1) that is newer than {@code lastUsedStep}; {@link #NO_MATCH} otherwise. */
    long matchStep(String secret, String code, Long lastUsedStep) {
        if (code == null || !code.matches("\\d{6}")) {
            return NO_MATCH;
        }
        long now = Math.floorDiv(clock.millis() / 1000, PERIOD_SECONDS);
        long found = NO_MATCH;
        for (long step = now - 1; step <= now + 1; step++) {
            try {
                String expected = generator.generate(secret, step);
                if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), code.getBytes(StandardCharsets.US_ASCII))) {
                    found = step;
                }
            } catch (CodeGenerationException e) {
                return NO_MATCH;
            }
        }
        if (found == NO_MATCH || (lastUsedStep != null && found <= lastUsedStep)) {
            return NO_MATCH;
        }
        return found;
    }

    String otpauthUri(String secret, String account, String issuer) {
        String label = enc(issuer) + ":" + enc(account);
        return "otpauth://totp/" + label + "?secret=" + secret + "&issuer=" + enc(issuer)
                + "&algorithm=SHA1&digits=6&period=30";
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
