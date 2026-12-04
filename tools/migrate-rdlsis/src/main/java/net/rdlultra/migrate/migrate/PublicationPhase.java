package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Db;
import net.rdlultra.migrate.Issues;
import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Publications. rdl-sis kept a work twice — as {@code form_entries} (pub_* categories, what the
 * researcher sees and edits) and as {@code staged_publications} (harvested candidates) — and once
 * per researcher, so a co-authored paper existed N times (audit D1/D2). Here:
 * <ol>
 *   <li>every pub_* form entry and every APPROVED staged row is a <em>claim</em> of one person;
 *       a staged row is paired with its form entry (metrics_ext.linkedFormEntryId, else same person
 *       + DOI, else same person + title + year);</li>
 *   <li>claims are grouped by DOI / WoS UT / Scopus EID / PMID / MAW publication id / OpenAlex id
 *       (union-find) → one {@code publication} per group, one contributor list, every claimant
 *       linked and confirmed;</li>
 *   <li>field provenance: MANUAL where the researcher's form value differs from the harvested
 *       one or there was no harvest; MAW (MAW-synced) or RDLSIS (legacy harvester) otherwise.</li>
 * </ol>
 * PENDING staged rows are not migrated: they are inbox candidates MAW re-proposes after cut-over.
 */
final class PublicationPhase {

    static final String PHASE = "publications";

    private final Ctx ctx;
    private final FormMapper mapper;
    private Map<String, Integer> schemaVersions;
    private boolean hasAuthorCount;
    private java.util.Set<String> publicIds;

    PublicationPhase(Ctx ctx) {
        this.ctx = ctx;
        this.mapper = new FormMapper(ctx);
    }

    static final class Claim {
        final String id;
        final UUID owner;
        final String category;
        final Map<String, Object> formEntry;
        final List<Map<String, Object>> staged = new ArrayList<>();
        Map<String, Object> data;
        boolean visible = true;
        Instant created;
        Instant updated;
        final Set<String> ids = new LinkedHashSet<>();
        FormMapper.Result result;

        Claim(String id, UUID owner, String category, Map<String, Object> formEntry) {
            this.id = id;
            this.owner = owner;
            this.category = category;
            this.formEntry = formEntry;
        }

        boolean manualOnly() {
            return staged.isEmpty();
        }
    }

    void run() throws SQLException {
        ctx.issues.phase(PHASE);
        schemaVersions = RecordPhase.schemaVersions(ctx);
        hasAuthorCount = Db.columns(ctx.target, "publication").contains("author_count");
        publicIds = new java.util.HashSet<>(Db.rows(ctx.target, "select public_id from publication").stream()
                .map(m -> (String) m.get("public_id")).toList());
        List<Claim> claims = claims();
        for (Claim c : claims) {
            prepare(c);
        }
        List<List<Claim>> groups = group(claims.stream().filter(c -> c.result != null).toList());
        for (List<Claim> g : groups) {
            write(g);
        }
        ctx.commitNow();
        relations(claims);
        ctx.commitNow();
    }

    // ------------------------------------------------------------------ claims

    private List<Claim> claims() {
        List<Claim> out = new ArrayList<>();
        Map<String, Claim> byFormId = new LinkedHashMap<>();
        Map<UUID, List<Claim>> formClaimsByOwner = new HashMap<>();
        for (Map<String, Object> fe : ctx.src.formEntries) {
            String cat = Db.str(fe.get("category"));
            Map<String, Object> rule = ctx.mapping.category(cat);
            if (rule == null || !"publication".equals(rule.get("kind"))) {
                continue;
            }
            String id = String.valueOf(fe.get("id"));
            Claim c = new Claim(id, Db.uuid(fe.get("user_id")), cat, fe);
            c.data = new LinkedHashMap<>(Json.cast(fe.get("data")));
            c.visible = fe.get("is_visible") == null || Db.bool(fe.get("is_visible"));
            c.created = Db.instant(fe.get("created_at"));
            c.updated = Db.instant(fe.get("updated_at"));
            out.add(c);
            byFormId.put(id, c);
            formClaimsByOwner.computeIfAbsent(c.owner, k -> new ArrayList<>()).add(c);
        }
        int pending = 0;
        for (Map<String, Object> s : ctx.src.staged) {
            String status = Db.str(s.get("status"));
            if ("PENDING".equals(status)) {
                pending++;
                ctx.claimOutcome.put("staged:" + s.get("id"), "PENDING_NOT_MIGRATED");
                continue;
            }
            if (!"APPROVED".equals(status)) {
                continue; // REJECTED → RejectionPhase
            }
            UUID owner = Db.uuid(s.get("user_id"));
            Map<String, Object> ext = Json.cast(s.get("metrics_ext"));
            Claim target = null;
            if (ext.get("linkedFormEntryId") != null) {
                target = byFormId.get(String.valueOf(ext.get("linkedFormEntryId")));
            }
            if (target == null) {
                String doi = Text.normalizeDoi(Db.str(s.get("doi"))).orElse(null);
                String tk = Text.key(Db.str(s.get("title"))) + "|" + s.get("year");
                for (Claim c : formClaimsByOwner.getOrDefault(owner, List.of())) {
                    if (!c.staged.isEmpty()) {
                        continue;
                    }
                    String cdoi = Text.normalizeDoi(Values.text(c.data.get("doi"), "en")).orElse(null);
                    if (doi != null && doi.equals(cdoi)
                            || (cdoi == null || doi == null) && tk.equals(Text.key(Values.text(c.data.get("title"), "tr")) + "|"
                            + Values.year(c.data.get("year")))) {
                        target = c;
                        break;
                    }
                }
            }
            if (target != null && owner.equals(target.owner)) {
                target.staged.add(s);
                ctx.claimOutcome.put("staged:" + s.get("id"), "PAIRED_WITH_FORM_ENTRY");
            } else {
                String cat = Db.str(s.get("mapped_category"));
                Claim c = new Claim("staged:" + s.get("id"), owner, cat, null);
                c.staged.add(s);
                c.data = stagedData(s);
                c.created = Db.instant(s.get("created_at"));
                c.updated = Db.instant(s.get("updated_at"));
                out.add(c);
                ctx.issues.info("staged_publication", s.get("id"), null, "APPROVED_WITHOUT_FORM_ENTRY", "migrated from the staged row");
            }
        }
        if (pending > 0) {
            ctx.issues.info("staged_publication", "*", "status", "PENDING_NOT_MIGRATED",
                    pending + " pending inbox candidates are not migrated; MAW re-proposes them after the first Ultra sync");
        }
        return out;
    }

    /** rdl-sis-shaped form data from a staged row (same keys SmartPublicationService.buildFormEntryData wrote). */
    static Map<String, Object> stagedData(Map<String, Object> s) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("title", Db.str(s.get("title")));
        Object authors = Json.parse(Db.str(s.get("authors")));
        d.put("authors", authors instanceof List<?> ? authors : Db.str(s.get("authors")));
        d.put("abstract", Db.str(s.get("abstract_text")));
        d.put("doi", Db.str(s.get("doi")));
        d.put("year", s.get("year"));
        String cat = Db.str(s.get("mapped_category"));
        String venueKey = switch (cat == null ? "" : cat) {
            case "pub_book" -> "publisher";
            case "pub_conference_paper", "pub_poster" -> "conference_name";
            case "pub_book_chapter" -> "book_title";
            default -> "journal";
        };
        d.put(venueKey, Db.str(s.get("journal")));
        d.put("volume", Db.str(s.get("volume")));
        d.put("issue", Db.str(s.get("issue")));
        d.put("pages", Db.str(s.get("pages")));
        d.put("language", Db.str(s.get("language")));
        String kw = Db.str(s.get("keywords"));
        if (kw != null) {
            Object parsed = Json.parse(kw);
            d.put("keywords", parsed instanceof List<?> ? parsed : List.of(kw.split("\\s*[;,]\\s*")));
        }
        d.values().removeIf(Objects::isNull);
        return d;
    }

    private void prepare(Claim c) {
        if (!ctx.persons.contains(c.owner)) {
            ctx.issues.unmappable("form_entry", c.id, "user_id", "OWNER_NOT_MIGRATED", c.owner);
            ctx.claimOutcome.put(c.id, "UNMAPPABLE");
            return;
        }
        Map<String, Object> rule = ctx.mapping.category(c.category);
        if (rule == null || !"publication".equals(rule.get("kind"))) {
            ctx.issues.unmappable(c.formEntry == null ? "staged_publication" : "form_entry", c.id, "category",
                    "CATEGORY_UNMAPPED", c.category);
            ctx.claimOutcome.put(c.id, "UNMAPPABLE");
            return;
        }
        // harvested values fill what the researcher left empty (the form entry wins)
        Map<String, Object> data = new LinkedHashMap<>(c.data);
        for (Map<String, Object> s : c.staged) {
            stagedData(s).forEach(data::putIfAbsent);
        }
        FormMapper.Result r = mapper.map(c.category, rule, data, c.id, c.owner);
        if (r == null) {
            ctx.claimOutcome.put(c.id, "UNMAPPABLE");
            return;
        }
        c.result = r;
        c.data = data;
        // identifiers
        Text.normalizeDoi(Values.text(data.get("doi"), "en")).ifPresent(v -> c.ids.add("doi:" + v));
        for (Map<String, Object> s : c.staged) {
            Map<String, Object> ext = Json.cast(s.get("metrics_ext"));
            String wos = Text.normalizeWosUt(Db.str(s.get("wos_id")));
            if (wos != null) {
                c.ids.add("wos:" + wos);
            }
            String eid = Text.normalizeScopusEid(Db.str(s.get("scopus_eid")));
            if (eid != null) {
                c.ids.add("scopus:" + eid);
            }
            if (Db.str(s.get("pmid")) != null && Db.str(s.get("pmid")).matches("\\d{1,10}")) {
                c.ids.add("pmid:" + Db.str(s.get("pmid")));
            }
            if (ext.get("mawPublicationId") != null) {
                c.ids.add("maw:" + ext.get("mawPublicationId"));
            }
            String oa = Db.str(s.get("open_alex_id"));
            if (oa != null) {
                oa = oa.replaceFirst("^https?://openalex\\.org/", "");
                if (oa.matches("W\\d+")) {
                    c.ids.add("openalex:" + oa);
                }
            }
        }
        if (data.get("doi") != null && c.ids.stream().noneMatch(i -> i.startsWith("doi:"))) {
            ctx.issues.unmappable("form_entry", c.id, "doi", "DOI_INVALID", data.get("doi"));
        }
    }

    // ------------------------------------------------------------------ grouping (dedupe)

    private List<List<Claim>> group(List<Claim> claims) {
        int n = claims.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        Map<String, Integer> firstById = new HashMap<>();
        for (int i = 0; i < n; i++) {
            for (String id : claims.get(i).ids) {
                Integer j = firstById.putIfAbsent(id, i);
                if (j != null) {
                    union(parent, i, j);
                }
            }
        }
        Map<Integer, List<Claim>> groups = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            groups.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(claims.get(i));
        }
        // identifier-less look-alikes are reported, never merged on title alone
        Map<String, List<String>> lookAlike = new HashMap<>();
        for (List<Claim> g : groups.values()) {
            Claim c = g.getFirst();
            if (c.ids.isEmpty()) {
                lookAlike.computeIfAbsent(Text.key(Values.text(c.data.get("title"), "tr")) + "|" + Values.year(c.data.get("year")),
                        k -> new ArrayList<>()).add(c.id);
            }
        }
        lookAlike.forEach((k, v) -> {
            if (v.size() > 1) {
                ctx.issues.warning("publication", String.join(",", v), "title+year", "POSSIBLE_DUPLICATE_NOT_MERGED", k,
                        "no shared DOI/WoS/Scopus/PMID; review in Ultra's duplicate tool");
            }
        });
        return new ArrayList<>(groups.values());
    }

    private static int find(int[] p, int i) {
        while (p[i] != i) {
            p[i] = p[p[i]];
            i = p[i];
        }
        return i;
    }

    private static void union(int[] p, int a, int b) {
        int ra = find(p, a);
        int rb = find(p, b);
        if (ra != rb) {
            p[Math.max(ra, rb)] = Math.min(ra, rb);
        }
    }

    // ------------------------------------------------------------------ write one work

    @SuppressWarnings("unchecked")
    private void write(List<Claim> group) throws SQLException {
        // primary: a form entry (researcher-curated) with the most filled fields, newest edit first
        Claim primary = group.stream().max(Comparator
                .comparing((Claim c) -> c.formEntry != null)
                .thenComparing(c -> c.result.data().size())
                .thenComparing(c -> c.updated == null ? Instant.EPOCH : c.updated)).orElseThrow();
        String key = groupKey(group, primary);
        if (group.size() > 1) {
            Set<UUID> owners = new LinkedHashSet<>();
            group.forEach(c -> owners.add(c.owner));
            ctx.issues.info("publication", key, null, owners.size() > 1 ? "DUPLICATES_MERGED_ACROSS_RESEARCHERS"
                    : "DUPLICATES_MERGED_SAME_RESEARCHER", group.size() + " claims → 1 publication");
        }
        // contributors: longest author list among the claims, every claimant linked
        Claim authorsFrom = group.stream().max(Comparator.comparing((Claim c) -> authorCount(c.data.get("authors")))
                .thenComparing(c -> c == primary)).orElseThrow();
        Map<String, Object> rule = ctx.mapping.category(primary.category);
        String ownerRole = (String) rule.get("ownerRole");
        List<FormMapper.Contributor> contributors = mapper.contributors(authorsFrom.data.get("authors"), authorsFrom.owner,
                orcid(authorsFrom.owner), authorsFrom.id, ownerRole);
        for (Claim c : group) {
            if (contributors.stream().noneMatch(x -> c.owner.equals(x.personId()))) {
                int idx = mapper.nameMatch(contributors, c.owner);
                if (idx >= 0) {
                    FormMapper.Contributor x = contributors.get(idx);
                    contributors.set(idx, new FormMapper.Contributor(x.name(), c.owner, x.orcid(), x.corresponding(), ownerRole));
                } else {
                    contributors.add(new FormMapper.Contributor(ctx.personName.getOrDefault(c.owner, "—"), c.owner, orcid(c.owner),
                            false, ownerRole));
                    ctx.issues.warning("publication", key, "contributors", "CLAIMANT_ADDED_TO_AUTHOR_LIST",
                            ctx.personName.get(c.owner), "co-author claimant not found by name in the author list");
                }
            }
        }
        // structured co-authorship links (publication_authors) of the staged rows
        Map<UUID, Boolean> confirmed = new HashMap<>();
        group.forEach(c -> confirmed.put(c.owner, true));
        for (Claim c : group) {
            for (Map<String, Object> s : c.staged) {
                for (Map<String, Object> a : ctx.src.by("publication_authors", "staged_publication_id", s.get("id"))) {
                    UUID pid = Db.uuid(a.get("user_id"));
                    String status = Db.str(a.get("status"));
                    if (pid == null || !ctx.persons.contains(pid) || "DECLINED".equals(status)) {
                        continue;
                    }
                    confirmed.merge(pid, "CONFIRMED".equals(status), Boolean::logicalOr);
                    if (contributors.stream().noneMatch(x -> pid.equals(x.personId()))) {
                        Integer order = Db.integer(a.get("author_order"));
                        int idx = order != null && order >= 1 && order <= contributors.size()
                                && contributors.get(order - 1).personId() == null ? order - 1 : mapper.nameMatch(contributors, pid);
                        if (idx >= 0) {
                            FormMapper.Contributor x = contributors.get(idx);
                            contributors.set(idx, new FormMapper.Contributor(x.name(), pid, x.orcid(), x.corresponding(), x.role()));
                        }
                    }
                }
            }
        }
        Map<String, Object> data = new LinkedHashMap<>(primary.result.data());
        data.put("contributors", FormMapper.asFormContributors(contributors));
        FormMapper.Result validated = mapper.validate(new FormMapper.Result(primary.result.recordType(), primary.result.form(), data,
                null, List.of(), primary.result.relation()), primary.id, primary.data);
        Map<String, Object> core = validated.split().core();
        Map<String, Object> extra = validated.split().extra();
        if (!(core.get("title") instanceof Map<?, ?>)) {
            for (Claim c : group) {
                ctx.issues.unmappable("form_entry", c.id, "title", "RECORD_WITHOUT_TITLE", c.data.get("title"));
                ctx.claimOutcome.put(c.id, "UNMAPPABLE");
            }
            return;
        }
        // identifiers of the group (one per scheme; extra DOIs are reported)
        Map<String, String> ids = new TreeMap<>();
        for (Claim c : group) {
            for (String id : c.ids) {
                String scheme = id.substring(0, id.indexOf(':'));
                String value = id.substring(id.indexOf(':') + 1);
                String prev = ids.putIfAbsent(scheme, value);
                if (prev != null && !prev.equals(value)) {
                    ctx.issues.warning("publication", key, scheme, "GROUP_HAS_SEVERAL_IDENTIFIERS", value, "kept " + prev);
                }
            }
        }
        Long mawId = ids.containsKey("maw") ? Long.parseLong(ids.remove("maw")) : null;
        for (String s : List.of("isbn", "issn")) {
            if (core.get(s) instanceof String v) {
                ids.put(s, v);
            }
        }
        // existing Ultra work with the same identifier but not ours → do not duplicate
        UUID mapped = existingPublication(group, key);
        UUID foreign = foreignOwner(ids, mapped);
        if (foreign != null) {
            ctx.issues.add("publication", key, "identifiers", "WORK_ALREADY_IN_ULTRA", Issues.Severity.CONFLICT, ids,
                    "publication " + foreign + " exists in Ultra with the same identifier; claims not migrated, link them in Ultra");
            group.forEach(c -> ctx.claimOutcome.put(c.id, "CONFLICT"));
            return;
        }
        // provenance and source
        boolean anyHarvest = group.stream().anyMatch(c -> !c.staged.isEmpty());
        String harvestLabel = mawId != null ? "MAW" : "RDLSIS";
        String source = anyHarvest ? harvestLabel : "MANUAL";
        Map<String, String> provenance = new TreeMap<>();
        Map<String, Object> harvestedCore = harvestedCore(primary);
        for (String k : core.keySet()) {
            boolean same = harvestedCore != null && ("contributors".equals(k)
                    || Objects.equals(Json.canonical(harvestedCore.get(k)), Json.canonical(core.get(k))));
            provenance.put(k, primary.manualOnly() || !same ? "MANUAL" : harvestLabel);
        }
        boolean retracted = Boolean.TRUE.equals(extra.get("retracted")) || group.stream().flatMap(c -> c.staged.stream())
                .anyMatch(s -> Boolean.TRUE.equals(Json.cast(s.get("metrics_ext")).get("isRetracted")));
        String visibility = group.stream().anyMatch(c -> c.visible) ? "PUBLIC" : "PRIVATE";
        Metrics metrics = metrics(group, key);
        BigDecimal fwci = metrics.fwci;
        Integer authorCount = group.stream().flatMap(c -> c.staged.stream()).map(s -> Db.integer(s.get("author_count")))
                .filter(Objects::nonNull).max(Integer::compare).orElse(null);
        Instant created = group.stream().map(c -> c.created).filter(Objects::nonNull).min(Instant::compareTo).orElse(ctx.now);
        String recordType = validated.recordType();
        Integer schema = schemaVersions.get(recordType);
        if (schema == null) {
            for (Claim c : group) {
                ctx.issues.unmappable("form_entry", c.id, "category", "RECORD_TYPE_NOT_INSTALLED_IN_ULTRA", recordType);
                ctx.claimOutcome.put(c.id, "UNMAPPABLE");
            }
            return;
        }
        String searchText = searchText(core, contributors);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", recordType);
        payload.put("core", core);
        payload.put("extra", extra);
        payload.put("ids", ids);
        payload.put("maw", mawId);
        payload.put("contributors", FormMapper.asFormContributors(contributors));
        payload.put("confirmed", new TreeMap<>(confirmed.entrySet().stream().collect(
                java.util.stream.Collectors.toMap(e -> e.getKey().toString(), Map.Entry::getValue))));
        payload.put("provenance", provenance);
        payload.put("source", source);
        payload.put("visibility", visibility);
        payload.put("retracted", retracted);
        payload.put("metrics", metrics.payload);
        payload.put("authorCount", authorCount);
        Ctx.Outcome[] outcome = new Ctx.Outcome[1];
        Ctx.Writer w = new Ctx.Writer() {
            @Override
            public void insert(UUID id) throws SQLException {
                Db.update(ctx.target, "insert into publication (id, version, created_at, updated_at, public_id, record_type_code, schema_version,"
                                + " publication_type, title) values (?,0,?,?,?,?,?,?,?::jsonb)", id, created, ctx.now,
                        UnitPhase.publicId(publicIds), recordType, schema, core.getOrDefault("publication_type", "core:other"),
                        Json.write(core.get("title")));
                update(id);
            }

            @Override
            public void update(UUID id) throws SQLException {
                Integer year = (Integer) core.get("year");
                String date = (String) core.get("publication_date");
                Db.update(ctx.target, """
                        update publication set record_type_code = ?, schema_version = ?, publication_type = ?, title = ?::jsonb,
                          abstract = ?::jsonb, year = ?, publication_date = ?, venue_name = ?, volume = ?, issue = ?, pages = ?,
                          language = ?, scope = ?, peer_reviewed = ?, open_access = ?, url = ?, keywords = ?, sdgs = ?,
                          is_retracted = ?, extra = ?::jsonb, visibility = ?, source = ?, maw_publication_id = ?,
                          field_provenance = ?::jsonb, search_text = ?, fwci = ?, citation_percentile = ?, updated_at = ?
                        where id = ?""",
                        recordType, schema, core.getOrDefault("publication_type", "core:other"), Json.write(core.get("title")),
                        core.get("abstract") == null ? null : Json.write(core.get("abstract")),
                        year != null ? year.shortValue() : date != null ? Short.valueOf(date.substring(0, 4)) : null, date,
                        Text.trimTo((String) core.get("venue"), 1000), Text.trimTo((String) core.get("volume"), 50),
                        Text.trimTo((String) core.get("issue"), 50), Text.trimTo((String) core.get("pages"), 50), core.get("language"),
                        core.get("scope"), core.get("peer_reviewed"), core.get("open_access"), core.get("url"),
                        Db.textArray(ctx.target, core.get("keywords") == null ? List.of() : (List<String>) core.get("keywords")),
                        Db.shortArray(ctx.target, core.get("sdgs") == null ? List.of() : (List<Integer>) core.get("sdgs")),
                        retracted, Json.write(extra), visibility, source, mawId, Json.write(provenance), searchText, fwci,
                        metrics.percentile, ctx.now, id);
                if (hasAuthorCount) {
                    Db.update(ctx.target, "update publication set author_count = ? where id = ?", authorCount, id);
                }
                children(id, ids, contributors, confirmed, metrics);
            }
        };
        UUID pubId = mapped;
        if (pubId == null) {
            outcome[0] = ctx.sync(PHASE, "publication", key, "publication", payload, null, w);
            pubId = ctx.map.newId("publication", key);
        } else {
            // a claim of this group was migrated before under another group key: keep that work
            ctx.map.put("publication", key, pubId, "");
            outcome[0] = ctx.sync(PHASE, "publication", key, "publication", payload, pubId, w);
        }
        for (Claim c : group) {
            ctx.map.put("publication_claim", c.id, pubId, "");
            for (Map<String, Object> s : c.staged) {
                ctx.map.put("publication_staged", String.valueOf(s.get("id")), pubId, "");
            }
            ctx.claimOutcome.put(c.id, c == primary ? "PUBLICATION" : "MERGED");
            if (c.formEntry != null) {
                ctx.claimPublication.put(UUID.fromString(c.id), pubId);
            }
        }
    }

    private UUID existingPublication(List<Claim> group, String key) throws SQLException {
        if (ctx.map.get("publication", key) != null) {
            return null; // normal path
        }
        for (Claim c : group) {
            UUID prev = ctx.map.newId("publication_claim", c.id);
            if (prev != null) {
                return prev;
            }
        }
        return null;
    }

    private UUID foreignOwner(Map<String, String> ids, UUID mine) throws SQLException {
        for (Map.Entry<String, String> e : ids.entrySet()) {
            if (List.of("isbn", "issn").contains(e.getKey())) {
                continue;
            }
            for (Map<String, Object> r : Db.rows(ctx.target,
                    "select publication_id from publication_identifier where scheme = ? and value = ? and deleted_at is null",
                    e.getKey(), e.getValue())) {
                UUID pid = Db.uuid(r.get("publication_id"));
                if (!pid.equals(mine) && Db.count(ctx.target,
                        "select count(*) from migrate_rdlsis.migration_map where entity = 'publication' and new_id = ?", pid) == 0) {
                    return pid;
                }
            }
        }
        return null;
    }

    private static String groupKey(List<Claim> group, Claim primary) {
        List<String> all = new ArrayList<>();
        for (Claim c : group) {
            all.addAll(c.ids);
        }
        for (String prefix : List.of("doi:", "wos:", "scopus:", "pmid:", "maw:", "openalex:")) {
            String best = all.stream().filter(i -> i.startsWith(prefix)).sorted().findFirst().orElse(null);
            if (best != null) {
                return best;
            }
        }
        return "claim:" + group.stream().map(c -> c.id).sorted().findFirst().orElse(primary.id);
    }

    private static int authorCount(Object authors) {
        return authors instanceof List<?> l ? l.size() : authors == null ? 0 : authors.toString().split(",").length;
    }

    private String orcid(UUID person) throws SQLException {
        return Db.scalar(ctx.target, "select value from person_identifier where person_id = ? and scheme = 'orcid' and deleted_at is null",
                person);
    }

    /** Core values as the harvester delivered them (for provenance comparison). */
    private Map<String, Object> harvestedCore(Claim primary) {
        if (primary.staged.isEmpty()) {
            return null;
        }
        Map<String, Object> rule = ctx.mapping.category(primary.category);
        net.rdlultra.migrate.Issues quiet = new net.rdlultra.migrate.Issues();
        Ctx shadow = new Ctx(ctx.settings, ctx.src, ctx.target, ctx.map, quiet, ctx.catalog, ctx.ref, ctx.mapping, false);
        shadow.personName.putAll(ctx.personName);
        shadow.personNames.putAll(ctx.personNames);
        shadow.persons.addAll(ctx.persons);
        FormMapper m = new FormMapper(shadow);
        FormMapper.Result r = m.map(primary.category, rule, stagedData(primary.staged.getFirst()), primary.id, primary.owner);
        if (r == null) {
            return null;
        }
        Map<String, Object> d = new LinkedHashMap<>(r.data());
        d.put("contributors", List.of(Map.of("name", "x")));
        return m.validate(new FormMapper.Result(r.recordType(), r.form(), d, null, List.of(), null), primary.id, null).split().core();
    }

    private static String searchText(Map<String, Object> core, List<FormMapper.Contributor> contributors) {
        StringBuilder b = new StringBuilder();
        if (core.get("title") instanceof Map<?, ?> t) {
            t.forEach((k, v) -> {
                if (!"lang".equals(k) && !"translationSource".equals(k)) {
                    b.append(v).append(' ');
                }
            });
        }
        contributors.forEach(c -> b.append(c.name()).append(' '));
        if (core.get("venue") != null) {
            b.append(core.get("venue"));
        }
        return Text.fold(b.toString());
    }

    // ------------------------------------------------------------------ metrics / children

    static final class Metrics {
        final Map<String, Object[]> sources = new TreeMap<>();      // source → {externalId, citations}
        final Map<String, Object[]> quartiles = new TreeMap<>();    // source → {quartile, metricYear, value, proxy}
        final Set<String> indexes = new java.util.TreeSet<>();
        final Map<String, Map<Integer, Integer>> byYear = new TreeMap<>();
        BigDecimal fwci;
        BigDecimal percentile;
        final Map<String, Object> payload = new LinkedHashMap<>();
    }

    private Metrics metrics(List<Claim> group, String key) {
        Metrics m = new Metrics();
        for (Claim c : group) {
            for (Map<String, Object> s : c.staged) {
                Map<String, Object> ext = Json.cast(s.get("metrics_ext"));
                source(m, "WOS", Text.normalizeWosUt(Db.str(s.get("wos_id"))), s.get("citation_count_wos"));
                source(m, "SCOPUS", Text.normalizeScopusEid(Db.str(s.get("scopus_eid"))), s.get("citation_count_scopus"));
                source(m, "SCHOLAR", null, s.get("citation_count_scholar"));
                String oa = Db.str(s.get("open_alex_id"));
                source(m, "OPENALEX", oa != null && oa.replaceFirst("^https?://openalex\\.org/", "").matches("W\\d+")
                        ? oa.replaceFirst("^https?://openalex\\.org/", "") : null, s.get("citation_count_rdl"));
                if (s.get("citation_count_crossref") instanceof Number n && n.intValue() > 0) {
                    source(m, "CROSSREF", null, n);
                }
                // quartiles: MAW extended values first, legacy single q_value only with a known source
                quartile(m, "SJR", ext.get("sjrQuartile"), ext.get("sjrMetricYear"), ext.get("sjrValue"), ext.get("sjrProxyYear"));
                quartile(m, "JCR", ext.get("jcrQuartile"), ext.get("jcrYear"), ext.get("jciValue"), null);
                quartile(m, "SCOPUS_CITESCORE", ext.get("citeScoreQuartile"), ext.get("citeScoreYear"), ext.get("citeScore"), null);
                String q = Db.str(s.get("q_value"));
                String qs = Db.str(s.get("quartile_source"));
                if (q != null) {
                    if (qs != null && List.of("SJR", "JCR").contains(qs.toUpperCase(java.util.Locale.ROOT)) && !m.quartiles.containsKey(qs.toUpperCase(java.util.Locale.ROOT))) {
                        quartile(m, qs.toUpperCase(java.util.Locale.ROOT), q, null, null, null);
                    } else if (qs == null) {
                        ctx.issues.dropped("staged_publication", s.get("id"), "q_value", "QUARTILE_SOURCE_UNKNOWN", q);
                    }
                }
                String idx = Db.str(s.get("index_types")) != null ? Db.str(s.get("index_types")) : Db.str(s.get("index_type"));
                if (idx != null) {
                    for (String part : idx.split("\\s*,\\s*")) {
                        if (part.isBlank()) {
                            continue;
                        }
                        String code = Values.code(ctx, "index", part);
                        if (code == null) {
                            ctx.issues.unmappable("staged_publication", s.get("id"), "index_types", "INDEX_UNKNOWN", part);
                        } else {
                            m.indexes.add(code);
                        }
                    }
                }
                if (ext.get("citationsByYear") instanceof Map<?, ?> cby) {
                    cby.forEach((src, years) -> {
                        if (years instanceof Map<?, ?> ym) {
                            ym.forEach((y, n) -> {
                                Integer yy = Values.integer(y);
                                Integer nn = Values.integer(n);
                                if (yy != null && nn != null) {
                                    m.byYear.computeIfAbsent(String.valueOf(src), k -> new TreeMap<>()).merge(yy, nn, Math::max);
                                }
                            });
                        }
                    });
                }
                if (s.get("fwci") instanceof BigDecimal f && (m.fwci == null || f.compareTo(m.fwci) > 0)) {
                    m.fwci = f;
                }
                if (ext.get("citationPercentile") != null) {
                    BigDecimal p = Values.number(ext.get("citationPercentile"));
                    if (p != null && (m.percentile == null || p.compareTo(m.percentile) > 0)) {
                        m.percentile = p;
                    }
                }
            }
        }
        Map<String, Object> srcPayload = new TreeMap<>();
        m.sources.forEach((k, v) -> srcPayload.put(k, java.util.Arrays.asList(v)));
        Map<String, Object> qPayload = new TreeMap<>();
        m.quartiles.forEach((k, v) -> qPayload.put(k, java.util.Arrays.asList(v)));
        m.payload.put("sources", srcPayload);
        m.payload.put("quartiles", qPayload);
        m.payload.put("indexes", List.copyOf(m.indexes));
        m.payload.put("byYear", m.byYear);
        m.payload.put("fwci", m.fwci == null ? null : m.fwci.toPlainString());
        m.payload.put("pct", m.percentile == null ? null : m.percentile.toPlainString());
        return m;
    }

    /** Per source the maximum over the merged claims — never a sum across sources or claims (M5). */
    private static void source(Metrics m, String source, String externalId, Object citations) {
        Integer n = Values.integer(citations);
        if (externalId == null && (n == null || n == 0)) {
            return;
        }
        Object[] prev = m.sources.get(source);
        if (prev == null) {
            m.sources.put(source, new Object[]{externalId, n});
        } else {
            if (prev[0] == null) {
                prev[0] = externalId;
            }
            if (n != null && (prev[1] == null || n > (Integer) prev[1])) {
                prev[1] = n;
            }
        }
    }

    private static void quartile(Metrics m, String source, Object q, Object year, Object value, Object proxy) {
        String qq = q == null ? null : q.toString().strip().toUpperCase(java.util.Locale.ROOT);
        if (qq == null || !qq.matches("Q[1-4]") || m.quartiles.containsKey(source)) {
            return;
        }
        m.quartiles.put(source, new Object[]{qq, Values.integer(year), value == null ? null : Values.number(value), Values.bool(proxy)});
    }

    private void children(UUID pub, Map<String, String> ids, List<FormMapper.Contributor> contributors,
                          Map<UUID, Boolean> confirmed, Metrics m) throws SQLException {
        Db.update(ctx.target, "delete from publication_identifier where publication_id = ?", pub);
        for (Map.Entry<String, String> e : ids.entrySet()) {
            Db.update(ctx.target, "insert into publication_identifier (id, publication_id, scheme, value) values (?,?,?,?)",
                    Text.nameUuid("publication_identifier", pub + "|" + e.getKey()), pub, e.getKey(), e.getValue());
        }
        Db.update(ctx.target, "delete from publication_contributor where publication_id = ?", pub);
        int pos = 1;
        for (FormMapper.Contributor c : contributors) {
            Db.update(ctx.target, """
                    insert into publication_contributor (id, publication_id, position, name, person_id, orcid, role, is_corresponding,
                      institution_match, confirmed) values (?,?,?,?,?,?,?,?,'UNKNOWN',?)""",
                    Text.nameUuid("publication_contributor", pub + "|" + pos), pub, pos, c.name(), c.personId(), c.orcid(), c.role(),
                    c.corresponding(), c.personId() != null && confirmed.getOrDefault(c.personId(), false));
            pos++;
        }
        Db.update(ctx.target, "delete from publication_source_metric where publication_id = ?", pub);
        for (Map.Entry<String, Object[]> e : m.sources.entrySet()) {
            Db.update(ctx.target, """
                    insert into publication_source_metric (publication_id, source, external_id, citations, active, updated_at)
                    values (?,?,?,?,true,?)""", pub, e.getKey(), e.getValue()[0], e.getValue()[1], ctx.now);
        }
        Db.update(ctx.target, "delete from publication_citation_year where publication_id = ?", pub);
        for (Map.Entry<String, Map<Integer, Integer>> e : m.byYear.entrySet()) {
            for (Map.Entry<Integer, Integer> y : e.getValue().entrySet()) {
                Db.update(ctx.target, "insert into publication_citation_year (publication_id, source, year, citations) values (?,?,?,?)",
                        pub, e.getKey(), y.getKey().shortValue(), y.getValue());
            }
        }
        Db.update(ctx.target, "delete from publication_quartile where publication_id = ?", pub);
        for (Map.Entry<String, Object[]> e : m.quartiles.entrySet()) {
            Object[] q = e.getValue();
            Db.update(ctx.target, """
                    insert into publication_quartile (publication_id, source, best_quartile, metric_year, proxy_year, value)
                    values (?,?,?,?,?,?)""", pub, e.getKey(), q[0], q[1] == null ? null : ((Integer) q[1]).shortValue(),
                    Boolean.TRUE.equals(q[3]), q[2]);
        }
        Db.update(ctx.target, "delete from publication_index where publication_id = ?", pub);
        for (String code : m.indexes) {
            Db.update(ctx.target, "insert into publication_index (publication_id, index_code) values (?,?)", pub, code);
        }
    }

    // ------------------------------------------------------------------ relations (corrigendum, preprint)

    private void relations(List<Claim> claims) throws SQLException {
        for (Claim c : claims) {
            if (c.result == null || c.result.relation() == null || c.formEntry == null) {
                continue;
            }
            UUID from = ctx.claimPublication.get(UUID.fromString(c.id));
            Object target = c.result.relation().get("target");
            String kind = String.valueOf(c.result.relation().get("kind"));
            UUID to = null;
            for (String candidate : relationCandidates(target)) {
                try {
                    to = ctx.claimPublication.get(UUID.fromString(candidate));
                } catch (IllegalArgumentException ignored) {
                    // not a uuid
                }
                if (to != null) {
                    break;
                }
            }
            if (from == null || to == null || from.equals(to)) {
                ctx.issues.unmappable("form_entry", c.id, "relation", "RELATION_TARGET_UNRESOLVED", target);
                continue;
            }
            UUID rid = Text.nameUuid("publication_relation", from + "|" + to + "|" + kind);
            UUID f = from;
            UUID t = to;
            ctx.sync(PHASE, "publication_relation", c.id, null, Map.of("from", from.toString(), "to", to.toString(), "kind", kind), rid,
                    new Ctx.Writer() {
                        @Override
                        public void insert(UUID id) throws SQLException {
                            Db.update(ctx.target, "insert into publication_relation (id, from_id, to_id, kind, created_at) values (?,?,?,?,?) "
                                    + "on conflict (from_id, to_id, kind) do nothing", id, f, t, kind, ctx.now);
                        }

                        @Override
                        public void update(UUID id) throws SQLException {
                            Db.update(ctx.target, "delete from publication_relation where id = ?", id);
                            insert(id);
                        }
                    });
        }
    }

    private static List<String> relationCandidates(Object target) {
        List<String> out = new ArrayList<>();
        if (target instanceof Map<?, ?> m) {
            for (String k : List.of("id", "value", "formEntryId", "entryId")) {
                if (m.get(k) != null) {
                    out.add(m.get(k).toString());
                }
            }
        } else if (target instanceof List<?> l) {
            l.forEach(x -> out.addAll(relationCandidates(x)));
        } else if (target != null) {
            out.add(target.toString());
        }
        return out;
    }
}
