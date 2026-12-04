package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Issues;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Rejection memory, MAW first-sync baseline and legacy URL redirects. */
final class AftercarePhase {

    private static final Set<String> REASONS = Set.of("NOT_MINE", "DUPLICATE", "WRONG_DATA", "OTHER");
    private final Ctx ctx;

    AftercarePhase(Ctx ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------ rejected_match

    void rejections() throws SQLException {
        ctx.issues.phase("rejections");
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> r : ctx.src.rejected) {
            String id = String.valueOf(r.get("id"));
            String source = Db.str(r.get("source"));
            String sourceId = Db.str(r.get("source_id"));
            String wos = "WOS".equalsIgnoreCase(source) || sourceId != null && sourceId.toUpperCase(java.util.Locale.ROOT).startsWith("WOS:")
                    ? Text.normalizeWosUt(sourceId) : null;
            String eid = "SCOPUS".equalsIgnoreCase(source) || sourceId != null && sourceId.startsWith("2-s2.0-")
                    ? Text.normalizeScopusEid(sourceId) : null;
            Long maw = "MAW".equalsIgnoreCase(source) && sourceId != null && sourceId.matches("\\d{1,18}") ? Long.parseLong(sourceId) : null;
            write("rejected_publication", id, Db.uuid(r.get("user_id")), Db.str(r.get("doi_norm")), wos, eid, maw,
                    Db.str(r.get("reason")), Db.str(r.get("note")), Db.str(r.get("title")), Db.instant(r.get("created_at")), seen);
        }
        for (Map<String, Object> s : ctx.src.staged) {
            if (!"REJECTED".equals(Db.str(s.get("status")))) {
                continue;
            }
            Map<String, Object> ext = Json.cast(s.get("metrics_ext"));
            Long maw = ext.get("mawPublicationId") == null ? null : Long.parseLong(ext.get("mawPublicationId").toString());
            write("staged_publication", String.valueOf(s.get("id")), Db.uuid(s.get("user_id")), Db.str(s.get("doi")),
                    Text.normalizeWosUt(Db.str(s.get("wos_id"))), Text.normalizeScopusEid(Db.str(s.get("scopus_eid"))), maw,
                    null, null, Db.str(s.get("title")), Db.instant(s.get("updated_at")), seen);
        }
        ctx.commitNow();
    }

    private void write(String entity, String oldId, UUID person, String rawDoi, String wos, String eid, Long maw, String reason,
                       String note, String title, Instant at, Set<String> seen) throws SQLException {
        if (person == null || !ctx.persons.contains(person)) {
            ctx.issues.unmappable(entity, oldId, "user_id", "OWNER_NOT_MIGRATED", person);
            return;
        }
        String doi = Text.normalizeDoi(rawDoi).orElse(null);
        if (rawDoi != null && doi == null) {
            ctx.issues.warning(entity, oldId, "doi", "DOI_INVALID", rawDoi, "rejection kept without DOI");
        }
        String key = person + "|" + doi + "|" + wos + "|" + eid + "|" + maw;
        if (doi == null && wos == null && eid == null && maw == null) {
            key = person + "|title|" + Text.key(title);
            ctx.issues.warning(entity, oldId, "title", "TITLE_ONLY_REJECTION_NOT_ENFORCEABLE", title,
                    "Ultra matches rejections by MAW id/DOI/UT/EID only; kept for the record");
        }
        if (!seen.add(key)) {
            ctx.issues.info(entity, oldId, null, "DUPLICATE_REJECTION", "same work already rejected by this person");
            return;
        }
        String r = reason == null ? "OTHER" : reason.toUpperCase(java.util.Locale.ROOT);
        if (!REASONS.contains(r)) {
            ctx.issues.warning(entity, oldId, "reason", "REJECTION_REASON_UNKNOWN", reason, "stored as OTHER");
            r = "OTHER";
        }
        String n = note;
        if (reason == null) {
            n = "rdl-sis rejection (no reason recorded)";
        }
        if (title != null) {
            n = (n == null ? "" : n + " — ") + "title: " + title;
        }
        String noteFinal = Text.trimTo(n, 1000);
        String reasonFinal = r;
        Instant created = at == null ? ctx.now : at;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("doi", doi);
        payload.put("wos", wos);
        payload.put("eid", eid);
        payload.put("maw", maw);
        payload.put("reason", r);
        payload.put("note", noteFinal);
        ctx.sync("rejections", "rejected_match", entity + ":" + oldId, "rejected_match", payload,
                Text.nameUuid("rejected_match", key), new Ctx.Writer() {
                    @Override
                    public void insert(UUID id) throws SQLException {
                        Db.update(ctx.target, """
                                insert into rejected_match (id, person_id, maw_publication_id, doi, wos_ut, scopus_eid, reason, note, created_at)
                                values (?,?,?,?,?,?,?,?,?)""", id, person, maw, doi, wos, eid, reasonFinal, noteFinal, created);
                    }

                    @Override
                    public void update(UUID id) throws SQLException {
                        Db.update(ctx.target, "update rejected_match set maw_publication_id = ?, doi = ?, wos_ut = ?, scopus_eid = ?, reason = ?, note = ? where id = ?",
                                maw, doi, wos, eid, reasonFinal, noteFinal, id);
                    }
                });
    }

    // ------------------------------------------------------------------ maw_sync_state baseline

    void baseline() throws SQLException {
        ctx.issues.phase("baseline");
        Map<UUID, Map<String, Object>> lastApplied = new HashMap<>();
        for (Map<String, Object> h : ctx.src.harvests) {
            if (h.get("applied_at") == null) {
                continue;
            }
            UUID u = Db.uuid(h.get("user_id"));
            Map<String, Object> prev = lastApplied.get(u);
            if (prev == null || Db.instant(h.get("applied_at")).isAfter(Db.instant(prev.get("applied_at")))) {
                lastApplied.put(u, h);
            }
        }
        Set<UUID> withWorks = new HashSet<>();
        for (Map<String, Object> r : Db.rows(ctx.target, """
                select distinct c.person_id from publication_contributor c
                join migrate_rdlsis.migration_map m on m.entity = 'publication' and m.new_id = c.publication_id
                where c.person_id is not null""")) {
            withWorks.add(Db.uuid(r.get("person_id")));
        }
        for (UUID person : ctx.persons) {
            Map<String, Object> h = lastApplied.get(person);
            if (h == null && !withWorks.contains(person)) {
                continue; // nothing approved in rdl-sis: a genuine first sync
            }
            Instant watermark = null;
            Instant fullPull = null;
            Object overview = null;
            if (h != null) {
                Map<String, Object> snap = Json.cast(h.get("payload_snapshot"));
                Instant mawRequested = mawRequestedAt(snap);
                if (mawRequested != null) {
                    watermark = mawRequested.minus(10, ChronoUnit.MINUTES);
                } else {
                    watermark = Db.instant(h.get("created_at")).minus(ctx.settings.baselineSkewHours, ChronoUnit.HOURS);
                    ctx.issues.info("harvest", h.get("id"), "requested_at", "WATERMARK_FROM_RDLSIS_CLOCK",
                            "MAW requested_at not in snapshot; rdl-sis created_at − " + ctx.settings.baselineSkewHours + " h used");
                }
                fullPull = Db.instant(h.get("applied_at"));
                overview = snap.get("overview");
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("watermark", watermark == null ? null : watermark.toString());
            payload.put("full", fullPull == null ? null : fullPull.toString());
            payload.put("overview", overview);
            Instant wm = watermark;
            Instant fp = fullPull;
            String ov = overview == null ? null : Json.write(overview);
            ctx.sync("baseline", "maw_sync_state", person.toString(), null, payload, person, new Ctx.Writer() {
                @Override
                public void insert(UUID id) throws SQLException {
                    Db.update(ctx.target, """
                            insert into maw_sync_state (person_id, watermark, last_full_pull_at, baseline_seeded, last_overview, updated_at)
                            values (?,?,?,true,?::jsonb,?)
                            on conflict (person_id) do update set watermark = coalesce(maw_sync_state.watermark, excluded.watermark),
                              last_full_pull_at = coalesce(maw_sync_state.last_full_pull_at, excluded.last_full_pull_at),
                              baseline_seeded = true,
                              last_overview = coalesce(maw_sync_state.last_overview, excluded.last_overview),
                              updated_at = excluded.updated_at""", id, wm, fp, ov, ctx.now);
                }

                @Override
                public void update(UUID id) throws SQLException {
                    insert(id);
                }
            });
            if (h == null) {
                ctx.issues.info("person", person, "maw", "BASELINE_FROM_APPROVED_WORKS",
                        "no applied MAW harvest; baseline seeded because the person has approved works (no watermark: first pull is full)");
            }
        }
        ctx.commitNow();
    }

    private static Instant mawRequestedAt(Map<String, Object> snap) {
        Object req = snap.get("request");
        Object at = req instanceof Map<?, ?> m ? m.get("requested_at") : snap.get("requested_at");
        if (at == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(at.toString()).toInstant();
        } catch (RuntimeException e) {
            try {
                return java.time.LocalDateTime.parse(at.toString()).atZone(java.time.ZoneOffset.UTC).toInstant();
            } catch (RuntimeException e2) {
                return null;
            }
        }
    }

    // ------------------------------------------------------------------ url_redirect

    void redirects() throws SQLException {
        ctx.issues.phase("redirects");
        Map<UUID, String> personSlug = new HashMap<>();
        for (Map<String, Object> r : Db.rows(ctx.target, "select id, slug from person where deleted_at is null")) {
            personSlug.put(Db.uuid(r.get("id")), (String) r.get("slug"));
        }
        Map<UUID, String> unitSlug = new HashMap<>();
        for (Map<String, Object> r : Db.rows(ctx.target, "select id, slug from org_unit where deleted_at is null")) {
            unitSlug.put(Db.uuid(r.get("id")), (String) r.get("slug"));
        }
        Map<String, String> existing = new HashMap<>();
        Map<String, String> existingReason = new HashMap<>();
        for (Map<String, Object> r : Db.rows(ctx.target, "select from_path, to_path, reason from url_redirect")) {
            existing.put((String) r.get("from_path"), (String) r.get("to_path"));
            existingReason.put((String) r.get("from_path"), (String) r.get("reason"));
        }
        // locale-less on both sides (A1): one row serves /tr, /en and /az
        for (Map.Entry<String, String> p : ctx.mapping.legacyPages().entrySet()) {
            add(p.getKey(), p.getValue(), existing, existingReason);
        }
        for (Map.Entry<String, UUID> e : ctx.legacySlugs.entrySet()) {
            String slug = personSlug.get(e.getValue());
            if (slug == null) {
                ctx.issues.unmappable("redirect", e.getKey(), "slug", "PERSON_NOT_IN_TARGET", e.getValue());
                continue;
            }
            add("/researcher/" + e.getKey(), ctx.mapping.redirectTemplate("researcher").replace("{slug}", slug), existing, existingReason);
        }
        for (Map<String, Object> u : ctx.src.units) {
            UUID canonical = ctx.canonicalUnit(Db.uuid(u.get("id")));
            String slug = canonical == null ? null : unitSlug.get(canonical);
            if (slug != null) {
                add("/unit/" + u.get("id"), ctx.mapping.redirectTemplate("unit").replace("{slug}", slug), existing, existingReason);
            }
        }
        ctx.commitNow();
    }

    private void add(String from, String to, Map<String, String> existing, Map<String, String> existingReason) throws SQLException {
        if (from.equals(to)) {
            ctx.count("redirects", "url_redirect.same_path_skipped");
            return;
        }
        String finalTo = existing.getOrDefault(to, to);
        if (existingReason.containsKey(from) && !"LEGACY_RDLSIS".equals(existingReason.get(from))) {
            ctx.issues.add("redirect", from, "from_path", "REDIRECT_EXISTS_WITH_OTHER_REASON", Issues.Severity.CONFLICT,
                    existing.get(from), "kept the existing " + existingReason.get(from) + " redirect");
            return;
        }
        ctx.sync("redirects", "url_redirect", from, "url_redirect", Map.of("to", finalTo), Text.nameUuid("url_redirect", from),
                new Ctx.Writer() {
                    @Override
                    public void insert(UUID id) throws SQLException {
                        Db.update(ctx.target, """
                                insert into url_redirect (id, from_path, to_path, reason, created_at) values (?,?,?,'LEGACY_RDLSIS',?)
                                on conflict (from_path) do update set to_path = excluded.to_path""", id, from, finalTo, ctx.now);
                    }

                    @Override
                    public void update(UUID id) throws SQLException {
                        Db.update(ctx.target, "update url_redirect set to_path = ? where from_path = ? and reason = 'LEGACY_RDLSIS'", finalTo, from);
                    }
                });
        existing.put(from, finalTo);
        existingReason.put(from, "LEGACY_RDLSIS");
    }
}
