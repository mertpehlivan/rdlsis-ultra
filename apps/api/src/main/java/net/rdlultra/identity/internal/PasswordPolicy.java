package net.rdlultra.identity.internal;

import net.rdlultra.shared.domain.DomainException;

import java.util.Locale;

/** NIST 800-63B style: length over composition rules; reject obvious choices. */
final class PasswordPolicy {

    static final int MIN = 10;
    static final int MAX = 128;

    private PasswordPolicy() {
    }

    static void check(String password, String email) {
        if (password == null || password.length() < MIN) {
            throw new DomainException.Invalid("password_too_short", "Password must be at least " + MIN + " characters");
        }
        if (password.length() > MAX) {
            throw new DomainException.Invalid("password_too_long", "Password too long");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (email != null && lower.contains(email.toLowerCase(Locale.ROOT).split("@")[0])) {
            throw new DomainException.Invalid("password_contains_email", "Password must not contain the e-mail name");
        }
        if (password.chars().distinct().count() < 4) {
            throw new DomainException.Invalid("password_too_simple", "Password is too simple");
        }
    }
}
