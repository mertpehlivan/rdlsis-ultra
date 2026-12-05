package net.rdlultra.publicsite.internal;

import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.json.Json;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * OAI-PMH 2.0 data provider for public works (PLAN §12): oai_dc and oai_openaire (OpenAIRE
 * Literature Guidelines v4), sets per publication type, cursor-based resumption tokens,
 * transient deletion support. Served at /api/v1/public/oai; the portal maps /oai to it.
 */
@RestController
class OaiPmhController {

    static final int PAGE = 100;
    private static final Set<String> FORMATS = Set.of("oai_dc", "oai_openaire");
    private static final MediaType XML = new MediaType("text", "xml", StandardCharsets.UTF_8);

    private final JdbcTemplate jdbc;
    private final InstitutionInfo institution;
    /** Public base URL: database setting (AppSettings), read at use — environment value only as a first-boot seed. */
    private final net.rdlultra.platform.AppSettings appSettings;

    OaiPmhController(JdbcTemplate jdbc, InstitutionInfo institution, net.rdlultra.platform.AppSettings appSettings) {
        this.jdbc = jdbc;
        this.institution = institution;
        this.appSettings = appSettings;
    }

    private String baseUrl() {
        return institution.current().map(InstitutionInfo.Institution::publicBaseUrl)
                .filter(s -> s != null && !s.isBlank()).map(s -> s.replaceAll("/+$", "")).orElse(appSettings.publicBaseUrl());
    }

    private String repoHost() {
        try {
            String h = URI.create(baseUrl()).getHost();
            return h == null ? "localhost" : h;
        } catch (IllegalArgumentException e) {
            return "localhost";
        }
    }

    @RequestMapping(value = "/api/v1/public/oai", method = {RequestMethod.GET, RequestMethod.POST})
    ResponseEntity<String> handle(@RequestParam Map<String, String> params) {
        String verb = params.get("verb");
        StringBuilder x = new StringBuilder(4096);
        x.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<OAI-PMH xmlns=\"http://www.openarchives.org/OAI/2.0/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"")
                .append(" xsi:schemaLocation=\"http://www.openarchives.org/OAI/2.0/ http://www.openarchives.org/OAI/2.0/OAI-PMH.xsd\">")
                .append("<responseDate>").append(Instant.now().truncatedTo(ChronoUnit.SECONDS)).append("</responseDate>");
        try {
            String body = switch (verb == null ? "" : verb) {
                case "Identify" -> only(params, Set.of()) + identify();
                case "ListMetadataFormats" -> only(params, Set.of("identifier")) + listFormats(params.get("identifier"));
                case "ListSets" -> only(params, Set.of("resumptionToken")) + listSets(params.get("resumptionToken"));
                case "GetRecord" -> only(params, Set.of("identifier", "metadataPrefix")) + getRecord(params);
                case "ListIdentifiers", "ListRecords" -> only(params, Set.of("metadataPrefix", "from", "until", "set", "resumptionToken"))
                        + list(params, "ListRecords".equals(verb));
                default -> throw new OaiError("badVerb", "Illegal or missing verb");
            };
            x.append(request(params, true)).append(body);
        } catch (OaiError e) {
            x.append(request(params, !"badVerb".equals(e.code) && !"badArgument".equals(e.code)))
                    .append("<error code=\"").append(e.code).append("\">").append(esc(e.getMessage())).append("</error>");
        }
        x.append("</OAI-PMH>");
        return ResponseEntity.ok().contentType(XML).body(x.toString());
    }

    static final class OaiError extends RuntimeException {
        final String code;

        OaiError(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private String request(Map<String, String> params, boolean withAttributes) {
        StringBuilder r = new StringBuilder("<request");
        if (withAttributes) {
            params.forEach((k, v) -> r.append(' ').append(k.replaceAll("[^A-Za-z]", "")).append("=\"").append(esc(v)).append('"'));
        }
        return r.append('>').append(esc(baseUrl() + "/oai")).append("</request>").toString();
    }

    private static String only(Map<String, String> params, Set<String> allowed) {
        for (String k : params.keySet()) {
            if (!k.equals("verb") && !allowed.contains(k)) {
                throw new OaiError("badArgument", "Illegal argument: " + k);
            }
        }
        if (params.containsKey("resumptionToken") && params.size() > 2) {
            throw new OaiError("badArgument", "resumptionToken is an exclusive argument");
        }
        return "";
    }

    // ---------------------------------------------------------------- verbs

    private String identify() {
        Timestamp earliest = jdbc.queryForObject("select min(updated_at) from publication", Timestamp.class);
        var inst = institution.current();
        String name = inst.map(i -> i.displayName("en")).orElse("RDL Ultra");
        String email = inst.map(InstitutionInfo.Institution::contactEmail).filter(s -> s != null && !s.isBlank())
                .orElse("admin@" + repoHost());
        return "<Identify><repositoryName>" + esc(name) + "</repositoryName><baseURL>" + esc(baseUrl() + "/oai")
                + "</baseURL><protocolVersion>2.0</protocolVersion><adminEmail>" + esc(email) + "</adminEmail>"
                + "<earliestDatestamp>" + (earliest == null ? "2000-01-01T00:00:00Z"
                : earliest.toInstant().truncatedTo(ChronoUnit.SECONDS)) + "</earliestDatestamp>"
                + "<deletedRecord>transient</deletedRecord><granularity>YYYY-MM-DDThh:mm:ssZ</granularity>"
                + "<description><oai-identifier xmlns=\"http://www.openarchives.org/OAI/2.0/oai-identifier\""
                + " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:schemaLocation=\"http://www.openarchives.org/OAI/2.0/oai-identifier"
                + " http://www.openarchives.org/OAI/2.0/oai-identifier.xsd\"><scheme>oai</scheme><repositoryIdentifier>"
                + esc(repoHost()) + "</repositoryIdentifier><delimiter>:</delimiter><sampleIdentifier>oai:" + esc(repoHost())
                + ":publication/abc123</sampleIdentifier></oai-identifier></description></Identify>";
    }

    private String listFormats(String identifier) {
        if (identifier != null) {
            resolve(identifier);
        }
        return "<ListMetadataFormats>"
                + "<metadataFormat><metadataPrefix>oai_dc</metadataPrefix><schema>http://www.openarchives.org/OAI/2.0/oai_dc.xsd</schema>"
                + "<metadataNamespace>http://www.openarchives.org/OAI/2.0/oai_dc/</metadataNamespace></metadataFormat>"
                + "<metadataFormat><metadataPrefix>oai_openaire</metadataPrefix>"
                + "<schema>https://www.openaire.eu/schema/repo-lit/4.0/openaire.xsd</schema>"
                + "<metadataNamespace>http://namespace.openaire.eu/schema/oaire/</metadataNamespace></metadataFormat>"
                + "</ListMetadataFormats>";
    }

    private String listSets(String token) {
        if (token != null) {
            throw new OaiError("badResumptionToken", "No resumption for ListSets");
        }
        StringBuilder b = new StringBuilder("<ListSets>");
        b.append("<set><setSpec>openaire</setSpec><setName>OpenAIRE</setName></set>");
        jdbc.query("""
                select code, coalesce(labels ->> 'en', labels ->> 'tr') as name from ref_item
                where list_code = 'publication_type' and deleted_at is null and active order by sort_order""",
                rs -> {
                    b.append("<set><setSpec>type:").append(esc(setSpec(rs.getString(1)))).append("</setSpec><setName>")
                            .append(esc(rs.getString(2))).append("</setName></set>");
                });
        return b.append("</ListSets>").toString();
    }

    /** setSpec allows [A-Za-z0-9-_.!~*'()]; type codes use ':' which we map to '.'. */
    static String setSpec(String code) {
        return code.replace(':', '.');
    }

    private String getRecord(Map<String, String> p) {
        String prefix = p.get("metadataPrefix");
        if (p.get("identifier") == null || prefix == null) {
            throw new OaiError("badArgument", "identifier and metadataPrefix are required");
        }
        requireFormat(prefix);
        UUID id = resolve(p.get("identifier"));
        List<String> recs = records("w.id = ?", List.of(id), prefix, true, 1);
        return "<GetRecord>" + recs.getFirst() + "</GetRecord>";
    }

    private UUID resolve(String identifier) {
        String prefix = "oai:" + repoHost() + ":publication/";
        if (!identifier.startsWith(prefix)) {
            throw new OaiError("idDoesNotExist", "Unknown identifier");
        }
        List<UUID> ids = jdbc.queryForList("""
                select id from publication where public_id = ? and ((deleted_at is null and visibility = 'PUBLIC') or oai_exposed)""",
                UUID.class, identifier.substring(prefix.length()));
        if (ids.isEmpty()) {
            throw new OaiError("idDoesNotExist", "Unknown identifier");
        }
        return ids.getFirst();
    }

    private static void requireFormat(String prefix) {
        if (!FORMATS.contains(prefix)) {
            throw new OaiError("cannotDisseminateFormat", "Unsupported metadataPrefix");
        }
    }

    record Cursor(String prefix, String from, String until, String set, Instant afterTs, UUID afterId) {
    }

    private String list(Map<String, String> p, boolean full) {
        Cursor c;
        if (p.get("resumptionToken") != null) {
            try {
                c = Json.read(new String(Base64.getUrlDecoder().decode(p.get("resumptionToken")), StandardCharsets.UTF_8), Cursor.class);
            } catch (RuntimeException e) {
                throw new OaiError("badResumptionToken", "Invalid resumptionToken");
            }
        } else {
            if (p.get("metadataPrefix") == null) {
                throw new OaiError("badArgument", "metadataPrefix is required");
            }
            c = new Cursor(p.get("metadataPrefix"), p.get("from"), p.get("until"), p.get("set"), null, null);
        }
        requireFormat(c.prefix());
        // L13: a record appears (live) when public, or as a deleted header only when it was public at some point
        // (oai_exposed, maintained by a trigger) — never-public deleted/private works stay invisible
        StringBuilder where = new StringBuilder("((w.deleted_at is null and w.visibility = 'PUBLIC') or w.oai_exposed)");
        List<Object> args = new ArrayList<>();
        Instant from = date(c.from(), false);
        Instant until = date(c.until(), true);
        if (from != null && until != null && from.isAfter(until)) {
            throw new OaiError("badArgument", "from is after until");
        }
        if (c.from() != null && c.until() != null && c.from().length() != c.until().length()) {
            throw new OaiError("badArgument", "from and until must have the same granularity");
        }
        if (from != null) {
            where.append(" and w.updated_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (until != null) {
            where.append(" and w.updated_at <= ?");
            args.add(Timestamp.from(until));
        }
        if (c.set() != null) {
            if (c.set().startsWith("type:")) {
                where.append(" and replace(w.publication_type, ':', '.') = ?");
                args.add(c.set().substring(5));
            } else if (!c.set().equals("openaire")) {
                throw new OaiError("noRecordsMatch", "Unknown set");
            }
        }
        long total = jdbc.queryForObject("select count(*) from publication w where " + where, Long.class, args.toArray());
        if (c.afterTs() != null) {
            where.append(" and (w.updated_at, w.id) > (?, ?)");
            args.add(Timestamp.from(c.afterTs()));
            args.add(c.afterId());
        }
        List<Object[]> keys = new ArrayList<>();
        List<String> recs = records(where.toString(), args, c.prefix(), full, PAGE + 1, keys);
        if (recs.isEmpty()) {
            if (c.afterTs() != null) {
                throw new OaiError("badResumptionToken", "Expired or invalid resumptionToken");
            }
            throw new OaiError("noRecordsMatch", "No records match the request");
        }
        String verb = full ? "ListRecords" : "ListIdentifiers";
        StringBuilder b = new StringBuilder("<").append(verb).append('>');
        boolean more = recs.size() > PAGE;
        recs.stream().limit(PAGE).forEach(b::append);
        if (more || c.afterTs() != null) {
            String token = "";
            if (more) {
                Object[] last = keys.get(PAGE - 1);
                Cursor next = new Cursor(c.prefix(), c.from(), c.until(), c.set(), (Instant) last[0], (UUID) last[1]);
                token = Base64.getUrlEncoder().withoutPadding().encodeToString(Json.write(next).getBytes(StandardCharsets.UTF_8));
            }
            b.append("<resumptionToken completeListSize=\"").append(total).append("\">").append(token).append("</resumptionToken>");
        }
        return b.append("</").append(verb).append('>').toString();
    }

    private static Instant date(String s, boolean endOfDay) {
        if (s == null) {
            return null;
        }
        try {
            if (s.length() == 10) {
                Instant d = java.time.LocalDate.parse(s).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
                return endOfDay ? d.plus(1, ChronoUnit.DAYS).minusSeconds(1) : d;
            }
            if (s.length() == 20 && s.endsWith("Z")) {
                return Instant.parse(s);
            }
        } catch (DateTimeParseException e) {
            // fall through
        }
        throw new OaiError("badArgument", "Bad date: " + s);
    }

    // ---------------------------------------------------------------- records

    private List<String> records(String where, List<Object> args, String prefix, boolean full, int limit) {
        return records(where, args, prefix, full, limit, new ArrayList<>());
    }

    private List<String> records(String where, List<Object> args, String prefix, boolean full, int limit, List<Object[]> keys) {
        List<Object> a = new ArrayList<>(args);
        a.add(limit);
        String host = repoHost();
        String base = baseUrl();
        return jdbc.query("""
                select w.id, w.public_id, w.updated_at, w.deleted_at, w.visibility, w.publication_type, w.title::text as title,
                  w.abstract::text as abstract, w.year, w.publication_date, w.venue_name, w.volume, w.issue, w.pages,
                  w.language, w.keywords, w.open_access, w.url,
                  r.meta ->> 'coar' as coar, r.labels ->> 'en' as type_en, (o.meta ->> 'open')::boolean as is_open,
                  (select json_agg(json_build_object('name', c.name, 'orcid', c.orcid) order by c.position)
                     from publication_contributor c where c.publication_id = w.id)::text as authors,
                  (select json_agg(json_build_object('scheme', i.scheme, 'value', i.value))
                     from publication_identifier i where i.publication_id = w.id and i.deleted_at is null)::text as ids
                from publication w
                left join ref_item r on r.list_code = 'publication_type' and r.code = w.publication_type and r.deleted_at is null
                left join ref_item o on o.list_code = 'open_access_status' and o.code = w.open_access and o.deleted_at is null
                where %s order by w.updated_at, w.id limit ?""".formatted(where), (rs, i) -> {
            Instant ts = rs.getTimestamp("updated_at").toInstant();
            keys.add(new Object[]{ts, rs.getObject("id", UUID.class)});
            boolean deleted = rs.getTimestamp("deleted_at") != null || !"PUBLIC".equals(rs.getString("visibility"));
            String header = "<header" + (deleted ? " status=\"deleted\"" : "") + "><identifier>oai:" + esc(host)
                    + ":publication/" + esc(rs.getString("public_id")) + "</identifier><datestamp>"
                    + ts.truncatedTo(ChronoUnit.SECONDS) + "</datestamp>"
                    + "<setSpec>type:" + esc(setSpec(rs.getString("publication_type"))) + "</setSpec>"
                    + "<setSpec>openaire</setSpec></header>";
            if (!full) {
                return header;
            }
            if (deleted) {
                return "<record>" + header + "</record>";
            }
            Work w = Work.from(rs, base);
            return "<record>" + header + "<metadata>" + ("oai_dc".equals(prefix) ? w.dc() : w.openaire()) + "</metadata></record>";
        }, a.toArray());
    }

    /** Flattened work used by both metadata formats. */
    record Work(String publicId, Map<String, String> titles, String lang, Map<String, String> abstracts, Integer year,
                String date, String venue, String volume, String issue, String pages, String language, List<String> keywords,
                boolean open, String coar, String typeEn, List<Map<String, String>> authors, List<Map<String, String>> ids,
                String landing) {

        @SuppressWarnings("unchecked")
        static Work from(java.sql.ResultSet rs, String base) throws java.sql.SQLException {
            Map<String, String> titles = text(rs.getString("title"));
            Map<String, String> abstracts = text(rs.getString("abstract"));
            String authors = rs.getString("authors");
            String ids = rs.getString("ids");
            java.sql.Array kw = rs.getArray("keywords");
            Object y = rs.getObject("year");
            return new Work(rs.getString("public_id"), titles, titles.get("lang"), abstracts,
                    y == null ? null : ((Number) y).intValue(), rs.getString("publication_date"), rs.getString("venue_name"),
                    rs.getString("volume"), rs.getString("issue"), rs.getString("pages"), rs.getString("language"),
                    kw == null ? List.of() : List.of((String[]) kw.getArray()),
                    Boolean.TRUE.equals(rs.getObject("is_open")), coarCode(rs.getString("coar")), rs.getString("type_en"),
                    authors == null ? List.of() : Json.read(authors, List.class),
                    ids == null ? List.of() : Json.read(ids, List.class),
                    base + "/publications/" + rs.getString("public_id"));
        }

        @SuppressWarnings("unchecked")
        private static Map<String, String> text(String json) {
            if (json == null) {
                return Map.of();
            }
            Map<String, Object> m = Json.read(json, Map.class);
            Map<String, String> out = new LinkedHashMap<>();
            m.forEach((k, v) -> {
                if (v instanceof String s && !s.isBlank()) {
                    out.put(k, s);
                }
            });
            return out;
        }

        /** Original-language value first, then the translations. */
        private List<Map.Entry<String, String>> ordered(Map<String, String> m) {
            List<Map.Entry<String, String>> out = new ArrayList<>();
            String orig = m.get("lang");
            if (orig != null && m.get(orig) != null) {
                out.add(Map.entry(orig, m.get(orig)));
            }
            m.forEach((k, v) -> {
                if (!k.equals("lang") && !k.equals(orig)) {
                    out.add(Map.entry(k, v));
                }
            });
            return out;
        }

        private String id(String scheme) {
            return ids.stream().filter(i -> scheme.equals(i.get("scheme"))).map(i -> i.get("value")).findFirst().orElse(null);
        }

        String dc() {
            StringBuilder b = new StringBuilder("<oai_dc:dc xmlns:oai_dc=\"http://www.openarchives.org/OAI/2.0/oai_dc/\""
                    + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\""
                    + " xsi:schemaLocation=\"http://www.openarchives.org/OAI/2.0/oai_dc/ http://www.openarchives.org/OAI/2.0/oai_dc.xsd\">");
            ordered(titles).forEach(e -> el(b, "dc:title", e.getValue(), e.getKey()));
            authors.forEach(a -> el(b, "dc:creator", a.get("name"), null));
            keywords.forEach(k -> el(b, "dc:subject", k, null));
            ordered(abstracts).forEach(e -> el(b, "dc:description", e.getValue(), e.getKey()));
            el(b, "dc:publisher", venue, null);
            el(b, "dc:date", date != null ? date : year == null ? null : year.toString(), null);
            el(b, "dc:type", "info:eu-repo/semantics/" + euRepoType(), null);
            el(b, "dc:type", typeEn, null);
            el(b, "dc:identifier", landing, null);
            ids.forEach(i -> el(b, "dc:identifier", "doi".equals(i.get("scheme")) ? "https://doi.org/" + i.get("value")
                    : i.get("scheme") + ":" + i.get("value"), null));
            el(b, "dc:language", language, null);
            el(b, "dc:rights", "info:eu-repo/semantics/" + (open ? "openAccess" : "closedAccess"), null);
            return b.append("</oai_dc:dc>").toString();
        }

        private String euRepoType() {
            return switch (coar == null ? "" : coar) {
                case "c_6501", "c_dcae04bc", "c_b239", "c_545b" -> "article";
                case "c_2f33" -> "book";
                case "c_3248" -> "bookPart";
                case "c_5794", "c_6670" -> "conferenceObject";
                case "c_46ec" -> "doctoralThesis";
                case "c_816b" -> "preprint";
                case "c_93fc" -> "report";
                default -> "other";
            };
        }

        String openaire() {
            StringBuilder b = new StringBuilder("<oaire:resource xmlns:oaire=\"http://namespace.openaire.eu/schema/oaire/\""
                    + " xmlns:datacite=\"http://datacite.org/schema/kernel-4\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                    + " xmlns:dcterms=\"http://purl.org/dc/terms/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\""
                    + " xsi:schemaLocation=\"http://namespace.openaire.eu/schema/oaire/ https://www.openaire.eu/schema/repo-lit/4.0/openaire.xsd\">");
            b.append("<datacite:titles>");
            ordered(titles).forEach(e -> el(b, "datacite:title", e.getValue(), e.getKey()));
            b.append("</datacite:titles><datacite:creators>");
            for (Map<String, String> a : authors) {
                b.append("<datacite:creator>");
                el(b, "datacite:creatorName", a.get("name"), null);
                if (a.get("orcid") != null) {
                    b.append("<datacite:nameIdentifier nameIdentifierScheme=\"ORCID\" schemeURI=\"https://orcid.org\">")
                            .append(esc(a.get("orcid"))).append("</datacite:nameIdentifier>");
                }
                b.append("</datacite:creator>");
            }
            b.append("</datacite:creators>");
            String doi = id("doi");
            if (doi != null) {
                b.append("<datacite:identifier identifierType=\"DOI\">").append(esc(doi)).append("</datacite:identifier>");
            } else {
                b.append("<datacite:identifier identifierType=\"URL\">").append(esc(landing)).append("</datacite:identifier>");
            }
            b.append("<datacite:alternateIdentifiers><datacite:alternateIdentifier alternateIdentifierType=\"URL\">")
                    .append(esc(landing)).append("</datacite:alternateIdentifier></datacite:alternateIdentifiers>");
            String issued = date != null ? date : year == null ? null : year.toString();
            if (issued != null) {
                b.append("<datacite:dates><datacite:date dateType=\"Issued\">").append(esc(issued)).append("</datacite:date></datacite:dates>");
            }
            el(b, "dc:language", language, null);
            el(b, "dc:publisher", venue, null);
            String c = coar == null ? "c_1843" : coar;
            b.append("<oaire:resourceType resourceTypeGeneral=\"").append("c_ddb1".equals(c) ? "dataset"
                            : "c_5ce6".equals(c) ? "software" : "literature")
                    .append("\" uri=\"http://purl.org/coar/resource_type/").append(esc(c)).append("\">")
                    .append(esc(typeEn == null ? "other" : typeEn)).append("</oaire:resourceType>");
            ordered(abstracts).forEach(e -> el(b, "dc:description", e.getValue(), e.getKey()));
            b.append("<datacite:rights rightsURI=\"http://purl.org/coar/access_right/").append(open ? "c_abf2\">open access"
                    : "c_14cb\">metadata only access").append("</datacite:rights>");
            if (!keywords.isEmpty()) {
                b.append("<datacite:subjects>");
                keywords.forEach(k -> el(b, "datacite:subject", k, null));
                b.append("</datacite:subjects>");
            }
            if (venue != null) {
                el(b, "oaire:citationTitle", venue, null);
            }
            el(b, "oaire:citationVolume", volume, null);
            el(b, "oaire:citationIssue", issue, null);
            if (pages != null) {
                String[] p = pages.split("[-–]", 2);
                el(b, "oaire:citationStartPage", p[0].strip(), null);
                if (p.length > 1) {
                    el(b, "oaire:citationEndPage", p[1].strip(), null);
                }
            }
            return b.append("</oaire:resource>").toString();
        }

        private static void el(StringBuilder b, String name, String value, String lang) {
            if (value == null || value.isBlank()) {
                return;
            }
            b.append('<').append(name);
            if (lang != null && lang.matches("[a-z]{2,3}")) {
                b.append(" xml:lang=\"").append(lang).append('"');
            }
            b.append('>').append(esc(value)).append("</").append(name).append('>');
        }
    }

    /** XML 1.0 escape, dropping characters that are illegal in XML. */
    /**
     * COAR resource type code from list meta: V10/V19 store short codes ({@code c_6501}), catalogue lists the full
     * URI — the prefix is stripped; anything that is not a plain code falls back to {@code c_1843} (L13).
     */
    static String coarCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String c = raw.strip();
        int slash = c.lastIndexOf('/');
        if (slash >= 0) {
            c = c.substring(slash + 1);
        }
        return c.matches("c_[0-9a-zA-Z]{1,16}") ? c : "c_1843";
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 16);
        s.codePoints().forEach(cp -> {
            switch (cp) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&apos;");
                default -> {
                    if (cp == 0x9 || cp == 0xA || cp == 0xD || (cp >= 0x20 && cp <= 0xD7FF)
                            || (cp >= 0xE000 && cp <= 0xFFFD) || cp >= 0x10000) {
                        b.appendCodePoint(cp);
                    }
                }
            }
        });
        return b.toString();
    }
}
