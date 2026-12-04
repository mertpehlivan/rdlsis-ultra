package net.rdlultra.shared.crypto;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

/** AES-256-GCM authenticated encryption. Output layout: 12-byte nonce || ciphertext+tag. */
public final class Aead {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int NONCE_LEN = 12;
    private static final int TAG_BITS = 128;

    private Aead() {
    }

    public static byte[] newKey() {
        try {
            KeyGenerator kg = KeyGenerator.getInstance("AES");
            kg.init(256, RANDOM);
            return kg.generateKey().getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] encrypt(byte[] key, byte[] plaintext, byte[] associatedData) {
        try {
            byte[] nonce = new byte[NONCE_LEN];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, toKey(key), new GCMParameterSpec(TAG_BITS, nonce));
            if (associatedData != null) {
                c.updateAAD(associatedData);
            }
            byte[] ct = c.doFinal(plaintext);
            return ByteBuffer.allocate(NONCE_LEN + ct.length).put(nonce).put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("encryption failed", e);
        }
    }

    public static byte[] decrypt(byte[] key, byte[] sealed, byte[] associatedData) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, toKey(key), new GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_LEN));
            if (associatedData != null) {
                c.updateAAD(associatedData);
            }
            return c.doFinal(sealed, NONCE_LEN, sealed.length - NONCE_LEN);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("decryption failed", e);
        }
    }

    private static SecretKey toKey(byte[] key) {
        if (key.length != 32) {
            throw new IllegalArgumentException("AES-256 key must be 32 bytes");
        }
        return new SecretKeySpec(key, "AES");
    }
}
