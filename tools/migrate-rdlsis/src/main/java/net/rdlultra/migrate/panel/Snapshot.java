package net.rdlultra.migrate.panel;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.source.SourceTables;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Encrypted snapshot of the rdl-sis rows ({@link SourceTables}).
 *
 * <p>File layout: {@code "RDLSNAP1"} · 16-byte random file id · records {@code [int32 length][12-byte nonce]
 * [AES-256-GCM ciphertext+tag]}. Each record encrypts up to 1 MiB of the gzip-compressed JSON document; the
 * additional data binds the file id, the record index and a "final" flag, so records cannot be reordered,
 * dropped or the file truncated without the read failing. The key (32 bytes) is generated per import session
 * by the API, kept sealed there and handed to the tool over stdin only; it never touches the disk.
 *
 * <p>Values keep their JDBC type ({@code {"$":"ts","v":"…"}} etc.) so a plan from a snapshot computes exactly
 * what a plan against the live source would.
 */
public final class Snapshot {

    private static final byte[] MAGIC = "RDLSNAP1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final int CHUNK = 1 << 20;
    private static final int FORMAT = 1;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Written(long bytes, String sha256, String fingerprint, Instant createdAt) {
    }

    public static final class SnapshotException extends IOException {
        private final String code;

        SnapshotException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private Snapshot() {
    }

    public static Written write(SourceTables t, Path file, byte[] key) throws IOException {
        requireKey(key);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.deleteIfExists(tmp);
        Instant created = Instant.now();
        MessageDigest sha = sha256();
        try (OutputStream fileOut = Files.newOutputStream(tmp);
             DigestOutputStream digest = new DigestOutputStream(fileOut, sha);
             EncryptingStream enc = new EncryptingStream(digest, key);
             GZIPOutputStream gz = new GZIPOutputStream(enc, 1 << 16);
             JsonGenerator g = Json.MAPPER.getFactory().createGenerator(gz)) {
            g.writeStartObject();
            g.writeNumberField("format", FORMAT);
            g.writeStringField("createdAt", created.toString());
            g.writeStringField("fingerprint", t.fingerprint());
            g.writeObjectFieldStart("tables");
            for (Map.Entry<String, List<Map<String, Object>>> e : t.tables().entrySet()) {
                g.writeArrayFieldStart(e.getKey());
                for (Map<String, Object> row : e.getValue()) {
                    g.writeStartObject();
                    for (Map.Entry<String, Object> c : row.entrySet()) {
                        g.writeFieldName(c.getKey());
                        value(g, c.getValue());
                    }
                    g.writeEndObject();
                }
                g.writeEndArray();
            }
            g.writeEndObject();
            g.writeEndObject();
        }
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-r-----"));
        } catch (UnsupportedOperationException ignored) {
            // non-POSIX file system (developer machine)
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return new Written(Files.size(file), HexFormat.of().formatHex(sha.digest()), t.fingerprint(), created);
    }

    public static SourceTables read(Path file, byte[] key) throws IOException {
        requireKey(key);
        if (!Files.isRegularFile(file)) {
            throw new SnapshotException("no_snapshot", "snapshot " + file + " not found");
        }
        JsonNode root;
        try (InputStream in = Files.newInputStream(file);
             DecryptingStream dec = new DecryptingStream(in, key);
             GZIPInputStream gz = new GZIPInputStream(dec, 1 << 16)) {
            root = Json.MAPPER.readTree(gz);
        }
        if (root == null || root.path("format").asInt() != FORMAT) {
            throw new SnapshotException("snapshot_corrupt", "unsupported snapshot format");
        }
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = root.path("tables").fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            List<Map<String, Object>> rows = new ArrayList<>(e.getValue().size());
            for (JsonNode r : e.getValue()) {
                Map<String, Object> row = new LinkedHashMap<>();
                r.fields().forEachRemaining(c -> row.put(c.getKey(), value(c.getValue())));
                rows.add(row);
            }
            tables.put(e.getKey(), rows);
        }
        return new SourceTables(tables, root.path("fingerprint").isTextual() ? root.path("fingerprint").asText() : null);
    }

    // ------------------------------------------------------------------ typed values

    private static void value(JsonGenerator g, Object v) throws IOException {
        if (v == null) {
            g.writeNull();
        } else if (v instanceof String s) {
            g.writeString(s);
        } else if (v instanceof Boolean b) {
            g.writeBoolean(b);
        } else {
            String[] tv = typed(v);
            g.writeStartObject();
            g.writeStringField("$", tv[0]);
            g.writeStringField("v", tv[1]);
            g.writeEndObject();
        }
    }

    private static String[] typed(Object v) {
        return switch (v) {
            case UUID u -> new String[]{"u", u.toString()};
            case Timestamp t -> new String[]{"ts", t.toLocalDateTime().toString()};
            case Date d -> new String[]{"d", d.toLocalDate().toString()};
            case Time t -> new String[]{"t", t.toLocalTime().toString()};
            case Integer i -> new String[]{"i", i.toString()};
            case Long l -> new String[]{"l", l.toString()};
            case Short s -> new String[]{"s", s.toString()};
            case BigDecimal n -> new String[]{"n", n.toString()};
            case Double d -> new String[]{"f", Double.toString(d)};
            case Float f -> new String[]{"F", Float.toString(f)};
            case byte[] b -> new String[]{"b", Base64.getEncoder().encodeToString(b)};
            case OffsetDateTime o -> new String[]{"odt", o.toString()};
            case LocalDateTime l -> new String[]{"ldt", l.toString()};
            case LocalDate l -> new String[]{"ld", l.toString()};
            default -> new String[]{"x", v.toString()};
        };
    }

    private static Object value(JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        if (n.isTextual()) {
            return n.asText();
        }
        if (n.isBoolean()) {
            return n.asBoolean();
        }
        String t = n.path("$").asText();
        String v = n.path("v").asText();
        return switch (t) {
            case "u" -> UUID.fromString(v);
            case "ts" -> Timestamp.valueOf(LocalDateTime.parse(v));
            case "d" -> Date.valueOf(LocalDate.parse(v));
            case "t" -> Time.valueOf(LocalTime.parse(v));
            case "i" -> Integer.valueOf(v);
            case "l" -> Long.valueOf(v);
            case "s" -> Short.valueOf(v);
            case "n" -> new BigDecimal(v);
            case "f" -> Double.valueOf(v);
            case "F" -> Float.valueOf(v);
            case "b" -> Base64.getDecoder().decode(v);
            case "odt" -> OffsetDateTime.parse(v);
            case "ldt" -> LocalDateTime.parse(v);
            case "ld" -> LocalDate.parse(v);
            default -> v;
        };
    }

    // ------------------------------------------------------------------ AES-256-GCM record streams

    private static void requireKey(byte[] key) throws SnapshotException {
        if (key == null || key.length != 32) {
            throw new SnapshotException("snapshot_key_missing", "snapshot key (32 bytes) missing");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] aad(byte[] fileId, long index, boolean last) {
        return ByteBuffer.allocate(fileId.length + 9).put(fileId).putLong(index).put((byte) (last ? 1 : 0)).array();
    }

    private static Cipher cipher(int mode, byte[] key, byte[] nonce, byte[] aad) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD(aad);
            return c;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class EncryptingStream extends FilterOutputStream {
        private final byte[] key;
        private final byte[] fileId = new byte[16];
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream(CHUNK);
        private final DataOutputStream data;
        private long index;
        private boolean closed;

        EncryptingStream(OutputStream out, byte[] key) throws IOException {
            super(out);
            this.key = key.clone();
            RANDOM.nextBytes(fileId);
            out.write(MAGIC);
            out.write(fileId);
            data = new DataOutputStream(out);
        }

        @Override
        public void write(int b) throws IOException {
            buf.write(b);
            if (buf.size() >= CHUNK) {
                flushRecord(false);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int n = Math.min(len, CHUNK - buf.size());
                buf.write(b, off, n);
                off += n;
                len -= n;
                if (buf.size() >= CHUNK) {
                    flushRecord(false);
                }
            }
        }

        private void flushRecord(boolean last) throws IOException {
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            byte[] ct;
            try {
                ct = cipher(Cipher.ENCRYPT_MODE, key, nonce, aad(fileId, index++, last)).doFinal(buf.toByteArray());
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
            buf.reset();
            data.writeInt(ct.length);
            data.write(nonce);
            data.write(ct);
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            flushRecord(true);
            java.util.Arrays.fill(key, (byte) 0);
            super.close();
        }
    }

    private static final class DecryptingStream extends InputStream {
        private final DataInputStream in;
        private final byte[] key;
        private final byte[] fileId = new byte[16];
        private byte[] plain = new byte[0];
        private int pos;
        private long index;
        private boolean done;

        DecryptingStream(InputStream raw, byte[] key) throws IOException {
            this.in = new DataInputStream(raw);
            this.key = key.clone();
            byte[] magic = new byte[MAGIC.length];
            try {
                in.readFully(magic);
                in.readFully(fileId);
            } catch (EOFException e) {
                throw new SnapshotException("snapshot_corrupt", "snapshot file truncated");
            }
            if (!java.util.Arrays.equals(magic, MAGIC)) {
                throw new SnapshotException("snapshot_corrupt", "not an RDL Ultra snapshot");
            }
        }

        private boolean next() throws IOException {
            if (done) {
                return false;
            }
            int len;
            byte[] nonce = new byte[12];
            byte[] ct;
            try {
                len = in.readInt();
                if (len < 16 || len > CHUNK + 16) {
                    throw new SnapshotException("snapshot_corrupt", "bad record length");
                }
                in.readFully(nonce);
                ct = new byte[len];
                in.readFully(ct);
            } catch (EOFException e) {
                throw new SnapshotException("snapshot_corrupt", "snapshot file truncated");
            }
            long i = index++;
            try {
                plain = cipher(Cipher.DECRYPT_MODE, key, nonce, aad(fileId, i, false)).doFinal(ct);
            } catch (AEADBadTagException notIntermediate) {
                try {
                    plain = cipher(Cipher.DECRYPT_MODE, key, nonce, aad(fileId, i, true)).doFinal(ct);
                    done = true;
                    if (in.read() != -1) {
                        throw new SnapshotException("snapshot_corrupt", "data after the final record");
                    }
                } catch (AEADBadTagException e) {
                    throw new SnapshotException(i == 0 ? "snapshot_key_mismatch" : "snapshot_corrupt",
                            i == 0 ? "snapshot cannot be decrypted with this session's key" : "snapshot record " + i + " is corrupt");
                } catch (GeneralSecurityException e) {
                    throw new IOException(e);
                }
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
            pos = 0;
            return true;
        }

        @Override
        public int read() throws IOException {
            while (pos >= plain.length) {
                if (!next()) {
                    return -1;
                }
            }
            return plain[pos++] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            while (pos >= plain.length) {
                if (!next()) {
                    return -1;
                }
            }
            int n = Math.min(len, plain.length - pos);
            System.arraycopy(plain, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            java.util.Arrays.fill(key, (byte) 0);
            in.close();
        }
    }
}
