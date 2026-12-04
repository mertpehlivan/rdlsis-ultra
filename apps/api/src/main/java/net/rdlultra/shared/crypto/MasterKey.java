package net.rdlultra.shared.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Key-encryption key (KEK) used for envelope encryption of secrets stored in the database
 * (SMTP/MAW credentials, MFA secrets, per-person data keys).
 * Production fails fast when the key is missing; dev/test generate an ephemeral key.
 */
@Component
public class MasterKey {

    private static final Logger log = LoggerFactory.getLogger(MasterKey.class);
    private final byte[] kek;

    public MasterKey(@Value("${app.security.kek-base64:}") String kekBase64, Environment env) {
        if (kekBase64 == null || kekBase64.isBlank()) {
            if (env.acceptsProfiles(Profiles.of("prod"))) {
                throw new IllegalStateException("app.security.kek-base64 (APP_KEK_BASE64) must be set in production");
            }
            log.warn("No KEK configured; generating an ephemeral key. Encrypted data will not survive a restart.");
            this.kek = Aead.newKey();
        } else {
            this.kek = Base64.getDecoder().decode(kekBase64.strip());
            if (kek.length != 32) {
                throw new IllegalStateException("KEK must decode to 32 bytes");
            }
        }
    }

    public byte[] seal(byte[] plaintext, String purpose) {
        return Aead.encrypt(kek, plaintext, purpose.getBytes(StandardCharsets.UTF_8));
    }

    public byte[] open(byte[] sealed, String purpose) {
        return Aead.decrypt(kek, sealed, purpose.getBytes(StandardCharsets.UTF_8));
    }

    public byte[] sealString(String plaintext, String purpose) {
        return seal(plaintext.getBytes(StandardCharsets.UTF_8), purpose);
    }

    /**
     * HMAC-SHA256 under a purpose-specific key derived from the KEK (signed stateless tokens: contact-form
     * time tokens, unsubscribe links). Returns base64url without padding.
     */
    public String mac(String purpose, String data) {
        try {
            javax.crypto.Mac derive = javax.crypto.Mac.getInstance("HmacSHA256");
            derive.init(new javax.crypto.spec.SecretKeySpec(kek, "HmacSHA256"));
            byte[] subKey = derive.doFinal(("mac:" + purpose).getBytes(StandardCharsets.UTF_8));
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(subKey, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public String openString(byte[] sealed, String purpose) {
        return new String(open(sealed, purpose), StandardCharsets.UTF_8);
    }
}
