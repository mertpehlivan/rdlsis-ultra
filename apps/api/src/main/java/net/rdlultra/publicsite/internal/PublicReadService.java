package net.rdlultra.publicsite.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.json.Rows;
import net.rdlultra.shared.text.Slugs;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read model for the public portal (PLAN §12). Only public data: active people with a public
 * profile and records with visibility PUBLIC. Plain SQL against typed tables — no N+1, no
 * in-memory paging (rdl-sis audit B5).
 */
@Service
class PublicReadService {

    private final JdbcTemplate jdbc;

    PublicReadService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static String loc(String locale) {
        return locale != null && locale.matches("tr|en|az") ? locale : "tr";
    }

    /** SQL expression resolving a LocalizedText jsonb column with fallback; locale is whitelisted. */
    static String label(String column, String locale) {
        String l = loc(locale);
        return "coalesce(" + column + " ->> '" + l + "', " + column + " ->> 'tr', " + column + " ->> 'en', " + column + " ->> 'az')";
    }

    /** Title of a work: requested UI locale, else original language. */
    static String workTitle(String column, String locale) {
        String l = loc(locale);
        return "coalesce(" + column + " ->> '" + l + "', " + column + " ->> (" + column + " ->> 'lang'), "
                + column + " ->> 'tr', " + column + " ->> 'en', " + column + " ->> 'az')";
    }

    static final String PUBLIC_PERSON ="p.deleted_at is null and p.status = 'ACTIVE' and p.public_profile";

    // ---------------------------------------------------------------- researchers

    record ResearcherRow(String slug, String displayName, String academicTitle, String unitSlug, String unitName,
                         boolean hasPhoto, String photoUrl, long publications) {
    }

    /** Public photo URL of a researcher; carries the content version so browsers may cache it. */
    static String photoUrl(String slug, String photoKey) {
        return photoKey == null || photoKey.length() < 12 ? null
                : "/api/v1/public/researchers/" + slug + "/photo?v=" + photoKey.substring(0, 12);
    }

    record Page<T>(List<T> items, int page, int size, long total) {
    }

    Page<ResearcherRow> researchers(String q, String unitSlug, String locale, int page, int size) {
        String folded = q == null || q.isBlank() ? "" : Slugs.fold(q.strip());
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(PUBLIC_PERSON);
        if (!folded.isEmpty()) {
            where.append(" and p.search_text like ? escape '\\'");
            args.add("%" + Slugs.likeEscape(folded) + "%");
        }
        if (unitSlug != null) {
            where.append(" ").append("""
                     and exists (select 1 from affiliation a join org_unit uu on uu.id = a.unit_id
                       join org_unit root on root.slug = ? and uu.path <@ root.path
                       where a.person_id = p.id and a.deleted_at is null and (a.end_date is null or a.end_date >= current_date))""");
            args.add(unitSlug);
        }
        Long total = jdbc.queryForObject("select count(*) from person p where " + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<ResearcherRow> rows = jdbc.query("""
                select p.slug, p.given_name || ' ' || p.family_name as name, p.photo_object_key as photo,
                  (select %s from academic_title_award t join ref_item r on r.list_code = 'academic_title' and r.code = t.title_code
                     where t.person_id = p.id and t.deleted_at is null order by t.conferred_on desc nulls last, r.sort_order limit 1) as title,
                  u.slug as unit_slug, %s as unit_name,
                  (select count(*) from publication_contributor c join publication w on w.id = c.publication_id
                     where c.person_id = p.id and w.deleted_at is null and w.visibility = 'PUBLIC') as pubs
                from person p
                left join lateral (select unit_id from affiliation a where a.person_id = p.id and a.deleted_at is null
                     and (a.end_date is null or a.end_date >= current_date) order by a.is_primary desc limit 1) a on true
                left join org_unit u on u.id = a.unit_id
                where %s order by p.family_name, p.given_name limit ? offset ?""".formatted(
                        label("r.labels", locale), label("u.name", locale), where),
                (rs, i) -> new ResearcherRow(rs.getString("slug"), rs.getString("name"), rs.getString("title"),
                        rs.getString("unit_slug"), rs.getString("unit_name"), rs.getString("photo") != null,
                        photoUrl(rs.getString("slug"), rs.getString("photo")), rs.getLong("pubs")),
                pageArgs.toArray());
        return new Page<>(rows, page, size, total == null ? 0 : total);
    }

    Map<String, Object> researcher(String slug, String locale) {
        List<Map<String, Object>> found = rows("""
                select p.id, p.public_id, p.slug, p.given_name, p.family_name, p.biography::text as biography,
                  p.research_interests::text as research_interests, p.photo_object_key is not null as has_photo,
                  p.photo_object_key as photo_key, p.updated_at,
                  p.contact_public, p.phone, p.office, p.website, p.employment_public, p.languages_public,
                  p.research_areas_public
                from person p where p.slug = ? and %s""".formatted(PUBLIC_PERSON), slug);
        if (found.isEmpty()) {
            throw new DomainException.NotFound("Researcher", slug);
        }
        Map<String, Object> p = new LinkedHashMap<>(found.getFirst());
        UUID id = (UUID) p.remove("id");
        p.put("photoUrl", photoUrl((String) p.get("slug"), (String) p.remove("photoKey")));
        // Ş4: contact details leave the server only when the person made them public
        boolean contactPublic = Boolean.TRUE.equals(p.remove("contactPublic"));
        Object phone = p.remove("phone");
        Object office = p.remove("office");
        Object website = p.remove("website");
        if (contactPublic) {
            Map<String, Object> contact = new LinkedHashMap<>();
            contact.put("phone", phone);
            contact.put("office", office);
            contact.put("website", website);
            p.put("contact", contact);
        } else {
            p.put("contact", null);
        }
        // M7: section-level visibility (employment history, language skills incl. exam scores, research areas)
        boolean employmentPublic = Boolean.TRUE.equals(p.remove("employmentPublic"));
        boolean languagesPublic = Boolean.TRUE.equals(p.remove("languagesPublic"));
        boolean areasPublic = Boolean.TRUE.equals(p.remove("researchAreasPublic"));
        p.put("researchAreas", !areasPublic ? List.of() : rows("""
                select a.area::text as area, a.sub_area::text as sub_area, a.keywords, a.classification_code,
                  %s as classification
                from person_research_area a
                left join ref_item r on r.list_code = 'research_field' and r.code = a.classification_code and r.deleted_at is null
                where a.person_id = ? and a.deleted_at is null order by a.sort_order, a.created_at""".formatted(
                        label("r.labels", locale)), id).stream().map(this::researchArea).toList());
        p.put("employment", !employmentPublic ? List.of() : rows("""
                select e.employer_name, e.employer_ror, e.country_code, e.position_title, e.sector_code, %s as sector,
                  e.start_year, e.start_month, e.end_year, e.end_month
                from employment_history e
                left join ref_item r on r.list_code = 'employment_sector' and r.code = e.sector_code and r.deleted_at is null
                where e.person_id = ? and e.deleted_at is null
                order by e.start_year desc nulls last, e.start_month desc nulls last""".formatted(label("r.labels", locale)), id));
        p.put("languageSkills", !languagesPublic ? List.of() : rows("""
                select l.language_code, %s as language, l.native as native_speaker, l.reading, l.writing, l.speaking,
                  l.listening, l.exam_code, %s as exam, l.exam_score, l.exam_date
                from language_skill l
                left join ref_item lr on lr.list_code = 'language' and lr.code = l.language_code and lr.deleted_at is null
                left join ref_item er on er.list_code = 'language_exam' and er.code = l.exam_code and er.deleted_at is null
                where l.person_id = ? and l.deleted_at is null
                order by l.native desc, l.language_code""".formatted(label("lr.labels", locale), label("er.labels", locale)), id));
        p.put("biography", parse(p.get("biography")));
        p.put("researchInterests", parse(p.get("researchInterests")));
        p.put("academicTitle", rows("""
                select t.title_code as code, %s as label, %s as abbr from academic_title_award t
                join ref_item r on r.list_code = 'academic_title' and r.code = t.title_code and r.deleted_at is null
                where t.person_id = ? and t.deleted_at is null order by t.conferred_on desc nulls last, r.sort_order limit 1""".formatted(
                        label("r.labels", locale), label("(r.meta -> 'abbr')", locale)), id)
                .stream().findFirst().orElse(null));
        p.put("affiliations", rows("""
                select u.slug as unit_slug, %s as unit_name, %s as position, a.is_primary
                from affiliation a join org_unit u on u.id = a.unit_id
                left join ref_item r on r.list_code = 'staff_position' and r.code = a.staff_position
                where a.person_id = ? and a.deleted_at is null and (a.end_date is null or a.end_date >= current_date)
                order by a.is_primary desc""".formatted(label("u.name", locale), label("r.labels", locale)), id));
        p.put("identifiers", rows("""
                select i.scheme, i.value, replace(r.meta ->> 'url', '{v}', i.value) as url
                from person_identifier i left join ref_item r on r.list_code = 'identifier_scheme' and r.code = i.scheme
                where i.person_id = ? and i.deleted_at is null and i.scheme <> 'yoksis' order by i.scheme""", id));
        p.put("metrics", rows("""
                select distinct on (source, metric) source, metric, value, computed, coalesce(source_date, observed_at) as as_of
                from metric_observation where person_id = ? order by source, metric, observed_at desc""", id));
        p.put("publicationCount", jdbc.queryForObject("""
                select count(*) from publication_contributor c join publication w on w.id = c.publication_id
                where c.person_id = ? and w.deleted_at is null and w.visibility = 'PUBLIC'""", Long.class, id));
        return p;
    }

    private Map<String, Object> researchArea(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>(row);
        m.put("area", parse(m.get("area")));
        m.put("subArea", parse(m.get("subArea")));
        if (m.get("keywords") instanceof java.sql.Array a) {
            try {
                m.put("keywords", List.of((String[]) a.getArray()));
            } catch (java.sql.SQLException e) {
                m.put("keywords", List.of());
            }
        }
        return m;
    }

    // ---------------------------------------------------------------- publications

    /**
     * A work in a public list. {@code detail} is filled only on request (the profile's publication cards): type code,
     * bibliographic reference, abstract, open access, keywords, SDGs, provider indicators, linked authors, indexes,
     * quartiles, citations per source and identifiers — never anything the work page itself does not show.
     */
    record WorkRow(String publicId, String slug, String title, Integer year, String type, String venue,
                   List<String> authors, String doi, Instant updatedAt, Map<String, Object> detail) {

        WorkRow withDetail(Map<String, Object> d) {
            return new WorkRow(publicId, slug, title, year, type, venue, authors, doi, updatedAt, d);
        }
    }

    Page<WorkRow> publications(String q, Integer yearFrom, Integer yearTo, String type, String researcherSlug,
                               String unitSlug, String locale, int page, int size) {
        return publications(q, yearFrom, yearTo, type, researcherSlug, unitSlug, locale, page, size, false);
    }

    Page<WorkRow> publications(String q, Integer yearFrom, Integer yearTo, String type, String researcherSlug,
                               String unitSlug, String locale, int page, int size, boolean detail) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("w.deleted_at is null and w.visibility = 'PUBLIC'");
        if (q != null && !q.isBlank()) {
            where.append(" and w.search_text like ? escape '\\'");
            args.add("%" + Slugs.likeEscape(Slugs.fold(q.strip())) + "%");
        }
        if (yearFrom != null) {
            where.append(" and w.year >= ?");
            args.add(yearFrom);
        }
        if (yearTo != null) {
            where.append(" and w.year <= ?");
            args.add(yearTo);
        }
        if (type != null) {
            where.append(" and w.publication_type = ?");
            args.add(type);
        }
        if (researcherSlug != null) {
            where.append(" and exists (select 1 from publication_contributor c join person p on p.id = c.person_id where c.publication_id = w.id and p.slug = ? and " + PUBLIC_PERSON + ")");
            args.add(researcherSlug);
        }
        if (unitSlug != null) {
            where.append(" ").append("""
                     and exists (select 1 from publication_contributor c join affiliation a on a.person_id = c.person_id
                       join org_unit uu on uu.id = a.unit_id join org_unit root on root.slug = ? and uu.path <@ root.path
                       where c.publication_id = w.id and a.deleted_at is null)""");
            args.add(unitSlug);
        }
        Long total = jdbc.queryForObject("select count(*) from publication w where " + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<UUID> ids = new ArrayList<>();
        List<WorkRow> rows = jdbc.query("""
                select w.id, w.public_id, %s as title, coalesce(w.title ->> (w.title ->> 'lang'), '') as original_title,
                  w.year, %s as type_label, w.venue_name, w.updated_at,
                  (select string_agg(c.name, '||' order by c.position) from publication_contributor c where c.publication_id = w.id) as authors,
                  (select value from publication_identifier i where i.publication_id = w.id and i.scheme = 'doi' and i.deleted_at is null limit 1) as doi
                from publication w left join ref_item r on r.list_code = 'publication_type' and r.code = w.publication_type
                where %s order by w.year desc nulls last, w.updated_at desc limit ? offset ?""".formatted(
                        workTitle("w.title", locale), label("r.labels", locale), where),
                (rs, i) -> {
                    ids.add(rs.getObject("id", UUID.class));
                    String title = rs.getString("title");
                    String authors = rs.getString("authors");
                    // canonical slug: from the ORIGINAL-language title (same rule as the sitemap), never the UI locale
                    return new WorkRow(rs.getString("public_id"), Slugs.slugify(rs.getString("original_title"), 80), title,
                            (Integer) rs.getObject("year", Integer.class), rs.getString("type_label"),
                            rs.getString("venue_name"), authors == null ? List.of() : List.of(authors.split("\\|\\|")),
                            rs.getString("doi"), rs.getTimestamp("updated_at").toInstant(), null);
                }, pageArgs.toArray());
        if (detail && !rows.isEmpty()) {
            Map<UUID, Map<String, Object>> details = details(ids, locale);
            List<WorkRow> withDetail = new ArrayList<>(rows.size());
            for (int i = 0; i < rows.size(); i++) {
                withDetail.add(rows.get(i).withDetail(details.get(ids.get(i))));
            }
            rows = withDetail;
        }
        return new Page<>(rows, page, size, total == null ? 0 : total);
    }

    /** Card details of a page of works: one query per facet for the whole page (no N+1). */
    private Map<UUID, Map<String, Object>> details(List<UUID> ids, String locale) {
        String any = ids.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",", "{", "}"));
        Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> w : jdbc.queryForList("""
                select w.id, w.publication_type as type_code, w.abstract::text as abstract, w.volume, w.issue, w.pages,
                  w.language, w.url, w.open_access, %s as open_access_label, coalesce((o.meta ->> 'open')::boolean, false) as open,
                  w.keywords, w.sdgs, w.fwci, w.citation_percentile, w.author_count,
                  coalesce(cardinality(w.countries), 0) > 1 as international
                from publication w left join ref_item o on o.list_code = 'open_access_status' and o.code = w.open_access
                where w.id = any(?::uuid[])""".formatted(label("o.labels", locale)), any)) {
            Map<String, Object> d = new LinkedHashMap<>();
            UUID id = (UUID) w.get("id");
            d.put("typeCode", w.get("type_code"));
            d.put("abstract", parse(w.get("abstract")));
            d.put("volume", w.get("volume"));
            d.put("issue", w.get("issue"));
            d.put("pages", w.get("pages"));
            d.put("language", w.get("language"));
            d.put("url", w.get("url"));
            d.put("openAccess", w.get("open_access"));
            d.put("openAccessLabel", w.get("open_access_label"));
            d.put("open", w.get("open"));
            d.put("keywords", arr(w.get("keywords")));
            d.put("sdgs", arr(w.get("sdgs")));
            d.put("fwci", w.get("fwci"));
            d.put("citationPercentile", w.get("citation_percentile"));
            d.put("authorCount", w.get("author_count"));
            d.put("international", w.get("international"));
            for (String facet : List.of("contributors", "indexes", "quartiles", "citations", "identifiers")) {
                d.put(facet, new ArrayList<Map<String, Object>>());
            }
            out.put(id, d);
        }
        facet(out, "contributors", """
                select c.publication_id as work, c.name, c.is_corresponding as corresponding,
                  case when p.id is not null and p.public_profile and p.status = 'ACTIVE' and p.deleted_at is null then p.slug end as researcher_slug
                from publication_contributor c left join person p on p.id = c.person_id
                where c.publication_id = any(?::uuid[]) order by c.publication_id, c.position""", any);
        facet(out, "indexes", """
                select i.publication_id as work, i.index_code as code, %s as label
                from publication_index i left join ref_item r on r.list_code = 'index' and r.code = i.index_code
                where i.publication_id = any(?::uuid[])
                group by i.publication_id, i.index_code, r.labels, r.meta
                order by i.publication_id, coalesce((r.meta ->> 'tier')::int, 99), i.index_code""".formatted(
                        label("r.labels", locale)), any);
        facet(out, "quartiles", """
                select publication_id as work, source, best_quartile as quartile, metric_year
                from publication_quartile where publication_id = any(?::uuid[]) and best_quartile is not null
                order by publication_id, case source when 'JCR' then 0 when 'SJR' then 1 else 2 end, source""", any);
        facet(out, "citations", """
                select publication_id as work, source, citations from publication_source_metric
                where publication_id = any(?::uuid[]) and active and citations is not null
                order by publication_id, citations desc, source""", any);
        facet(out, "identifiers", """
                select publication_id as work, scheme, value from publication_identifier
                where publication_id = any(?::uuid[]) and deleted_at is null and scheme <> 'doi'
                order by publication_id, scheme""", any);
        return out;
    }

    @SuppressWarnings("unchecked")
    private void facet(Map<UUID, Map<String, Object>> out, String key, String sql, String ids) {
        for (Map<String, Object> row : rows(sql, ids)) {
            Map<String, Object> d = out.get((UUID) row.remove("work"));
            if (d != null) {
                ((List<Map<String, Object>>) d.get(key)).add(row);
            }
        }
    }

    /** Everything a work page needs: content, Highwire citation_* data and JSON-LD source fields. */
    Map<String, Object> publication(String publicId, String locale) {
        List<Map<String, Object>> found = rows("""
                select w.id, w.public_id, w.title::text as title, w.abstract::text as abstract, w.year, w.publication_date,
                  w.publication_type, %s as type_label, w.venue_name, w.volume, w.issue, w.pages, w.language, w.url,
                  w.open_access, %s as open_access_label, w.keywords, w.sdgs, w.is_retracted, w.fwci, w.citation_percentile,
                  w.peer_reviewed, w.updated_at, w.created_at
                from publication w
                left join ref_item r on r.list_code = 'publication_type' and r.code = w.publication_type
                left join ref_item o on o.list_code = 'open_access_status' and o.code = w.open_access
                where w.public_id = ? and w.deleted_at is null and w.visibility = 'PUBLIC'""".formatted(
                        label("r.labels", locale), label("o.labels", locale)), publicId);
        if (found.isEmpty()) {
            throw new DomainException.NotFound("Publication", publicId);
        }
        Map<String, Object> w = new LinkedHashMap<>(found.getFirst());
        UUID id = (UUID) w.remove("id");
        w.put("title", parse(w.get("title")));
        w.put("abstract", parse(w.get("abstract")));
        w.put("keywords", arr(w.get("keywords")));
        w.put("sdgs", arr(w.get("sdgs")));
        w.put("authors", rows("""
                select c.position, c.name, c.orcid, c.is_corresponding as corresponding, c.role,
                  case when p.id is not null and p.public_profile and p.status = 'ACTIVE' and p.deleted_at is null then p.slug end as researcher_slug,
                  case when p.id is not null then (select %s from affiliation a join org_unit u on u.id = a.unit_id
                      where a.person_id = p.id and a.deleted_at is null order by a.is_primary desc limit 1) end as institution_unit
                from publication_contributor c left join person p on p.id = c.person_id
                where c.publication_id = ? order by c.position""".formatted(label("u.name", locale)), id));
        w.put("identifiers", rows(
                "select scheme, value from publication_identifier where publication_id = ? and deleted_at is null order by scheme", id));
        w.put("citations", rows("""
                select source, citations, citations_alt, updated_at from publication_source_metric
                where publication_id = ? and active and citations is not null order by source""", id));
        w.put("quartiles", rows("""
                select source, best_quartile, metric_year, proxy_year from publication_quartile where publication_id = ?
                  and best_quartile is not null order by source""", id));
        w.put("indexes", rows("""
                select i.index_code as code, %s as label, bool_or(i.source = 'MAW') as source_verified
                from publication_index i
                left join ref_item r on r.list_code = 'index' and r.code = i.index_code
                where i.publication_id = ? group by i.index_code, r.labels, r.meta
                order by coalesce((r.meta ->> 'tier')::int, 99)""".formatted(label("r.labels", locale)), id));
        w.put("relations", rows("""
                select r.kind, t.public_id as target_public_id, %s as target_title from publication_relation r
                join publication t on t.id = r.to_id where r.from_id = ? and t.deleted_at is null and t.visibility = 'PUBLIC'
                """.formatted(workTitle("t.title", locale)), id));
        return w;
    }

    // ---------------------------------------------------------------- units

    List<Map<String, Object>> units(String locale) {
        return rows("""
                select u.slug, %s as name, u.unit_type, %s as type_label, p.slug as parent_slug,
                  (select count(distinct a.person_id) from affiliation a join org_unit uu on uu.id = a.unit_id
                     join person pp on pp.id = a.person_id
                     where uu.path <@ u.path and a.deleted_at is null and (a.end_date is null or a.end_date >= current_date)
                       and pp.status = 'ACTIVE' and pp.public_profile and pp.deleted_at is null) as researchers
                from org_unit u left join org_unit p on p.id = u.parent_id
                left join ref_item r on r.list_code = 'unit_type' and r.code = u.unit_type
                where u.deleted_at is null and (u.valid_to is null or u.valid_to >= current_date)
                order by nlevel(u.path), u.sort_order, u.slug""".formatted(label("u.name", locale), label("r.labels", locale)));
    }

    Map<String, Object> unit(String slug, String locale) {
        List<Map<String, Object>> found = rows("""
                select u.slug, %s as name, u.unit_type, %s as type_label, u.website, u.email, u.updated_at, u.path::text as path
                from org_unit u left join ref_item r on r.list_code = 'unit_type' and r.code = u.unit_type
                where u.slug = ? and u.deleted_at is null and (u.valid_to is null or u.valid_to >= current_date)""".formatted(
                label("u.name", locale), label("r.labels", locale)), slug);
        if (found.isEmpty()) {
            throw new DomainException.NotFound("Unit", slug);
        }
        Map<String, Object> u = new LinkedHashMap<>(found.getFirst());
        String path = (String) u.remove("path");
        u.put("breadcrumbs", rows("""
                select a.slug, %s as name from org_unit a where cast(? as ltree) <@ a.path and a.deleted_at is null
                order by nlevel(a.path)""".formatted(label("a.name", locale)), path));
        u.put("children", rows("""
                select c.slug, %s as name, c.unit_type from org_unit c join org_unit me on me.slug = ? and c.parent_id = me.id
                where c.deleted_at is null and (c.valid_to is null or c.valid_to >= current_date) order by c.sort_order, c.slug""".formatted(
                label("c.name", locale)), slug));
        return u;
    }

    // ---------------------------------------------------------------- sitemap

    record SitemapEntry(String path, Instant lastModified) {
    }

    List<SitemapEntry> sitemap(String kind, int page, int size) {
        return switch (kind) {
            case "researchers" -> jdbc.query("select slug, updated_at from person p where " + PUBLIC_PERSON
                    + " order by slug limit ? offset ?", (rs, i) -> new SitemapEntry("researchers/" + rs.getString(1),
                    rs.getTimestamp(2).toInstant()), size, (long) page * size);
            case "publications" -> jdbc.query("""
                    select public_id, coalesce(title ->> (title ->> 'lang'), ''), updated_at from publication
                    where deleted_at is null and visibility = 'PUBLIC' order by public_id limit ? offset ?""",
                    (rs, i) -> new SitemapEntry("publications/" + rs.getString(1) + "-" + Slugs.slugify(rs.getString(2), 80),
                            rs.getTimestamp(3).toInstant()), size, (long) page * size);
            case "units" -> jdbc.query("""
                    select slug, updated_at from org_unit where deleted_at is null and (valid_to is null or valid_to >= current_date)
                    order by slug limit ? offset ?""", (rs, i) -> new SitemapEntry("units/" + rs.getString(1),
                    rs.getTimestamp(2).toInstant()), size, (long) page * size);
            default -> throw new DomainException.NotFound("SitemapKind", kind);
        };
    }

    Map<String, Long> sitemapCounts() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("researchers", jdbc.queryForObject("select count(*) from person p where " + PUBLIC_PERSON, Long.class));
        m.put("publications", jdbc.queryForObject(
                "select count(*) from publication where deleted_at is null and visibility = 'PUBLIC'", Long.class));
        m.put("units", jdbc.queryForObject(
                "select count(*) from org_unit where deleted_at is null and (valid_to is null or valid_to >= current_date)", Long.class));
        return m;
    }

    String redirect(String path) {
        return jdbc.queryForList("select to_path from url_redirect where from_path = ?", String.class, path)
                .stream().findFirst().orElse(null);
    }

    // ---------------------------------------------------------------- helpers

    /** queryForList with camelCase keys so the public JSON matches the rest of the API. */
    private List<Map<String, Object>> rows(String sql, Object... args) {
        return Rows.camel(jdbc.queryForList(sql, args));
    }

    static Object parse(Object json) {
        return json == null ? null : Json.read(json.toString(), Object.class);
    }

    @SuppressWarnings("unchecked")
    static List<Object> arr(Object sqlArray) {
        if (sqlArray instanceof List<?> l) {
            return (List<Object>) l;
        }
        try {
            return sqlArray instanceof java.sql.Array a ? List.of((Object[]) a.getArray()) : List.of();
        } catch (java.sql.SQLException e) {
            return List.of();
        }
    }
}
