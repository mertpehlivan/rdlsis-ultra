package net.rdlultra.ops.internal;

import net.rdlultra.shared.domain.DomainException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure rules of the operations module: the closed operation list as the API knows it (fallback catalogue when the
 * agent cannot be asked), four-eyes classification and expiry (K30), reasons, restart allow-list and parameter
 * validation of the operations the API submits. No secrets are ever accepted as parameters.
 */
final class OpsRules {

    /** K30: a second administrator approves within 24 h. */
    static final Duration APPROVAL_WINDOW = Duration.ofHours(24);
    /** agent-protocol §5: restartable services. */
    static final List<String> RESTARTABLE = List.of("api", "web", "valkey", "caddy");
    static final Pattern SERVICE = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,62}$");
    static final Pattern BACKUP_ID = Pattern.compile("^(latest|\\d{8}T\\d{6}Z)$");
    /** Operations that need a second administrator (K30; secret.rotate only for the KEK). */
    static final Set<String> FOUR_EYES_TYPES = Set.of("backup.restore", "update.rollback", "secret.rotate");

    private OpsRules() {
    }

    /**
     * {@code fourEyesWhen}: "param=value" for operations that need a second administrator only for one parameter
     * value (secret.rotate: "secret=kek"); the agent's GET /v1/ops reports the same member.
     */
    record Op(String type, String kind, boolean destructive, boolean fourEyes, String phase, String fourEyesWhen) {
        Op(String type, String kind, boolean destructive, boolean fourEyes, String phase) {
            this(type, kind, destructive, fourEyes, phase, null);
        }
    }

    /** agent-protocol §5 (closed list). Used only when the agent cannot be asked (GET /v1/ops). */
    static final List<Op> CATALOGUE = List.of(
            new Op("status", "query", false, false, "O1"),
            new Op("services.list", "query", false, false, "O1"),
            new Op("logs.stream", "stream", false, false, "O1"),
            new Op("service.restart", "job", true, false, "O1"),
            new Op("maintenance.on", "job", true, false, "O1"),
            new Op("maintenance.off", "job", true, false, "O1"),
            new Op("backup.run", "job", true, false, "O1"),
            new Op("backup.list", "query", false, false, "O1"),
            new Op("backup.verify", "job", false, false, "O1"),
            new Op("diag.bundle", "job", false, false, "O1"),
            new Op("heartbeat.preview", "query", false, false, "O1"),
            new Op("backup.restore", "job", true, true, "O4"),
            new Op("update.check", "query", false, false, "O5"),
            new Op("update.run", "job", true, false, "O5"),
            new Op("update.rollback", "job", true, true, "O5"),
            new Op("config.render", "query", false, false, "O3"),
            new Op("config.apply", "job", true, false, "O3"),
            new Op("cert.status", "query", false, false, "O6"),
            new Op("cert.upload", "job", true, false, "O6"),
            new Op("secret.rotate", "job", true, false, "O6", "secret=kek"));

    /** Plan phase of an operation in the closed list (null for unknown types). */
    static String phase(String type) {
        return CATALOGUE.stream().filter(o -> o.type().equals(type)).map(Op::phase).findFirst().orElse(null);
    }

    static boolean destructive(String type) {
        return CATALOGUE.stream().anyMatch(o -> o.type().equals(type) && o.destructive());
    }

    /** K30 four-eyes operations: restore, rollback, KEK rotation. */
    static boolean fourEyes(String type, Map<String, Object> params) {
        return switch (type) {
            case "backup.restore", "update.rollback" -> true;
            case "secret.rotate" -> params != null && "kek".equals(params.get("secret"));
            default -> false;
        };
    }

    static Instant expiresAt(Instant requestedAt) {
        return requestedAt.plus(APPROVAL_WINDOW);
    }

    static boolean expired(Instant expiresAt, Clock clock) {
        return expiresAt != null && !Instant.now(clock).isBefore(expiresAt);
    }

    /** Written reason: 5–1000 characters; required for destructive operations (agent-protocol §4). */
    static String reason(String reason, boolean required) {
        String r = reason == null ? "" : reason.strip();
        if (r.isEmpty() && !required) {
            return null;
        }
        if (r.codePointCount(0, r.length()) < 5) {
            throw new DomainException.Invalid("reason_required", "A written reason of at least 5 characters is required");
        }
        if (r.length() > 1000) {
            throw new DomainException.Invalid("reason_too_long", "The reason is longer than 1000 characters");
        }
        return r;
    }

    static String restartable(String service) {
        if (service == null || !RESTARTABLE.contains(service)) {
            throw new NotRestartable();
        }
        return service;
    }

    /** 422 service_not_restartable with the allow-list (same code and extension as the agent's 403). */
    static final class NotRestartable extends DomainException.Invalid {
        NotRestartable() {
            super("service_not_restartable", "Only " + String.join(", ", RESTARTABLE) + " can be restarted from the panel");
        }
    }

    static String backupId(String id) {
        if (id == null || !BACKUP_ID.matcher(id).matches()) {
            throw new DomainException.Invalid("invalid_backup_id", "Backup id must be \"latest\" or like 20261105T023000Z");
        }
        return id;
    }

    /**
     * Parameters of a four-eyes request (typed, closed; unknown keys rejected). backup.restore {backup, targetTime?},
     * update.rollback {}, secret.rotate {secret: "kek"}.
     */
    static Map<String, Object> fourEyesParams(String type, Map<String, Object> in) {
        Map<String, Object> p = in == null ? Map.of() : in;
        Map<String, Object> out = new LinkedHashMap<>();
        switch (type) {
            case "backup.restore" -> {
                only(p, Set.of("backup", "targetTime"));
                out.put("backup", backupId(p.get("backup") == null ? null : p.get("backup").toString()));
                if (p.get("targetTime") != null) {
                    String t = p.get("targetTime").toString();
                    try {
                        out.put("targetTime", Instant.parse(t).toString());
                    } catch (DateTimeParseException e) {
                        throw new DomainException.Invalid("invalid_params", "targetTime must be an RFC 3339 UTC time");
                    }
                }
            }
            case "update.rollback" -> only(p, Set.of());
            case "secret.rotate" -> {
                only(p, Set.of("secret"));
                if (!"kek".equals(p.get("secret"))) {
                    throw new DomainException.Invalid("not_four_eyes_operation",
                            "Only the KEK rotation is a four-eyes operation; other rotations arrive in phase O6");
                }
                out.put("secret", "kek");
            }
            default -> throw new DomainException.Invalid("not_four_eyes_operation",
                    "Four-eyes requests: backup.restore, update.rollback, secret.rotate (kek)");
        }
        return out;
    }

    private static void only(Map<String, Object> p, Set<String> allowed) {
        for (String k : p.keySet()) {
            if (!allowed.contains(k)) {
                throw new DomainException.Invalid("invalid_params", "Unknown parameter: " + k);
            }
        }
    }
}
