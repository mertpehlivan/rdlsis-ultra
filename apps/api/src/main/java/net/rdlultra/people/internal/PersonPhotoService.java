package net.rdlultra.people.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.people.PeopleEvents;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Researcher profile photo: upload and removal by the person or a manager acting for them, serving on the panel
 * and (for public profiles) on the public site. Raster images only, the type is decided from the file's own
 * bytes; the web client crops and scales to a square before upload, so photos stay small.
 */
@Service
@Transactional(readOnly = true)
class PersonPhotoService {

    static final int MAX_BYTES = 1024 * 1024;

    record Photo(String sha256, String contentType, byte[] bytes) {
    }

    private final JdbcTemplate jdbc;
    private final PersonRepository people;
    private final AuditLog audit;
    private final Clock clock;

    PersonPhotoService(JdbcTemplate jdbc, PersonRepository people, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.people = people;
        this.audit = audit;
        this.clock = clock;
    }

    Optional<Photo> forPerson(UUID personId) {
        return jdbc.query("select sha256, content_type, bytes from person_photo where person_id = ?",
                (rs, i) -> new Photo(rs.getString(1), rs.getString(2), rs.getBytes(3)), personId).stream().findFirst();
    }

    /** Photo of a public researcher profile (active, not erased, profile shown on the public site). */
    Optional<Photo> forPublicProfile(String slug) {
        return jdbc.query("""
                select f.sha256, f.content_type, f.bytes from person_photo f join person p on p.id = f.person_id
                where p.slug = ? and p.deleted_at is null and p.status = 'ACTIVE' and p.public_profile""",
                (rs, i) -> new Photo(rs.getString(1), rs.getString(2), rs.getBytes(3)), slug).stream().findFirst();
    }

    /** Photo of a colleague the caller may see in pickers and author lists ({@link ColleagueVisibility}). */
    Optional<Photo> forColleague(UUID personId, PeopleAccess.LookupScope scope) {
        java.util.List<Object> args = new java.util.ArrayList<>();
        args.add(personId);
        args.addAll(ColleagueVisibility.args(scope));
        return jdbc.query("""
                select f.sha256, f.content_type, f.bytes from person_photo f join person p on p.id = f.person_id
                where p.id = ? and """ + ColleagueVisibility.PREDICATE,
                (rs, i) -> new Photo(rs.getString(1), rs.getString(2), rs.getBytes(3)), args.toArray()).stream().findFirst();
    }

    @Transactional
    String replace(UUID personId, byte[] bytes, boolean byOwner) {
        Person p = load(personId);
        if (bytes.length == 0) {
            throw new DomainException.Invalid("photo_empty", "The file is empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw new DomainException.Invalid("photo_too_large", "The photo must not exceed 1 MB");
        }
        String type = detectType(bytes);
        String sha = sha256(bytes);
        String before = p.getPhotoObjectKey();
        jdbc.update("""
                insert into person_photo (person_id, sha256, content_type, bytes) values (?, ?, ?, ?)
                on conflict (person_id) do update set sha256 = excluded.sha256, content_type = excluded.content_type,
                  bytes = excluded.bytes, created_at = now()""", personId, sha, type, bytes);
        p.setPhoto(sha);
        if (byOwner) {
            p.touchedByUser(Instant.now(clock));
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("before", before == null ? "" : before);
        changes.put("after", sha);
        changes.put("contentType", type);
        changes.put("bytes", bytes.length);
        audit.record(AuditEntry.of("person.photo.update", "Person", personId).withSubject(personId).withChanges(changes));
        return sha;
    }

    @Transactional
    void remove(UUID personId, boolean byOwner) {
        Person p = load(personId);
        String before = p.getPhotoObjectKey();
        jdbc.update("delete from person_photo where person_id = ?", personId);
        if (before != null) {
            p.setPhoto(null);
            if (byOwner) {
                p.touchedByUser(Instant.now(clock));
            }
            audit.record(AuditEntry.of("person.photo.remove", "Person", personId).withSubject(personId)
                    .withChanges(Map.of("before", before)));
        }
    }

    /** KVKK erasure: the photo is personal data and goes with the rest (runs in the erasing transaction). */
    @EventListener
    void on(PeopleEvents.PersonErased e) {
        jdbc.update("delete from person_photo where person_id = ?", e.personId());
    }

    private Person load(UUID personId) {
        return people.findById(personId)
                .filter(p -> p.getStatus() != Person.Status.ERASED)
                .orElseThrow(() -> new DomainException.NotFound("Person", personId.toString()));
    }

    /** PNG, JPEG, WebP by signature; anything else (SVG included) is refused. */
    static String detectType(byte[] b) {
        if (startsWith(b, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (startsWith(b, 0, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (startsWith(b, 0, 'R', 'I', 'F', 'F') && startsWith(b, 8, 'W', 'E', 'B', 'P')) {
            return "image/webp";
        }
        throw new DomainException.Invalid("photo_unsupported_type", "Use a PNG, JPEG or WebP image");
    }

    private static boolean startsWith(byte[] b, int offset, int... sig) {
        if (b.length < offset + sig.length) {
            return false;
        }
        for (int i = 0; i < sig.length; i++) {
            if ((b[offset + i] & 0xFF) != sig[i]) {
                return false;
            }
        }
        return true;
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
