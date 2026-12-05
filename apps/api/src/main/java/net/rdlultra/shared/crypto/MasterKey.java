package net.rdlultra.shared.crypto;

import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Key-encryption key (KEK) ring used for envelope encryption of secrets stored in the database (SMTP/MAW
 * credentials, MFA secrets, per-person data keys, offsite credentials, setup drafts, support tracking tokens) and for
 * purpose-derived MAC keys (unsubscribe links, contact-form tokens, the KVKK erasure ledger).
 *
 * <h2>Keys (O6, kurulum-yonetimi §5.4)</h2>
 * <ul>
 *   <li><b>current</b>: {@code app.security.kek-base64} — in production the config-tree file {@code APP_KEK_BASE64},
 *       re-read live from {@code app.security.kek-dir} so that a rotation needs no restart;</li>
 *   <li><b>next</b> (only during a rotation): file {@code APP_KEK_NEXT_BASE64}. When present it is the
 *       <em>sealing</em> key: new values and new MACs use it, the re-seal job moves existing values to it;</li>
 *   <li><b>retired</b>: file {@code APP_KEK_HISTORY} — earlier KEKs, each sealed with the current (or next) KEK by
 *       the host agent. Retired keys only open (values of a restored pre-rotation backup, old ledger entries) and
 *       verify MACs within the grace window ({@code app.security.kek-mac-grace}, default 90 days: links in e-mails).</li>
 * </ul>
 * Every value sealed since O6 starts with {@code 0x52 0x4B 0x01} and the 4-byte key id ({@link #kidOf(byte[])}),
 * followed by {@code nonce || ciphertext+tag} (AES-256-GCM, associated data = purpose). Older values have no header and
 * are opened by trying every key. Key id = first 4 bytes of SHA-256("rdlultra-kek-id:" || key), hex (the agent computes
 * the same). Production fails fast when no KEK is set; dev/test generate an ephemeral key.
 */
@Component
public class MasterKey {

    private static final Logger log = LoggerFactory.getLogger(MasterKey.class);
    static final byte[] MAGIC = {0x52, 0x4B, 0x01};
    static final int HEADER = MAGIC.length + 4;
    public static final String FILE_CURRENT = "APP_KEK_BASE64";
    public static final String FILE_NEXT = "APP_KEK_NEXT_BASE64";
    public static final String FILE_HISTORY = "APP_KEK_HISTORY";
    private static final String HISTORY_SCHEMA = "rdlultra.kek-history/v1";
    private static final Duration RELOAD_EVERY = Duration.ofSeconds(2);

    /** A key of the ring: id, role and (retired keys) when it was retired. Never carries key material. */
    public record KeyInfo(String kid, String role, Instant retiredAt) {
    }

    /** A MAC key of the ring (the erasure ledger verifies entries signed with any key it knows). */
    public interface MacKey {
        String kid();

        String role();

        String mac(String purpose, String data);
    }

    /** No key of the ring opens this value (e.g. sealed with a KEK whose history is not installed). */
    public static class KeyUnavailableException extends IllegalStateException {
        public KeyUnavailableException(String message) {
            super(message);
        }
    }

    private record K(String kid, byte[] key, String role, Instant retiredAt) implements MacKey {
        @Override
        public String mac(String purpose, String data) {
            return MasterKey.mac(key, purpose, data);
        }
    }

    private record Ring(K current, K next, List<K> retired, Map<String, K> byKid, String stamp) {
        K sealing() {
            return next != null ? next : current;
        }
    }

    private final Path dir;
    private final Duration macGrace;
    private final Clock clock;
    private final String fallbackBase64;
    private final byte[] ephemeral;
    private volatile Ring ring;
    private volatile long checkedAt;
    private volatile String loadProblem;

    /** Tests and tools: a single key, no files. */
    public static MasterKey of(String kekBase64, Environment env) {
        return new MasterKey(kekBase64, "", Duration.ofDays(90), env, Clock.systemUTC());
    }

    public MasterKey(@Value("${app.security.kek-base64:}") String kekBase64,
                     @Value("${app.security.kek-dir:}") String kekDir,
                     @Value("${app.security.kek-mac-grace:P90D}") Duration macGrace,
                     Environment env, Clock clock) {
        this.dir = kekDir == null || kekDir.isBlank() ? null : Path.of(kekDir);
        this.macGrace = macGrace;
        this.clock = clock;
        this.fallbackBase64 = kekBase64 == null ? "" : kekBase64.strip();
        boolean fileKey = dir != null && Files.isRegularFile(dir.resolve(FILE_CURRENT));
        if (fallbackBase64.isEmpty() && !fileKey) {
            if (env.acceptsProfiles(Profiles.of("prod"))) {
                throw new IllegalStateException("app.security.kek-base64 (APP_KEK_BASE64) must be set in production");
            }
            log.warn("No KEK configured; generating an ephemeral key. Encrypted data will not survive a restart.");
            this.ephemeral = Aead.newKey();
        } else {
            this.ephemeral = null;
        }
        this.ring = load();
        Ring r = ring;
        log.info("KEK ring: current {}{}, {} retired key(s)", r.current().kid(),
                r.next() == null ? "" : ", sealing with next " + r.next().kid(), r.retired().size());
    }

    // ------------------------------------------------------------------ sealing

    public byte[] seal(byte[] plaintext, String purpose) {
        K k = ring().sealing();
        byte[] ct = Aead.encrypt(k.key(), plaintext, purpose.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[HEADER + ct.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        System.arraycopy(HexFormat.of().parseHex(k.kid()), 0, out, MAGIC.length, 4);
        System.arraycopy(ct, 0, out, HEADER, ct.length);
        return out;
    }

    public byte[] open(byte[] sealed, String purpose) {
        Ring r = ring();
        byte[] aad = purpose.getBytes(StandardCharsets.UTF_8);
        String kid = kidOf(sealed);
        if (kid != null) {
            K k = r.byKid().get(kid);
            if (k != null) {
                try {
                    return Aead.decrypt(k.key(), Arrays.copyOfRange(sealed, HEADER, sealed.length), aad);
                } catch (IllegalStateException e) {
                    // fall through: a legacy value whose random nonce happens to start like a header
                }
            }
        }
        for (K k : order(r)) {
            try {
                return Aead.decrypt(k.key(), sealed, aad);
            } catch (IllegalStateException e) {
                // next key
            }
        }
        if (kid != null && !r.byKid().containsKey(kid)) {
            throw new KeyUnavailableException("value sealed with KEK " + kid + ", which is not in the key ring");
        }
        throw new IllegalStateException("decryption failed");
    }

    public byte[] sealString(String plaintext, String purpose) {
        return seal(plaintext.getBytes(StandardCharsets.UTF_8), purpose);
    }

    public String openString(byte[] sealed, String purpose) {
        return new String(open(sealed, purpose), StandardCharsets.UTF_8);
    }

    /** The key id in a value's header, or null for a value sealed before O6 (no header). */
    public static String kidOf(byte[] sealed) {
        if (sealed == null || sealed.length < HEADER + 12 + 16) {
            return null;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (sealed[i] != MAGIC[i]) {
                return null;
            }
        }
        return HexFormat.of().formatHex(sealed, MAGIC.length, HEADER);
    }

    /** The 7-byte header of values sealed with the given key (for counting in SQL). */
    public static byte[] headerOf(String kid) {
        byte[] h = new byte[HEADER];
        System.arraycopy(MAGIC, 0, h, 0, MAGIC.length);
        System.arraycopy(HexFormat.of().parseHex(kid), 0, h, MAGIC.length, 4);
        return h;
    }

    /** Re-seals a value with the sealing key; returns null when it already is (nothing to write). */
    public byte[] reseal(byte[] sealed, String purpose) {
        if (sealingKid().equals(kidOf(sealed))) {
            return null;
        }
        byte[] plain = open(sealed, purpose);
        try {
            return seal(plain, purpose);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    // ------------------------------------------------------------------ MACs

    /**
     * HMAC-SHA256 under a purpose-specific key derived from the sealing KEK (signed stateless tokens: contact-form
     * time tokens, unsubscribe links). Returns base64url without padding.
     */
    public String mac(String purpose, String data) {
        return mac(ring().sealing().key(), purpose, data);
    }

    /**
     * Verifies a MAC made by {@link #mac}: the sealing, current and next keys, and retired keys within the grace
     * window (links in e-mails sent before a rotation keep working for {@code app.security.kek-mac-grace}).
     */
    public boolean macMatches(String purpose, String data, String mac) {
        if (mac == null) {
            return false;
        }
        byte[] given = mac.getBytes(StandardCharsets.UTF_8);
        Ring r = ring();
        Instant oldest = clock.instant().minus(macGrace);
        boolean ok = false;
        for (K k : order(r)) {
            if (k.retiredAt() != null && k.retiredAt().isBefore(oldest)) {
                continue;
            }
            ok |= MessageDigest.isEqual(mac(k.key(), purpose, data).getBytes(StandardCharsets.UTF_8), given);
        }
        return ok;
    }

    /** Every key of the ring as a MAC key, sealing key first (no grace limit: the erasure ledger is a record). */
    public List<MacKey> macKeys() {
        return List.copyOf(order(ring()));
    }

    /** The MAC key with this KEK id, or null. */
    public MacKey macKey(String kid) {
        return ring().byKid().get(kid);
    }

    private static String mac(byte[] key, String purpose, String data) {
        try {
            Mac derive = Mac.getInstance("HmacSHA256");
            derive.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] subKey = derive.doFinal(("mac:" + purpose).getBytes(StandardCharsets.UTF_8));
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(subKey, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ ring

    public String sealingKid() {
        return ring().sealing().kid();
    }

    public String currentKid() {
        return ring().current().kid();
    }

    /** The next KEK's id during a rotation, else null. */
    public String nextKid() {
        K n = ring().next();
        return n == null ? null : n.kid();
    }

    /** The ring without key material: current, next, retired (oldest first). */
    public List<KeyInfo> keys() {
        Ring r = ring();
        List<KeyInfo> out = new ArrayList<>();
        out.add(new KeyInfo(r.current().kid(), "current", null));
        if (r.next() != null) {
            out.add(new KeyInfo(r.next().kid(), "next", null));
        }
        r.retired().forEach(k -> out.add(new KeyInfo(k.kid(), "retired", k.retiredAt())));
        return out;
    }

    public Duration macGrace() {
        return macGrace;
    }

    /** Why the key files could not be (re)loaded (the previous ring stays in use), or null. */
    public String loadProblem() {
        return loadProblem;
    }

    /** Re-reads the key files now (the rotation driver calls it before each phase). */
    public synchronized void reload() {
        checkedAt = 0;
        ring();
    }

    private Ring ring() {
        Ring r = ring;
        if (dir == null) {
            return r;
        }
        long now = System.nanoTime();
        if (checkedAt != 0 && now - checkedAt < RELOAD_EVERY.toNanos()) {
            return r;
        }
        synchronized (this) {
            if (checkedAt != 0 && System.nanoTime() - checkedAt < RELOAD_EVERY.toNanos()) {
                return ring;
            }
            checkedAt = System.nanoTime();
            if (!stamp().equals(ring.stamp())) {
                try {
                    Ring fresh = load();
                    if (!fresh.current().kid().equals(ring.current().kid()) || !java.util.Objects.equals(
                            fresh.next() == null ? null : fresh.next().kid(), ring.next() == null ? null : ring.next().kid())
                            || fresh.retired().size() != ring.retired().size()) {
                        log.info("KEK ring reloaded: current {}{}, {} retired key(s)", fresh.current().kid(),
                                fresh.next() == null ? "" : ", sealing with next " + fresh.next().kid(), fresh.retired().size());
                    }
                    ring = fresh;
                    loadProblem = null;
                } catch (RuntimeException e) {
                    loadProblem = e.getMessage();
                    log.error("KEK files could not be reloaded ({}); keeping the previous key ring", e.getMessage());
                }
            }
            return ring;
        }
    }

    private static List<K> order(Ring r) {
        List<K> out = new ArrayList<>(2 + r.retired().size());
        out.add(r.sealing());
        if (r.next() != null) {
            out.add(r.current());
        }
        for (int i = r.retired().size() - 1; i >= 0; i--) { // newest retired first
            out.add(r.retired().get(i));
        }
        return out;
    }

    private String stamp() {
        if (dir == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String f : List.of(FILE_CURRENT, FILE_NEXT, FILE_HISTORY)) {
            try {
                BasicFileAttributes a = Files.readAttributes(dir.resolve(f), BasicFileAttributes.class);
                sb.append(f).append(':').append(a.lastModifiedTime().toMillis()).append(':').append(a.size())
                        .append(':').append(a.fileKey()).append(';');
            } catch (IOException e) {
                sb.append(f).append(":-;");
            }
        }
        return sb.toString();
    }

    private Ring load() {
        String stamp = stamp();
        byte[] cur = ephemeral;
        String curText = readFile(FILE_CURRENT);
        if (curText != null) {
            cur = decode(curText, FILE_CURRENT);
        } else if (!fallbackBase64.isEmpty()) {
            cur = decode(fallbackBase64, "app.security.kek-base64");
        }
        K current = new K(kid(cur), cur, "current", null);
        String nextText = readFile(FILE_NEXT);
        K next = null;
        if (nextText != null) {
            byte[] n = decode(nextText, FILE_NEXT);
            if (!Arrays.equals(n, cur)) {
                next = new K(kid(n), n, "next", null);
            }
        }
        List<K> retired = new ArrayList<>();
        String hist = readFile(FILE_HISTORY);
        if (hist != null) {
            retired.addAll(openHistory(hist, current, next));
        }
        Map<String, K> byKid = new LinkedHashMap<>();
        retired.forEach(k -> byKid.put(k.kid(), k));
        byKid.put(current.kid(), current);
        if (next != null) {
            byKid.put(next.kid(), next);
        }
        String nextKid = next == null ? null : next.kid();
        retired.removeIf(k -> k.kid().equals(current.kid()) || k.kid().equals(nextKid));
        return new Ring(current, next, Collections.unmodifiableList(retired), Collections.unmodifiableMap(byKid), stamp);
    }

    private List<K> openHistory(String text, K current, K next) {
        JsonNode n = Json.MAPPER.readTree(text);
        if (!HISTORY_SCHEMA.equals(n.path("schema").asString(""))) {
            throw new IllegalStateException(FILE_HISTORY + ": unknown schema");
        }
        String sealedWith = n.path("sealedWith").asString("");
        List<K> out = new ArrayList<>();
        JsonNode entries = n.path("entries");
        if (!entries.isArray() || entries.isEmpty()) {
            return out;
        }
        K with = current.kid().equals(sealedWith) ? current : next != null && next.kid().equals(sealedWith) ? next : null;
        if (with == null) {
            throw new IllegalStateException(FILE_HISTORY + " is sealed with KEK " + sealedWith + ", which is neither the current nor the next KEK");
        }
        for (JsonNode e : entries) {
            String kid = e.path("kid").asString("");
            byte[] key = Aead.decrypt(with.key(), Base64.getDecoder().decode(e.path("sealed").asString("")),
                    ("rdlultra-kek-history:" + kid).getBytes(StandardCharsets.UTF_8));
            if (key.length != 32 || !kid(key).equals(kid)) {
                throw new IllegalStateException(FILE_HISTORY + ": entry " + kid + " does not match its key");
            }
            String at = e.path("retiredAt").asString("");
            out.add(new K(kid, key, "retired", at.isEmpty() ? Instant.EPOCH : Instant.parse(at)));
        }
        out.sort(java.util.Comparator.comparing(K::retiredAt));
        return out;
    }

    private String readFile(String name) {
        if (dir == null) {
            return null;
        }
        try {
            String s = Files.readString(dir.resolve(name), StandardCharsets.UTF_8).strip();
            return s.isEmpty() ? null : s;
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new IllegalStateException(name + " unreadable: " + e.getClass().getSimpleName());
        }
    }

    private static byte[] decode(String b64, String what) {
        byte[] k;
        try {
            k = Base64.getDecoder().decode(b64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(what + " is not base64");
        }
        if (k.length != 32) {
            throw new IllegalStateException("KEK must decode to 32 bytes (" + what + ")");
        }
        return k;
    }

    /** Public id of a KEK: hex of the first 4 bytes of SHA-256("rdlultra-kek-id:" || key). */
    public static String kid(byte[] key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("rdlultra-kek-id:".getBytes(StandardCharsets.US_ASCII));
            md.update(key);
            return HexFormat.of().formatHex(md.digest(), 0, 4);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
