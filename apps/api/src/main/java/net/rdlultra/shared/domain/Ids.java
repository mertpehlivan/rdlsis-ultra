package net.rdlultra.shared.domain;

import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;

import java.security.SecureRandom;
import java.util.UUID;

/** Identifier generation: UUIDv7 primary keys and short public ids for URLs. */
public final class Ids {

    private static final TimeBasedEpochGenerator UUID_V7 = Generators.timeBasedEpochGenerator();
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Crockford-style base32 without ambiguous letters (i, l, o, u). */
    private static final char[] ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz".toCharArray();

    private Ids() {
    }

    public static UUID newId() {
        return UUID_V7.generate();
    }

    /** 10-char lowercase public id (~50 bits); uniqueness enforced by a DB constraint. */
    public static String newPublicId() {
        char[] out = new char[10];
        for (int i = 0; i < out.length; i++) {
            out[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        }
        return new String(out);
    }

    /** URL-safe random token (for invitations, password resets, setup). */
    public static String newSecretToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
