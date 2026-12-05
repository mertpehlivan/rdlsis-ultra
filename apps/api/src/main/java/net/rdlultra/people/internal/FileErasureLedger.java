package net.rdlultra.people.internal;

import net.rdlultra.people.ErasureLedger;
import net.rdlultra.shared.crypto.KekParticipant;
import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * KVKK erasure ledger outside the database: append-only JSON Lines ({@value #FILE}) in {@code app.erasure-ledger.dir}.
 *
 * <pre>
 * {"seq":N,"ts":"2026-01-01T00:00:00Z","op":"intent|committed|aborted","subject":"person:&lt;uuid&gt;",
 *  "prev":"&lt;mac of entry N-1 | genesis&gt;","kid":"&lt;key id&gt;","mac":"&lt;base64url HMAC-SHA256&gt;"}
 * </pre>
 * <p>
 * The MAC (key derived from the KEK, purpose {@value #PURPOSE}) covers every field including {@code prev}, so a
 * modified, removed or reordered line breaks the chain. A small head anchor ({@value #HEAD}: last seq + MAC, itself
 * MAC'd) detects a truncated tail. No personal data: only opaque person ids and timestamps.
 * <p>
 * Writes: JVM monitor + an exclusive {@link FileLock} on a sentinel byte far beyond EOF (several API replicas can share
 * the volume; readers are never blocked, also on Windows), then {@code force(true)} before the call returns. A torn
 * trailing line (crash mid-write, never acknowledged) is cut off by the next writer.
 * <p>
 * Keys (O6): {@code kid} names the KEK an entry was signed with (derived id, see {@link #ledgerKid}). Entries signed
 * with any KEK of the ring verify (current, next during a rotation, retired keys from the KEK history), so a ledger
 * from before a rotation stays verifiable. A KEK rotation re-chains the ledger ({@link #rekey()}): every entry is
 * re-signed with the new KEK (seq, time, operation and subject unchanged), written next to the file and moved over
 * it atomically; the previous file is kept as {@code erasure-ledger.jsonl.pre-<kid>-<epoch>}. A broken chain is never
 * re-signed. Readers notice the replaced file by its identity and re-read it.
 */
@Component
class FileErasureLedger implements ErasureLedger, KekParticipant {

    private static final Logger log = LoggerFactory.getLogger(FileErasureLedger.class);

    static final String FILE = "erasure-ledger.jsonl";
    static final String HEAD = "erasure-ledger.head";
    static final String GENESIS = "genesis";
    static final String PURPOSE = "erasure-ledger";
    private static final String HEAD_PURPOSE = "erasure-ledger-head";
    private static final String FORMAT = "erasure-ledger/v1";
    private static final long LOCK_POSITION = Long.MAX_VALUE - 1;
    private static final Pattern SUBJECT = Pattern.compile(
            "person:([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})");
    private static final Set<String> FIELDS = Set.of("seq", "ts", "op", "subject", "prev", "kid", "mac");
    private static final Map<Path, Object> PATH_LOCKS = new ConcurrentHashMap<>();

    enum Op {
        INTENT, COMMITTED, ABORTED;

        String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        static Op parse(String s) {
            for (Op o : values()) {
                if (o.wire().equals(s)) {
                    return o;
                }
            }
            throw new IllegalArgumentException("op");
        }
    }

    /** One parsed line; {@code authentic} = signed with a key of the ring and its MAC is valid. */
    record Entry(long seq, String ts, Op op, UUID personId, String prev, String kid, String mac, boolean authentic) {

        Instant at() {
            return Instant.parse(ts);
        }
    }

    private final Path dir;
    private final Path file;
    private final Path head;
    private final MasterKey key;
    private final Clock clock;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final AtomicLong reapplied = new AtomicLong();
    private volatile Instant lastReplayAt;

    // verification state, guarded by this
    private final List<Entry> entries = new ArrayList<>();
    private long offset;
    private long lines;
    private long lastSeq;
    private String lastMac = GENESIS;
    private String chainProblem;
    private String headProblem;
    private String readProblem;
    private String writeProblem;
    private String fileIdentity;
    // ledger kid → MAC key, rebuilt when the KEK ring changes
    private List<MasterKey.KeyInfo> ringSeen = List.of();
    private Map<String, MasterKey.MacKey> verifiers = Map.of();

    FileErasureLedger(@Value("${app.erasure-ledger.dir}") String dir, MasterKey key, Clock clock) {
        this.dir = Path.of(dir).toAbsolutePath().normalize();
        this.file = this.dir.resolve(FILE);
        this.head = this.dir.resolve(HEAD);
        this.key = key;
        this.clock = clock;
        try {
            ensureDir();
        } catch (IOException | RuntimeException e) {
            log.error("KVKK erasure ledger directory {} is not usable ({}); erasures will fail until it is",
                    this.dir, e.toString());
        }
        verifyFully();
        Status s = status();
        if (s.problem() != null) {
            log.error("KVKK erasure ledger {}: {}", this.dir, s.problem());
        } else {
            log.info("KVKK erasure ledger {}: {} entries, {} erasures, chain verified", this.dir, s.entries(), s.erasures());
        }
    }

    // ---------------------------------------------------------------- public API

    @Override
    public synchronized Status status() {
        refreshQuietly();
        Instant lastAt = entries.isEmpty() ? null : safeInstant(entries.getLast().ts());
        String problem = !writable() ? "directory not writable"
                : writeProblem != null ? writeProblem
                : readProblem != null ? readProblem
                : chainProblem != null ? chainProblem
                : headProblem;
        boolean verified = readProblem == null && chainProblem == null && headProblem == null;
        return new Status(writable() && writeProblem == null, lines, committedSubjects().size(), verified, lastAt,
                problem, reapplied.get(), lastReplayAt);
    }

    // ---------------------------------------------------------------- writing

    /**
     * Appends and forces one entry. Throws {@link DomainException.Failed} when the ledger cannot be written: an
     * erasure must not proceed without its proof.
     */
    Entry append(Op op, UUID personId) {
        // one writer per ledger file in this JVM (FileLock would throw OverlappingFileLockException otherwise)
        synchronized (PATH_LOCKS.computeIfAbsent(file, k -> new Object())) {
            synchronized (this) {
                return appendLocked(op, personId);
            }
        }
    }

    private Entry appendLocked(Op op, UUID personId) {
        try {
            ensureDir();
            for (int attempt = 1; ; attempt++) {
                String before = identity();
                try (FileChannel ch = FileChannel.open(file, Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ,
                        StandardOpenOption.WRITE), fileAttributes(true));
                     FileLock ignored = ch.lock(LOCK_POSITION, 1, false)) {
                    if (before != null && !before.equals(identity())) {
                        // re-chained by another replica while we waited for the lock: write to the new file
                        if (attempt < 3) {
                            continue;
                        }
                        throw new IOException("ledger file replaced while waiting for the lock");
                    }
                    checkIdentity();
                    refresh(ch);
                    if (ch.size() > offset) {
                        log.warn("KVKK erasure ledger: cutting a torn trailing entry ({} bytes)", ch.size() - offset);
                        ch.truncate(offset);
                    }
                    long seq = lastSeq + 1;
                    String ts = Instant.now(clock).toString();
                    String subject = "person:" + personId;
                    MasterKey.MacKey signer = key.macKeys().getFirst();
                    String kid = ledgerKid(signer);
                    String mac = signer.mac(PURPOSE, canonical(seq, ts, op.wire(), subject, lastMac, kid));
                    String line = "{\"seq\":" + seq + ",\"ts\":\"" + ts + "\",\"op\":\"" + op.wire() + "\",\"subject\":\""
                            + subject + "\",\"prev\":\"" + lastMac + "\",\"kid\":\"" + kid + "\",\"mac\":\"" + mac + "\"}\n";
                    ByteBuffer buf = ByteBuffer.wrap(line.getBytes(StandardCharsets.UTF_8));
                    long pos = offset;
                    while (buf.hasRemaining()) {
                        pos += ch.write(buf, pos);
                    }
                    ch.force(true);
                    refresh(ch);
                    writeHead(seq, mac);
                    writeProblem = null;
                    return entries.getLast();
                }
            }
        } catch (IOException | RuntimeException e) {
            writeProblem = "write failed: " + e.getClass().getSimpleName();
            log.error("KVKK erasure ledger write failed ({} person:{})", op.wire(), personId, e);
            throw new DomainException.Failed("erasure_ledger_unavailable", "The KVKK erasure ledger cannot be written");
        }
    }

    /** Best effort (after commit / rollback): a failure leaves the intent open for the reconciler. */
    void appendQuietly(Op op, UUID personId) {
        try {
            append(op, personId);
        } catch (RuntimeException e) {
            log.error("KVKK erasure ledger: {} entry for person:{} not written; the reconciler resolves it", op.wire(), personId);
        }
    }

    void beginInFlight(UUID personId) {
        inFlight.add(personId);
    }

    void endInFlight(UUID personId) {
        inFlight.remove(personId);
    }

    boolean inFlight(UUID personId) {
        return inFlight.contains(personId);
    }

    void recordReplay(int count, Instant at) {
        reapplied.addAndGet(count);
        lastReplayAt = at;
    }

    // ---------------------------------------------------------------- reading

    /** Re-reads and re-verifies the whole file (startup, periodic job). */
    synchronized void verifyFully() {
        reset();
        if (writable()) {
            writeProblem = null;
        }
        refreshQuietly();
    }

    /** Authentic entries in file order. */
    synchronized List<Entry> entries() {
        refreshQuietly();
        return entries.stream().filter(Entry::authentic).toList();
    }

    /** Persons with an authentic {@code committed} entry (their erasure must hold in the database). */
    synchronized Set<UUID> committedSubjects() {
        Set<UUID> out = new LinkedHashSet<>();
        for (Entry e : entries) {
            if (e.authentic() && e.op() == Op.COMMITTED) {
                out.add(e.personId());
            }
        }
        return out;
    }

    /** Authentic intents not followed by a committed/aborted entry of the same person. */
    synchronized List<Entry> unresolvedIntents() {
        refreshQuietly();
        Map<UUID, ArrayDeque<Entry>> open = new LinkedHashMap<>();
        for (Entry e : entries) {
            if (!e.authentic()) {
                continue;
            }
            if (e.op() == Op.INTENT) {
                open.computeIfAbsent(e.personId(), k -> new ArrayDeque<>()).addLast(e);
            } else {
                ArrayDeque<Entry> q = open.get(e.personId());
                if (q != null) {
                    q.pollFirst();
                }
            }
        }
        List<Entry> out = new ArrayList<>();
        open.values().forEach(out::addAll);
        out.sort(java.util.Comparator.comparingLong(Entry::seq));
        return out;
    }

    Path directory() {
        return dir;
    }

    @Override
    public List<PreCopy> preCopies() {
        List<PreCopy> out = new ArrayList<>();
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().startsWith(FILE + ".pre-") && Files.isRegularFile(p))
                    .forEach(p -> {
                        try {
                            out.add(new PreCopy(p.getFileName().toString(), Files.getLastModifiedTime(p).toInstant(),
                                    Files.size(p)));
                        } catch (IOException e) {
                            log.debug("erasure ledger copy {} unreadable: {}", p.getFileName(), e.toString());
                        }
                    });
        } catch (IOException e) {
            return List.of();
        }
        out.sort(java.util.Comparator.comparing(PreCopy::modifiedAt).thenComparing(PreCopy::name));
        return out;
    }

    @Override
    public synchronized List<String> prunePreCopies(Duration maxAge) {
        List<PreCopy> all = preCopies();
        Instant cutoff = Instant.now(clock).minus(maxAge);
        List<String> deleted = new ArrayList<>();
        for (int i = 0; i < all.size() - 1; i++) { // the newest copy always stays
            PreCopy c = all.get(i);
            if (c.modifiedAt().isBefore(cutoff)) {
                try {
                    Files.deleteIfExists(dir.resolve(c.name()));
                    deleted.add(c.name());
                } catch (IOException e) {
                    log.warn("erasure ledger copy {} could not be deleted: {}", c.name(), e.toString());
                }
            }
        }
        return deleted;
    }

    /** Ledger key id of the sealing KEK (new entries). */
    String keyId() {
        return ledgerKid(key.macKeys().getFirst());
    }

    /** The ledger's id of a KEK: the first 8 characters of its MAC of "kid" (purpose erasure-ledger-kid). */
    static String ledgerKid(MasterKey.MacKey k) {
        return k.mac(PURPOSE + "-kid", "kid").substring(0, 8);
    }

    private Map<String, MasterKey.MacKey> verifiers() {
        List<MasterKey.KeyInfo> ring = key.keys();
        if (!ring.equals(ringSeen)) {
            Map<String, MasterKey.MacKey> m = new LinkedHashMap<>();
            for (MasterKey.MacKey k : key.macKeys()) {
                m.putIfAbsent(ledgerKid(k), k);
            }
            verifiers = m;
            ringSeen = ring;
        }
        return verifiers;
    }

    // ---------------------------------------------------------------- KEK rotation

    @Override
    public String name() {
        return PURPOSE;
    }

    /**
     * Re-chains the ledger under the sealing KEK (O6 KEK rotation). Idempotent: a ledger already signed with the
     * sealing key is left alone. Refuses a ledger whose chain or head does not verify.
     */
    @Override
    public Map<String, Object> rekey() {
        synchronized (PATH_LOCKS.computeIfAbsent(file, k -> new Object())) {
            synchronized (this) {
                try {
                    return rekeyLocked();
                } catch (IOException e) {
                    throw new IllegalStateException("erasure ledger re-chain failed: " + e.getClass().getSimpleName(), e);
                }
            }
        }
    }

    private Map<String, Object> rekeyLocked() throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!Files.exists(file)) {
            out.put("entries", 0);
            out.put("rechained", false);
            return out;
        }
        try (FileChannel ch = FileChannel.open(file, Set.of(StandardOpenOption.READ, StandardOpenOption.WRITE));
             FileLock ignored = ch.lock(LOCK_POSITION, 1, false)) {
            reset();
            fileIdentity = identity();
            refresh(ch);
            if (ch.size() > offset) {
                log.warn("KVKK erasure ledger: cutting a torn trailing entry ({} bytes) before the re-chain", ch.size() - offset);
                ch.truncate(offset);
            }
            checkHead(false);
            if (readProblem != null || chainProblem != null || headProblem != null) {
                String p = readProblem != null ? readProblem : chainProblem != null ? chainProblem : headProblem;
                throw new IllegalStateException("the erasure ledger does not verify (" + p + "); it is not re-signed");
            }
            MasterKey.MacKey signer = key.macKeys().getFirst();
            String kid = ledgerKid(signer);
            out.put("entries", entries.size());
            Set<String> from = new LinkedHashSet<>();
            entries.forEach(e -> from.add(e.kid()));
            if (from.isEmpty() || from.equals(Set.of(kid))) {
                out.put("rechained", false);
                return out;
            }
            StringBuilder sb = new StringBuilder();
            String prev = GENESIS;
            for (Entry e : entries) {
                String subject = "person:" + e.personId();
                String mac = signer.mac(PURPOSE, canonical(e.seq(), e.ts(), e.op().wire(), subject, prev, kid));
                sb.append("{\"seq\":").append(e.seq()).append(",\"ts\":\"").append(e.ts()).append("\",\"op\":\"")
                        .append(e.op().wire()).append("\",\"subject\":\"").append(subject).append("\",\"prev\":\"")
                        .append(prev).append("\",\"kid\":\"").append(kid).append("\",\"mac\":\"").append(mac).append("\"}\n");
                prev = mac;
            }
            Path tmp = dir.resolve(FILE + ".rechain.tmp");
            Files.deleteIfExists(tmp);
            try (FileChannel w = FileChannel.open(tmp, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                    fileAttributes(true))) {
                ByteBuffer buf = ByteBuffer.wrap(sb.toString().getBytes(StandardCharsets.UTF_8));
                while (buf.hasRemaining()) {
                    w.write(buf);
                }
                w.force(true);
            }
            Path keep = dir.resolve(FILE + ".pre-" + String.join("-", from) + "-" + Instant.now(clock).getEpochSecond());
            Files.copy(file, keep, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.FileSystemException e) {
                // Windows (development) cannot replace a file this process holds open: rewrite it in place under the
                // lock (the previous content is kept in the .pre- copy, the new one in the temp file until done)
                ByteBuffer buf = ByteBuffer.wrap(sb.toString().getBytes(StandardCharsets.UTF_8));
                ch.truncate(0);
                ch.position(0);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
                Files.deleteIfExists(tmp);
            }
            writeHead(entries.getLast().seq(), prev);
            log.info("KVKK erasure ledger re-chained under the new KEK: {} entries (previous file kept as {})",
                    entries.size(), keep.getFileName());
            out.put("rechained", true);
            out.put("previousFile", keep.getFileName().toString());
        }
        verifyFully();
        if (chainProblem != null || headProblem != null) {
            throw new IllegalStateException("the re-chained erasure ledger does not verify: "
                    + (chainProblem != null ? chainProblem : headProblem));
        }
        return out;
    }

    /** Identity of the ledger file (inode / file key, else creation time), null when absent. */
    private String identity() {
        try {
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
            return a.fileKey() != null ? a.fileKey().toString() : a.creationTime().toString();
        } catch (IOException e) {
            return null;
        }
    }

    /** A replaced file (re-chain) is read again from the start. */
    private void checkIdentity() {
        String id = identity();
        if (fileIdentity != null && id != null && !fileIdentity.equals(id)) {
            reset();
        }
        fileIdentity = id;
    }

    // ---------------------------------------------------------------- internals

    private void reset() {
        entries.clear();
        offset = 0;
        lines = 0;
        lastSeq = 0;
        lastMac = GENESIS;
        chainProblem = null;
        headProblem = null;
        readProblem = null;
    }

    private void refreshQuietly() {
        try {
            if (!Files.exists(file)) {
                if (offset > 0) {
                    reset();
                }
            } else {
                checkIdentity();
                try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
                    refresh(ch);
                }
            }
            readProblem = null;
            checkHead(true);
        } catch (IOException | RuntimeException e) {
            readProblem = "ledger unreadable: " + e.getClass().getSimpleName();
        }
    }

    /** Consumes complete lines appended since the last read (a partial line being written is left for later). */
    private void refresh(FileChannel ch) throws IOException {
        long size = ch.size();
        if (size < offset) {
            reset();
        }
        if (size == offset) {
            return;
        }
        long length = size - offset;
        if (length > Integer.MAX_VALUE - 16) {
            throw new IOException("ledger too large");
        }
        ByteBuffer buf = ByteBuffer.allocate((int) length);
        long pos = offset;
        while (buf.hasRemaining()) {
            int n = ch.read(buf, pos);
            if (n < 0) {
                break;
            }
            pos += n;
        }
        byte[] bytes = buf.array();
        int filled = buf.position();
        int start = 0;
        for (int i = 0; i < filled; i++) {
            if (bytes[i] == '\n') {
                consume(new String(bytes, start, i - start, StandardCharsets.UTF_8));
                start = i + 1;
            }
        }
        offset += start;
    }

    private void consume(String line) {
        lines++;
        Entry parsed;
        try {
            parsed = parse(line);
        } catch (RuntimeException e) {
            problem("unreadable entry at line " + lines);
            return;
        }
        boolean authentic = true;
        MasterKey.MacKey signer = verifiers().get(parsed.kid());
        if (signer == null) {
            authentic = false;
            problem("entry " + parsed.seq() + " signed with an unknown key (kid " + parsed.kid() + ")");
        } else {
            String expected = signer.mac(PURPOSE, canonical(parsed.seq(), parsed.ts(), parsed.op().wire(),
                    "person:" + parsed.personId(), parsed.prev(), parsed.kid()));
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    parsed.mac().getBytes(StandardCharsets.US_ASCII))) {
                authentic = false;
                problem("invalid mac at entry " + parsed.seq());
            }
        }
        if (parsed.seq() != lastSeq + 1 || !parsed.prev().equals(lastMac)) {
            problem("chain broken at entry " + parsed.seq());
        }
        lastSeq = parsed.seq();
        lastMac = parsed.mac();
        entries.add(new Entry(parsed.seq(), parsed.ts(), parsed.op(), parsed.personId(), parsed.prev(), parsed.kid(),
                parsed.mac(), authentic));
    }

    private void problem(String text) {
        if (chainProblem == null) {
            chainProblem = text;
        }
    }

    private static Entry parse(String line) {
        JsonNode n = Json.MAPPER.readTree(line);
        if (!n.isObject() || n.size() != FIELDS.size()) {
            throw new IllegalArgumentException("shape");
        }
        Set<String> names = new HashSet<>();
        for (Iterator<String> it = n.propertyNames().iterator(); it.hasNext(); ) {
            names.add(it.next());
        }
        if (!names.equals(FIELDS) || !n.get("seq").isIntegralNumber()) {
            throw new IllegalArgumentException("fields");
        }
        String ts = n.get("ts").asString();
        Instant.parse(ts);
        Matcher m = SUBJECT.matcher(n.get("subject").asString());
        if (!m.matches()) {
            throw new IllegalArgumentException("subject");
        }
        return new Entry(n.get("seq").asLong(), ts, Op.parse(n.get("op").asString()), UUID.fromString(m.group(1)),
                n.get("prev").asString(), n.get("kid").asString(), n.get("mac").asString(), false);
    }

    static String canonical(long seq, String ts, String op, String subject, String prev, String kid) {
        return String.join("\n", FORMAT, Long.toString(seq), ts, op, subject, prev, kid);
    }

    private void writeHead(long seq, String mac) {
        try {
            String body = seq + "\n" + mac;
            String content = "{\"seq\":" + seq + ",\"mac\":\"" + mac + "\",\"hmac\":\"" + key.mac(HEAD_PURPOSE, body) + "\"}\n";
            Path tmp = dir.resolve(HEAD + ".tmp");
            Files.write(tmp, content.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, head, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, head, StandardCopyOption.REPLACE_EXISTING);
            }
            headProblem = null;
        } catch (IOException | RuntimeException e) {
            log.warn("KVKK erasure ledger: head anchor not updated ({})", e.toString());
        }
    }

    /** The head anchor may lag the file (crash between the two writes) but must never be ahead of it. */
    private void checkHead(boolean retry) throws IOException {
        headProblem = null;
        String content;
        try {
            content = Files.readString(head, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return;
        }
        long seq;
        String mac;
        try {
            JsonNode n = Json.MAPPER.readTree(content);
            seq = n.get("seq").asLong();
            mac = n.get("mac").asString();
            byte[] given = n.get("hmac").asString().getBytes(StandardCharsets.US_ASCII);
            boolean signed = false;
            for (MasterKey.MacKey k : key.macKeys()) { // any key of the ring (head written before a rotation)
                signed |= MessageDigest.isEqual(k.mac(HEAD_PURPOSE, seq + "\n" + mac).getBytes(StandardCharsets.US_ASCII), given);
            }
            if (!signed) {
                headProblem = "head anchor signature invalid";
                return;
            }
        } catch (RuntimeException e) {
            headProblem = "head anchor unreadable";
            return;
        }
        if (seq > lastSeq) {
            if (retry && Files.exists(file)) {
                // another replica may have appended between our file read and the head read
                try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
                    refresh(ch);
                }
                checkHead(false);
                return;
            }
            headProblem = "ledger truncated: head at entry " + seq + ", file ends at entry " + lastSeq;
            return;
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (e.seq() == seq) {
                if (!e.mac().equals(mac)) {
                    headProblem = "head anchor does not match entry " + seq;
                }
                return;
            }
        }
    }

    private boolean writable() {
        return Files.isDirectory(dir) && Files.isWritable(dir) && (!Files.exists(file) || Files.isWritable(file));
    }

    private void ensureDir() throws IOException {
        if (!Files.isDirectory(dir)) {
            Files.createDirectories(dir, fileAttributes(false));
        }
    }

    private static FileAttribute<?>[] fileAttributes(boolean file) {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return new FileAttribute<?>[0];
        }
        return new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString(file ? "rw-------" : "rwx------"))};
    }

    private static Instant safeInstant(String ts) {
        try {
            return Instant.parse(ts);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
