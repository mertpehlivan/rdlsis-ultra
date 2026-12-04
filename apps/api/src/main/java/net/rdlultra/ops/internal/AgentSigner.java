package net.rdlultra.ops.internal;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Request signing of docs/spec/agent-protocol.md §2 (mirror of agent/internal/auth): HMAC-SHA256 over seven LF-joined
 * lines — scheme, timestamp, nonce, method, escaped path, canonical query, SHA-256 of the body. The reference vector
 * pinned in the agent ({@code TestReferenceVector}) is pinned in {@code AgentSignerTest} as well.
 */
final class AgentSigner {

    static final String SCHEME = "ULTRA-HMAC-SHA256";
    static final String H_KEY_ID = "X-Ultra-Key-Id";
    static final String H_TIMESTAMP = "X-Ultra-Timestamp";
    static final String H_NONCE = "X-Ultra-Nonce";
    static final String H_SIGNATURE = "X-Ultra-Signature";

    private static final HexFormat HEX = HexFormat.of();

    private AgentSigner() {
    }

    /** Decodes the base64 key file content (padding optional); at least 32 bytes. */
    static byte[] decodeKey(String content) {
        String s = content == null ? "" : content.strip();
        byte[] key;
        try {
            key = Base64.getDecoder().decode(s);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("agent key is not base64");
        }
        if (key.length < 32) {
            throw new IllegalArgumentException("agent key too short (need >= 32 bytes)");
        }
        return key;
    }

    /** {@code "k-"} + first 16 hex chars of SHA-256(key). */
    static String keyId(byte[] key) {
        return "k-" + HEX.formatHex(sha256(key)).substring(0, 16);
    }

    /** Canonical query (§2): split on '&', pairs on the first '=', percent-decode ('+' literal), RFC 3986 re-encode, sort. */
    static String canonicalQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return "";
        }
        List<String[]> pairs = new ArrayList<>();
        for (String part : rawQuery.split("&", -1)) {
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            pairs.add(new String[]{rfc3986(percentDecode(k)), rfc3986(percentDecode(v))});
        }
        pairs.sort((a, b) -> {
            int c = a[0].compareTo(b[0]);
            return c != 0 ? c : a[1].compareTo(b[1]);
        });
        StringBuilder out = new StringBuilder();
        for (String[] p : pairs) {
            if (!out.isEmpty()) {
                out.append('&');
            }
            out.append(p[0]).append('=').append(p[1]);
        }
        return out.toString();
    }

    static String stringToSign(long timestamp, String nonce, String method, String escapedPath, String canonicalQuery,
                               byte[] body) {
        return String.join("\n", SCHEME, Long.toString(timestamp), nonce, method.toUpperCase(java.util.Locale.ROOT),
                escapedPath, canonicalQuery, HEX.formatHex(sha256(body == null ? new byte[0] : body)));
    }

    /** {@code "v1=" + hex(HMAC-SHA256(key, sts))}. */
    static String sign(byte[] key, String stringToSign) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return "v1=" + HEX.formatHex(mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 144 random bits, base64url without padding (24 chars of [A-Za-z0-9_-]). Never reused. */
    static String newNonce(SecureRandom random) {
        byte[] b = new byte[18];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** The four signature headers for one request (path and query exactly as sent). */
    static Map<String, String> headers(byte[] key, String method, String rawPath, String rawQuery, byte[] body,
                                       long timestamp, String nonce) {
        String sts = stringToSign(timestamp, nonce, method, rawPath, canonicalQuery(rawQuery), body);
        Map<String, String> h = new LinkedHashMap<>();
        h.put(H_KEY_ID, keyId(key));
        h.put(H_TIMESTAMP, Long.toString(timestamp));
        h.put(H_NONCE, nonce);
        h.put(H_SIGNATURE, sign(key, sts));
        return h;
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Like Go's url.PathUnescape: %XX decoded (malformed escapes rejected), '+' stays a literal plus. */
    static byte[] percentDecodeBytes(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        byte[] in = s.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < in.length; i++) {
            byte c = in[i];
            if (c == '%') {
                if (i + 2 >= in.length || Character.digit(in[i + 1], 16) < 0 || Character.digit(in[i + 2], 16) < 0) {
                    throw new IllegalArgumentException("malformed percent escape in query");
                }
                out.write(Character.digit(in[i + 1], 16) * 16 + Character.digit(in[i + 2], 16));
                i += 2;
            } else {
                out.write(c);
            }
        }
        return out.toByteArray();
    }

    private static byte[] percentDecode(String s) {
        return percentDecodeBytes(s);
    }

    /** Unreserved A-Z a-z 0-9 - . _ ~ kept, every other byte as %XX (upper-case hex). */
    static String rfc3986(byte[] bytes) {
        StringBuilder b = new StringBuilder(bytes.length);
        for (byte x : bytes) {
            int c = x & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.'
                    || c == '_' || c == '~') {
                b.append((char) c);
            } else {
                b.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
            }
        }
        return b.toString();
    }
}
