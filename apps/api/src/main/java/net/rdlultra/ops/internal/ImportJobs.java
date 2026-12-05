package net.rdlultra.ops.internal;

import net.rdlultra.shared.crypto.MasterKey;
import net.rdlultra.shared.json.Json;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent submission of the import operations (O9). An import ops_job records only {@code {session, mode?, resumeOf?}};
 * the full agent parameters (source description, options, code map) and the secrets (session key, rdl-sis password)
 * are taken from the session when the job is sent, so a four-eyes approval approves exactly the session's snapshot,
 * options and code map (both frozen while the approval is open), and secrets never reach ops_job.
 */
@Component
class ImportJobs {

    /** Purpose of ops_import_session.secret_sealed (KEK, O6 re-seal list). */
    static final String PURPOSE = "ops-import-source";

    record Submission(Map<String, Object> params, Map<String, Object> secrets) {
    }

    private final ImportStore store;
    private final MasterKey masterKey;

    ImportJobs(ImportStore store, MasterKey masterKey) {
        this.store = store;
        this.masterKey = masterKey;
    }

    static boolean handles(String type) {
        return type != null && type.startsWith("import.") && !"import.upload".equals(type);
    }

    @SuppressWarnings("unchecked")
    Submission submission(String type, Map<String, Object> recorded) {
        UUID id = UUID.fromString(String.valueOf(recorded.get("session")));
        Map<String, Object> row = store.requireRow(id);
        Map<String, Object> source = Json.read(String.valueOf(row.get("source")), Map.class);
        Map<String, Object> options = Json.read(String.valueOf(row.get("options")), Map.class);
        Map<String, Object> secrets = secrets(id);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("session", id.toString());
        Map<String, Object> s = new LinkedHashMap<>();
        switch (type) {
            case "import.source" -> {
                p.put("mode", recorded.get("mode"));
                p.put("source", agentSource(source));
                p.put("smtp", Boolean.TRUE.equals(options.get("importSmtp")));
                if (secrets.get("sessionKey") != null) {
                    s.put("sessionKey", secrets.get("sessionKey"));
                }
                if ("connection".equals(source.get("kind")) && secrets.get("password") != null) {
                    s.put("password", secrets.get("password"));
                }
            }
            case "import.plan", "import.migrate" -> {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("locale", options.get("locale"));
                o.put("passwords", options.get("passwords"));
                if (options.get("migrationDate") != null) {
                    o.put("migrationDate", options.get("migrationDate"));
                }
                p.put("options", o);
                p.put("codeMap", store.codeMapForTool(id));
                if ("import.migrate".equals(type)) {
                    p.put("maintenance", !Boolean.FALSE.equals(options.get("maintenance")));
                    if (recorded.get("resumeOf") != null) {
                        p.put("resumeOf", recorded.get("resumeOf"));
                    }
                }
                if (secrets.get("sessionKey") != null) {
                    s.put("sessionKey", secrets.get("sessionKey"));
                }
            }
            default -> {
                // import.cleanup: the session id only, no secrets
            }
        }
        return new Submission(p, s.isEmpty() ? null : s);
    }

    /** {kind:"upload"} or the connection without the stored upload description. */
    static Map<String, Object> agentSource(Map<String, Object> source) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (!"connection".equals(source.get("kind"))) {
            m.put("kind", "upload");
            return m;
        }
        for (String k : List.of("kind", "host", "port", "database", "username", "tls", "caPem")) {
            if (source.get(k) != null) {
                m.put(k, source.get(k));
            }
        }
        return m;
    }

    /** Unsealed session secrets ({@code sessionKey}, {@code password}); empty when wiped. Never logged. */
    @SuppressWarnings("unchecked")
    Map<String, Object> secrets(UUID session) {
        byte[] sealed = store.secret(session);
        if (sealed == null) {
            return Map.of();
        }
        return Json.read(masterKey.openString(sealed, PURPOSE), Map.class);
    }

    byte[] seal(Map<String, Object> secrets) {
        return masterKey.sealString(Json.write(secrets), PURPOSE);
    }
}
