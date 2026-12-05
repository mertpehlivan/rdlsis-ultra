package net.rdlultra.platform.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.platform.InstitutionInfo.Institution;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Institution logo: upload (admin), public serving, removal. The type is decided from the file's own bytes, never
 * from the declared Content-Type. SVG is accepted only without active content (scripts, event handlers,
 * javascript: URLs, foreignObject, external references) and is always served with a sandboxing CSP.
 */
@Service
@Transactional(readOnly = true)
class InstitutionLogoService {

    static final int MAX_BYTES = 512 * 1024;

    /** Active SVG content that must not appear in a logo (case-insensitive). */
    private static final Pattern SVG_ACTIVE = Pattern.compile(
            "<\\s*script|<\\s*foreignobject|<\\s*iframe|<\\s*embed|<\\s*object|\\son[a-z]+\\s*=|javascript:|"
                    + "<!entity|<!doctype|(?:xlink:)?href\\s*=\\s*[\"']\\s*(?!#|data:image/)",
            Pattern.CASE_INSENSITIVE);

    record Logo(String sha256, String contentType, byte[] bytes) {
    }

    private final JdbcTemplate jdbc;
    private final InstitutionSettingsRepository repo;
    private final AuditLog audit;

    InstitutionLogoService(JdbcTemplate jdbc, InstitutionSettingsRepository repo, AuditLog audit) {
        this.jdbc = jdbc;
        this.repo = repo;
        this.audit = audit;
    }

    /** The active logo, if one is set. */
    Optional<Logo> current() {
        return repo.findCurrent()
                .map(InstitutionSettings::getLogoObjectKey)
                .flatMap(sha -> jdbc.query("select sha256, content_type, bytes from institution_logo where sha256 = ?",
                        (rs, i) -> new Logo(rs.getString(1), rs.getString(2), rs.getBytes(3)), sha).stream().findFirst());
    }

    @Transactional
    Institution replace(byte[] bytes) {
        InstitutionSettings s = repo.findCurrent().orElseThrow(() -> new DomainException.NotFound("Institution", "current"));
        if (bytes.length == 0) {
            throw new DomainException.Invalid("logo_empty", "The file is empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw new DomainException.Invalid("logo_too_large", "The logo must not exceed 512 KB");
        }
        String type = detectType(bytes);
        String sha = sha256(bytes);
        String before = s.getLogoObjectKey();
        jdbc.update("insert into institution_logo (sha256, content_type, bytes) values (?, ?, ?) on conflict (sha256) do nothing",
                sha, type, bytes);
        s.setLogoObjectKey(sha);
        if (before != null && !before.equals(sha)) {
            jdbc.update("delete from institution_logo where sha256 = ?", before);
        }
        audit.record(AuditEntry.of("institution.logo.update", "Institution", s.getId())
                .withChanges(Map.of("before", before == null ? "" : before, "after", sha, "contentType", type,
                        "bytes", bytes.length)));
        return s.toView();
    }

    @Transactional
    Institution remove() {
        InstitutionSettings s = repo.findCurrent().orElseThrow(() -> new DomainException.NotFound("Institution", "current"));
        String before = s.getLogoObjectKey();
        if (before != null) {
            s.setLogoObjectKey(null);
            jdbc.update("delete from institution_logo where sha256 = ?", before);
            audit.record(AuditEntry.of("institution.logo.remove", "Institution", s.getId())
                    .withChanges(Map.of("before", before)));
        }
        return s.toView();
    }

    /** PNG, JPEG, WebP by signature; SVG by its root element after an optional XML prolog. */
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
        String text = new String(b, StandardCharsets.UTF_8);
        String head = text.stripLeading();
        if (head.startsWith("\uFEFF")) {
            head = head.substring(1).stripLeading();
        }
        String lower = head.toLowerCase(Locale.ROOT);
        boolean svg = lower.startsWith("<svg") || (lower.startsWith("<?xml") && lower.contains("<svg"));
        if (!svg) {
            throw new DomainException.Invalid("logo_unsupported_type", "Use a PNG, JPEG, WebP or SVG file");
        }
        if (SVG_ACTIVE.matcher(text).find()) {
            throw new DomainException.Invalid("logo_svg_active_content",
                    "The SVG contains scripts, event handlers or external references");
        }
        return "image/svg+xml";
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
