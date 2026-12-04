package net.rdlultra.migrate.extract;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Settings;
import net.rdlultra.migrate.Text;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * {@code extract --anonymise}: reads rdl-sis read-only and writes an rdl-sis-shaped SQL data file
 * (INSERTs only) with every personal value pseudonymised. Row counts, ids, relations, dates,
 * categories, titles of works and metrics are kept, so the dataset exercises the migration exactly
 * like the real one. Load it into an empty database that has rdl-sis' own Flyway migrations
 * applied, then run {@code migrate} from it into an Ultra dev database.
 *
 * <p>Tables with credentials, tokens, messages or scoring (refresh/password tokens, support,
 * contact, bulk e-mail, newton, system_settings, deployment_info, pdfs, import jobs) are not
 * extracted.
 */
public final class Extractor {

    /** Insert order respects rdl-sis foreign keys. */
    static final List<String> TABLES = List.of("academic_units", "users", "researcher_profiles", "form_definitions", "form_entries",
            "staged_publications", "publication_authors", "rejected_publications", "external_harvest_requests",
            "researcher_metric_snapshots", "external_identifier", "pending_users");

    /** form_entries.data keys that hold names of people. */
    private static final Set<String> NAME_KEYS = Set.of("authors", "student_name", "candidate_name", "advisor_name", "instructor",
            "inventors", "editor", "editors", "co_editors", "recipients", "participants");
    private static final Set<String> FREE_TEXT_PERSONAL = Set.of("academic_duties", "academic_duties_en", "administrative_duties",
            "administrative_duties_en", "education_info", "education_info_en", "biography", "biography_en", "address", "keywords",
            "keywords_en");
    private static final Set<String> METRICS_EXT_KEEP = Set.of("mawPublicationId", "linkedFormEntryId", "sjrQuartile", "sjrValue",
            "sjrMetricYear", "sjrProxyYear", "jcrQuartile", "jcrYear", "jciValue", "citeScore", "citeScoreQuartile", "citeScoreYear",
            "citationsByYear", "citationPercentile", "isRetracted", "doctype", "earlyAccessYear", "oaUrl", "missingSince");

    private final Anonymiser anon;
    private final Map<String, String> userKeyByName = new HashMap<>();

    public Extractor(Anonymiser anon) {
        this.anon = anon;
    }

    public record Stats(Path file, Map<String, Integer> counts) {
    }

    public static Stats run(Settings s) throws SQLException, IOException {
        if (!s.anonymise) {
            throw new IllegalArgumentException("extract writes personal data only in pseudonymised form: pass --anonymise");
        }
        String salt = s.anonSalt;
        if (salt == null || salt.length() < 16) {
            throw new IllegalArgumentException("set ANON_SALT (or --anon-salt) to a secret of at least 16 characters; "
                    + "the same salt reproduces the same dataset");
        }
        try (Connection c = Db.openSourceReadOnly(s)) {
            Path out = s.outDir.resolve("extract").resolve("rdlsis-anon.sql");
            return new Extractor(new Anonymiser(salt)).write(c, out);
        }
    }

    public Stats write(Connection c, Path out) throws SQLException, IOException {
        Files.createDirectories(out.getParent());
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        Map<String, Integer> counts = new LinkedHashMap<>();
        // real full name → user id, so free-text author names of colleagues get the colleague's fake name
        for (Map<String, Object> u : Db.rows(c, "select id, first_name, last_name from users")) {
            userKeyByName.put(Text.key(u.get("first_name") + " " + u.get("last_name")), String.valueOf(u.get("id")));
        }
        try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            w.write("-- rdl-sis pseudonymised dataset produced by tools/migrate-rdlsis extract --anonymise\n");
            w.write("-- Load into an EMPTY database migrated with rdl-sis' Flyway scripts (backend/src/main/resources/db/migration).\n");
            w.write("-- Personal values are HMAC-derived replacements; works, dates, units and metrics are real.\n");
            w.write("BEGIN;\n");
            for (String table : TABLES) {
                Set<String> cols = Db.columns(c, table);
                if (cols.isEmpty()) {
                    continue;
                }
                List<String> names = cols.stream().sorted().toList();
                List<Map<String, Object>> rows = Db.rows(c, "select " + names.stream().map(x -> "\"" + x + "\"")
                        .collect(Collectors.joining(", ")) + " from " + table);
                rows.forEach(r -> r.replaceAll((k, v) -> v instanceof org.postgresql.util.PGobject pg ? pg.getValue() : v));
                if (table.equals("academic_units")) {
                    rows = parentFirst(rows);
                }
                for (Map<String, Object> r : rows) {
                    anonymise(table, r);
                    w.write(insert(table, names, r));
                }
                counts.put(table, rows.size());
            }
            w.write("COMMIT;\n");
        }
        c.commit();
        return new Stats(out, counts);
    }

    private static List<Map<String, Object>> parentFirst(List<Map<String, Object>> rows) {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        rows.forEach(r -> byId.put(String.valueOf(r.get("id")), r));
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> done = new java.util.HashSet<>();
        for (String id : byId.keySet()) {
            visit(id, byId, done, out, 0);
        }
        return out;
    }

    private static void visit(String id, Map<String, Map<String, Object>> byId, Set<String> done, List<Map<String, Object>> out, int depth) {
        if (done.contains(id) || !byId.containsKey(id) || depth > 100) {
            return;
        }
        Object parent = byId.get(id).get("parent_id");
        if (parent != null) {
            visit(parent.toString(), byId, done, out, depth + 1);
        }
        if (done.add(id)) {
            out.add(byId.get(id));
        }
    }

    // ------------------------------------------------------------------ anonymisation per table

    @SuppressWarnings("unchecked")
    void anonymise(String table, Map<String, Object> r) {
        switch (table) {
            case "users" -> {
                String key = String.valueOf(r.get("id"));
                String[] n = anon.name(key);
                r.put("first_name", n[0]);
                r.put("last_name", n[1]);
                r.put("email", anon.email(key));
                r.put("password_hash", anon.passwordHash(key));
            }
            case "researcher_profiles" -> {
                String key = String.valueOf(r.get("user_id"));
                for (String col : List.of("phone", "office_phone")) {
                    if (r.get(col) != null) {
                        r.put(col, anon.phone(key + col));
                    }
                }
                if (r.get("birth_date") != null) {
                    java.time.LocalDate d = Db.date(r.get("birth_date"));
                    r.put("birth_date", java.time.LocalDate.of(d.getYear(), 7, 1).toString());
                }
                for (String col : FREE_TEXT_PERSONAL) {
                    if (r.containsKey(col) && r.get(col) != null && !col.startsWith("keywords")) {
                        r.put(col, "[anonymised]");
                    }
                }
                r.put("photo_url", null);
                r.put("website", null);
                if (r.get("alternative_names") != null) {
                    String[] n = anon.name(key);
                    r.put("alternative_names", n[1] + ", " + n[0].charAt(0) + ".");
                }
                if (r.get("slug") != null) {
                    r.put("slug", anon.legacySlug(key));
                }
                if (r.get("orcid") != null) {
                    r.put("orcid", anon.orcid("orcid:" + r.get("orcid")));
                }
                if (r.get("scopus_id") != null) {
                    r.put("scopus_id", anon.scopus(String.valueOf(r.get("scopus_id"))));
                }
                if (r.get("publons_id") != null) {
                    r.put("publons_id", anon.researcherId(String.valueOf(r.get("publons_id"))));
                }
                if (r.get("google_scholar_id") != null) {
                    r.put("google_scholar_id", anon.scholar(String.valueOf(r.get("google_scholar_id"))));
                }
                if (r.get("yoksis_id") != null) {
                    r.put("yoksis_id", anon.digits("yoksis", String.valueOf(r.get("yoksis_id")), 6));
                }
            }
            case "form_entries" -> {
                Map<String, Object> data = Json.map(String.valueOf(r.get("data")));
                anonymiseData(data);
                r.put("data", Json.write(data));
            }
            case "staged_publications" -> {
                Object authors = Json.parse(r.get("authors") == null ? null : r.get("authors").toString());
                if (authors instanceof List<?> l) {
                    r.put("authors", Json.write(names(l)));
                } else if (r.get("authors") != null) {
                    String s = r.get("authors").toString();
                    r.put("authors", java.util.Arrays.stream(s.split(",")).map(x -> fakeFor(x.strip())).collect(Collectors.joining(", ")));
                }
                r.put("raw_data", null);
                if (r.get("metrics_ext") != null) {
                    Map<String, Object> ext = Json.map(r.get("metrics_ext").toString());
                    ext.keySet().retainAll(METRICS_EXT_KEEP);
                    r.put("metrics_ext", Json.write(ext));
                }
            }
            case "publication_authors" -> {
                Object uid = r.get("user_id");
                r.put("author_name", uid != null ? anon.fullName(uid.toString()) : fakeFor(String.valueOf(r.get("author_name"))));
                if (r.get("orcid") != null) {
                    r.put("orcid", anon.orcid("orcid:" + r.get("orcid")));
                }
            }
            case "rejected_publications" -> {
                if (r.get("note") != null) {
                    r.put("note", "[anonymised]");
                }
            }
            case "external_harvest_requests" -> {
                Map<String, Object> snap = Json.map(r.get("payload_snapshot") == null ? null : r.get("payload_snapshot").toString());
                Map<String, Object> kept = new LinkedHashMap<>();
                if (snap.get("request") instanceof Map<?, ?> req && req.get("requested_at") != null) {
                    kept.put("request", Map.of("requested_at", req.get("requested_at")));
                }
                if (snap.get("overview") != null) {
                    kept.put("overview", snap.get("overview"));
                }
                r.put("payload_snapshot", kept.isEmpty() ? null : Json.write(kept));
                r.put("reviewer_notes", null);
                r.put("source_progress", null);
            }
            case "external_identifier" -> {
                String key = r.get("owner_id") + "|" + r.get("scheme");
                String scheme = String.valueOf(r.get("scheme"));
                String fake = switch (scheme) {
                    case "ORCID" -> anon.orcid("orcid:" + r.get("value_plain"));
                    case "NATIONAL_ID" -> null;
                    case "YOKSIS_RESEARCHER", "YOKSIS_AUTHOR" -> anon.digits("yoksis", String.valueOf(r.get("value_plain")), 6);
                    default -> anon.digits(scheme, String.valueOf(r.get("value_plain")), 8);
                };
                r.put("value_plain", "NATIONAL_ID".equals(scheme) ? null : fake);
                r.put("value_enc", "NATIONAL_ID".equals(scheme) ? "[anonymised]" : null);
                r.put("value_hash", Text.sha256(scheme + "|" + (fake == null ? key : fake)));
            }
            case "pending_users" -> {
                String key = "pending:" + r.get("id");
                r.put("name", anon.fullName(key));
                if (r.get("orcid") != null) {
                    r.put("orcid", anon.orcid("orcid:" + r.get("orcid")));
                }
                if (r.get("scopus_id") != null) {
                    r.put("scopus_id", anon.scopus(String.valueOf(r.get("scopus_id"))));
                }
                if (r.get("yok_id") != null) {
                    // same function as profiles.yoksis_id: equal ids stay equal (pending ↔ user detection)
                    r.put("yok_id", anon.digits("yoksis", String.valueOf(r.get("yok_id")), 6));
                }
                r.put("photo_url", null);
                for (String col : List.of("academic_duties", "academic_duties_en", "administrative_duties", "administrative_duties_en",
                        "education_info", "education_info_en")) {
                    if (r.get(col) != null) {
                        r.put(col, "[anonymised]");
                    }
                }
            }
            default -> {
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void anonymiseData(Map<String, Object> data) {
        for (Map.Entry<String, Object> e : data.entrySet()) {
            if (!NAME_KEYS.contains(e.getKey()) || e.getValue() == null) {
                continue;
            }
            Object v = e.getValue();
            if (v instanceof List<?> l) {
                e.setValue(names(l));
            } else if (v instanceof String s) {
                e.setValue(java.util.Arrays.stream(s.split(",")).map(x -> fakeFor(x.strip())).collect(Collectors.joining(", ")));
            } else if (v instanceof Map<?, ?> m) {
                Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) m);
                copy.replaceAll((k, x) -> x instanceof String s && !k.startsWith("_") ? fakeFor(s) : x);
                e.setValue(copy);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private List<Object> names(List<?> l) {
        List<Object> out = new ArrayList<>();
        for (Object o : l) {
            if (o instanceof Map<?, ?> m) {
                Map<String, Object> a = new LinkedHashMap<>((Map<String, Object>) m);
                Object uid = a.get("userId");
                if (a.get("name") != null) {
                    a.put("name", uid != null ? anon.fullName(uid.toString()) : fakeFor(a.get("name").toString()));
                }
                if (a.get("fullName") != null) {
                    a.put("fullName", uid != null ? anon.fullName(uid.toString()) : fakeFor(a.get("fullName").toString()));
                }
                if (a.get("orcid") != null) {
                    a.put("orcid", anon.orcid("orcid:" + a.get("orcid")));
                }
                a.remove("photoUrl");
                a.remove("slug");
                out.add(a);
            } else if (o != null) {
                out.add(fakeFor(o.toString()));
            }
        }
        return out;
    }

    /** A colleague's real name → that user's fake name; anyone else → a stable fake name. */
    String fakeFor(String realName) {
        if (realName == null || realName.isBlank()) {
            return realName;
        }
        String uid = userKeyByName.get(Text.key(realName));
        if (uid == null && realName.contains(",")) {
            // "Family, Given" (WoS / staged author format)
            String[] p = realName.split(",", 2);
            uid = userKeyByName.get(Text.key(p[1] + " " + p[0]));
        }
        return anon.fullName(uid != null ? uid : "ext:" + Text.key(realName));
    }

    // ------------------------------------------------------------------ SQL

    static String insert(String table, List<String> cols, Map<String, Object> r) {
        StringBuilder b = new StringBuilder("INSERT INTO ").append(table).append(" (")
                .append(cols.stream().map(x -> "\"" + x + "\"").collect(Collectors.joining(", "))).append(") VALUES (");
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) {
                b.append(", ");
            }
            b.append(literal(r.get(cols.get(i))));
        }
        return b.append(");\n").toString();
    }

    /** Untyped literal: PostgreSQL coerces it to the column type on INSERT. */
    static String literal(Object v) {
        if (v == null) {
            return "NULL";
        }
        if (v instanceof Boolean bo) {
            return bo ? "true" : "false";
        }
        if (v instanceof Number n) {
            return n.toString();
        }
        String s = v instanceof java.sql.Timestamp t ? t.toLocalDateTime().toString()
                : v instanceof UUID u ? u.toString() : v.toString();
        return "'" + s.replace("'", "''") + "'";
    }
}
