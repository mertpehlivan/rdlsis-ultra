package net.rdlultra.analytics.internal;

/**
 * State-based projection statements (istatistik.md §3.1). Each statement re-reads the current
 * state of a set of aggregates from the domain tables and inserts the fact rows into a target
 * table. The same statements fill the live fact tables, and — during nightly reconciliation —
 * temporary tables that are compared with the live ones.
 *
 * <p>Placeholders: {@code {T}} target table, {@code {R}} record table (for members), {@code {P}} fact-table prefix
 * ({@code f_} live, {@code rc_} reconciliation) for statements that read facts projected before them;
 * every {@code ?} is the id array of the aggregates ({@code '{...}'::uuid[]}).
 */
final class ProjectionSql {

    private ProjectionSql() {
    }

    static final String REMOVED_AT_SOURCE = """
            (p.source <> 'MANUAL'
              AND EXISTS (SELECT 1 FROM publication_source_metric m WHERE m.publication_id = p.id)
              AND NOT EXISTS (SELECT 1 FROM publication_source_metric m WHERE m.publication_id = p.id AND m.active))""";

    static final String RETRACTED = """
            (p.is_retracted OR EXISTS (SELECT 1 FROM publication_relation rr WHERE rr.to_id = p.id AND rr.kind = 'RETRACTION_OF'))""";

    static final String WORK = """
            INSERT INTO {T} (work_id, public_id, year, pub_type, journal_article, language, oa_status, oa_open, retracted,
              removed_at_source, has_internal_author, eligible, venue_key, venue_name, issn, best_index, author_count, fwci,
              citation_percentile, sdgs, e2, address_known, is_public, title, keywords, countries)
            SELECT p.id, p.public_id, p.year, p.publication_type,
              coalesce((pt.meta->>'journalArticle')::boolean, false),
              p.language, p.open_access,
              CASE WHEN p.open_access IS NULL THEN NULL ELSE (oa.meta->>'open')::boolean END,
              x.retracted, x.removed, x.internal, (NOT x.retracted AND NOT x.removed AND x.internal),
              nullif(lower(btrim(regexp_replace(coalesce(p.venue_name, ''), '\\s+', ' ', 'g'))), ''), p.venue_name,
              (SELECT min(i.value) FROM publication_identifier i WHERE i.publication_id = p.id AND i.scheme = 'issn' AND i.deleted_at IS NULL),
              (SELECT pi.index_code FROM publication_index pi
                 LEFT JOIN ref_item r ON r.list_code = 'index' AND r.code = pi.index_code AND r.deleted_at IS NULL
                WHERE pi.publication_id = p.id
                ORDER BY coalesce((r.meta->>'tier')::int, 100 + coalesce(r.sort_order, 899)), pi.index_code LIMIT 1),
              greatest(1, coalesce(p.author_count, 0), (SELECT count(*) FROM publication_contributor c WHERE c.publication_id = p.id)::int),
              p.fwci, p.citation_percentile, p.sdgs,
              (p.institution_address_match IN ('MATCHED', 'CONFIRMED') OR EXISTS (SELECT 1 FROM publication_contributor c
                  WHERE c.publication_id = p.id AND c.institution_match IN ('MATCHED', 'CONFIRMED'))),
              (p.institution_address_match <> 'UNKNOWN' OR EXISTS (SELECT 1 FROM publication_contributor c
                  WHERE c.publication_id = p.id AND (c.institution_match <> 'UNKNOWN' OR nullif(btrim(c.affiliation_text), '') IS NOT NULL))),
              p.visibility = 'PUBLIC',
              left(coalesce(p.title->>(p.title->>'lang'), p.title->>'tr', p.title->>'en', p.title->>'az', p.title->>'und'), 500),
              coalesce((SELECT array_agg(DISTINCT kk.k ORDER BY kk.k) FROM (SELECT left(nullif(lower(btrim(regexp_replace(x, '\\s+', ' ', 'g'))), ''), 200) AS k
                  FROM unnest(p.keywords) AS x) kk WHERE kk.k IS NOT NULL), '{}'),
              (SELECT array_agg(DISTINCT upper(btrim(c)) ORDER BY upper(btrim(c))) FROM unnest(p.countries) AS c WHERE btrim(c) ~ '^[A-Za-z]{2}$')
            FROM publication p
            LEFT JOIN ref_item pt ON pt.list_code = 'publication_type' AND pt.code = p.publication_type AND pt.deleted_at IS NULL
            LEFT JOIN ref_item oa ON oa.list_code = 'open_access_status' AND oa.code = p.open_access AND oa.deleted_at IS NULL
            CROSS JOIN LATERAL (SELECT """ + RETRACTED + " AS retracted, " + REMOVED_AT_SOURCE + """
             AS removed,
              EXISTS (SELECT 1 FROM publication_contributor c WHERE c.publication_id = p.id AND c.person_id IS NOT NULL AND c.confirmed) AS internal) x
            WHERE p.id = ANY(?::uuid[]) AND p.deleted_at IS NULL""";

    /*
     * Title on a reference date (Ş1): dated awards up to the date win; an undated award counts as the oldest
     * award (held since before any dated one); ties (e.g. several undated awards) go to the higher title
     * (lower reference sort order).
     */

    /**
     * One row per (work, internal confirmed author, membership on the reference date). Every row also carries the
     * per-work values the work metrics read (§6.4: the work core reads this one table): the work fact ({@code w_*}),
     * citations per source ({@code c_*}), citations received in [Y, Y+2] and "has a yearly series" for the yearly
     * sources ({@code win3_*}, {@code ys_*}), quartile and proxy flags per quartile source ({@code q_*}, {@code qx_*}:
     * 1 = proxy year, 2 = future proxy). They are read from the work facts of the same projection ({P} = f_ or rc_),
     * which are projected before this statement.
     */
    static final String WORK_AUTHOR = """
            INSERT INTO {T} (work_id, person_id, position, is_first, is_last, is_corresponding, author_share, ref_date, in_period,
              unit_id, hist_unit_id, unit_path, is_primary, fte_share, title_code, staff_position, cur_unit_id, cur_unit_path,
              w_year, w_pub_type, w_journal_article, w_language, w_oa_status, w_oa_open, w_eligible, w_retracted,
              w_removed_at_source, w_has_internal_author, w_venue_key, w_best_index, w_author_count, w_fwci,
              w_citation_percentile, w_sdgs, w_e2, w_address_known, w_is_public, w_keywords, w_countries,
              c_wos, c_wos_all, c_scopus, c_openalex, c_trdizin, c_scholar, win3_wos, win3_openalex, ys_wos, ys_openalex,
              q_sjr, q_jcr, q_scopus_citescore, qx_sjr, qx_jcr, qx_scopus_citescore)
            SELECT c.publication_id, c.person_id, c.position, c.position = 1, c.position = n.n, c.is_corresponding, 1.0 / n.n,
              rd.d, (rd.d IS NOT NULL AND u.unit_id IS NOT NULL), u.unit_id, u.hist_unit_id, ou.path,
              coalesce(u.is_primary, true), coalesce(u.fte_share, 1),
              (SELECT t.title_code FROM academic_title_award t WHERE t.person_id = c.person_id AND t.deleted_at IS NULL
                 AND (t.conferred_on IS NULL OR t.conferred_on <= coalesce(rd.d, current_date))
                 ORDER BY t.conferred_on DESC NULLS LAST, (SELECT r.sort_order FROM ref_item r WHERE r.list_code = 'academic_title' AND r.code = t.title_code AND r.deleted_at IS NULL) NULLS LAST LIMIT 1),
              u.staff_position, cu.unit_id, cou.path,
              w.year, w.pub_type, w.journal_article, w.language, w.oa_status, w.oa_open, w.eligible, w.retracted,
              w.removed_at_source, w.has_internal_author, w.venue_key, w.best_index, w.author_count, w.fwci,
              w.citation_percentile, w.sdgs, w.e2, w.address_known, w.is_public, w.keywords, w.countries,
              ci.wos, ci.wos_all, ci.scopus, ci.openalex, ci.trdizin, ci.scholar,
              cy.win3_wos, cy.win3_openalex, coalesce(cy.ys_wos, false), coalesce(cy.ys_openalex, false),
              qu.q_sjr, qu.q_jcr, qu.q_cs, qu.qx_sjr, qu.qx_jcr, qu.qx_cs
            FROM (SELECT DISTINCT ON (c.publication_id, c.person_id) c.*
                    FROM publication_contributor c
                   WHERE c.publication_id = ANY(?::uuid[]) AND c.person_id IS NOT NULL AND c.confirmed
                   ORDER BY c.publication_id, c.person_id, c.position) c
            JOIN publication p ON p.id = c.publication_id AND p.deleted_at IS NULL
            JOIN {P}work w ON w.work_id = c.publication_id
            LEFT JOIN LATERAL (SELECT max(x.citations) FILTER (WHERE x.source = 'WOS') AS wos,
                max(x.citations) FILTER (WHERE x.source = 'WOS_ALL') AS wos_all,
                max(x.citations) FILTER (WHERE x.source = 'SCOPUS') AS scopus,
                max(x.citations) FILTER (WHERE x.source = 'OPENALEX') AS openalex,
                max(x.citations) FILTER (WHERE x.source = 'TRDIZIN') AS trdizin,
                max(x.citations) FILTER (WHERE x.source = 'SCHOLAR') AS scholar
              FROM {P}work_citation x WHERE x.work_id = c.publication_id) ci ON true
            LEFT JOIN LATERAL (SELECT sum(y.citations) FILTER (WHERE y.source = 'WOS' AND y.year BETWEEN w.year AND w.year + 2) AS win3_wos,
                sum(y.citations) FILTER (WHERE y.source = 'OPENALEX' AND y.year BETWEEN w.year AND w.year + 2) AS win3_openalex,
                bool_or(y.source = 'WOS') AS ys_wos, bool_or(y.source = 'OPENALEX') AS ys_openalex
              FROM {P}work_citation_year y WHERE y.work_id = c.publication_id) cy ON true
            LEFT JOIN LATERAL (SELECT max(q.quartile) FILTER (WHERE q.source = 'SJR') AS q_sjr,
                max(q.quartile) FILTER (WHERE q.source = 'JCR') AS q_jcr,
                max(q.quartile) FILTER (WHERE q.source = 'SCOPUS_CITESCORE') AS q_cs,
                max(q.flags) FILTER (WHERE q.source = 'SJR') AS qx_sjr,
                max(q.flags) FILTER (WHERE q.source = 'JCR') AS qx_jcr,
                max(q.flags) FILTER (WHERE q.source = 'SCOPUS_CITESCORE') AS qx_cs
              FROM (SELECT q0.source, q0.quartile, (CASE WHEN q0.proxy_year THEN 1 ELSE 0 END
                      + CASE WHEN q0.future_proxy THEN 2 ELSE 0 END)::smallint AS flags
                      FROM {P}work_quartile q0 WHERE q0.work_id = c.publication_id) q) qu ON true
            CROSS JOIN LATERAL (SELECT greatest(1, coalesce(p.author_count, 0),
                (SELECT count(*) FROM publication_contributor x WHERE x.publication_id = p.id)::int) AS n) n
            CROSS JOIN LATERAL (SELECT analytics_ref_date(c.person_id, p.year,
                CASE WHEN p.publication_date ~ '^\\d{4}-\\d{2}-\\d{2}$' THEN p.publication_date::date END) AS d) rd
            LEFT JOIN LATERAL analytics_units_on(c.person_id, rd.d) u ON true
            LEFT JOIN org_unit ou ON ou.id = u.unit_id
            LEFT JOIN LATERAL (SELECT z.unit_id FROM analytics_units_on(c.person_id, current_date) z WHERE z.is_primary) cu ON true
            LEFT JOIN org_unit cou ON cou.id = cu.unit_id""";

    /** Citations per source; WOS = Core, WOS_ALL = All Databases. Never summed across sources. */
    static final String WORK_CITATION = """
            INSERT INTO {T} (work_id, source, citations)
            SELECT m.publication_id, m.source, m.citations FROM publication_source_metric m
              JOIN publication p ON p.id = m.publication_id AND p.deleted_at IS NULL
             WHERE m.publication_id = ANY(?::uuid[]) AND m.active AND m.citations IS NOT NULL
            UNION ALL
            SELECT m.publication_id, 'WOS_ALL', m.citations_alt FROM publication_source_metric m
              JOIN publication p ON p.id = m.publication_id AND p.deleted_at IS NULL
             WHERE m.publication_id = ANY(?::uuid[]) AND m.active AND m.source = 'WOS' AND m.citations_alt IS NOT NULL""";

    /** Yearly series only for WOS and OPENALEX; future years are dropped (sanitizer rule). */
    static final String WORK_CITATION_YEAR = """
            INSERT INTO {T} (work_id, source, year, citations)
            SELECT y.publication_id, y.source, y.year, y.citations FROM publication_citation_year y
              JOIN publication_source_metric m ON m.publication_id = y.publication_id AND m.source = y.source AND m.active
              JOIN publication p ON p.id = y.publication_id AND p.deleted_at IS NULL
             WHERE y.publication_id = ANY(?::uuid[]) AND y.source IN ('WOS', 'OPENALEX')
               AND y.year <= extract(year FROM current_date)""";

    static final String WORK_QUARTILE = """
            INSERT INTO {T} (work_id, source, quartile, proxy_year, future_proxy)
            SELECT q.publication_id, q.source,
              CASE WHEN upper(btrim(q.best_quartile)) IN ('Q1', 'Q2', 'Q3', 'Q4') THEN upper(btrim(q.best_quartile))
                   WHEN q.best_quartile IS NULL OR btrim(q.best_quartile) IN ('', '-') THEN 'NONE'
                   ELSE 'UNCLASSIFIED' END,
              q.proxy_year, coalesce(q.metric_year > coalesce(q.pub_year, p.year), false)
            FROM publication_quartile q JOIN publication p ON p.id = q.publication_id AND p.deleted_at IS NULL
            WHERE q.publication_id = ANY(?::uuid[])""";

    static final String WORK_INDEX = """
            INSERT INTO {T} (work_id, index_code, tier, wos_core)
            SELECT DISTINCT pi.publication_id, pi.index_code, coalesce((r.meta->>'tier')::int, 100 + coalesce(r.sort_order, 899)),
                   coalesce((r.meta->>'wosCore')::boolean, false)
            FROM publication_index pi JOIN publication p ON p.id = pi.publication_id AND p.deleted_at IS NULL
            LEFT JOIN ref_item r ON r.list_code = 'index' AND r.code = pi.index_code AND r.deleted_at IS NULL
            WHERE pi.publication_id = ANY(?::uuid[])""";

    /**
     * Person × year snapshot on 31 December (today for the current year): primary membership mapped to
     * today's structure, staff position (academic flag from the reference list), conferred title, S2 fields.
     */
    static final String PERSON_PERIOD = """
            INSERT INTO {T} (person_id, year, ref_date, unit_id, hist_unit_id, unit_path, staff_position, academic, title_code,
              gender, birth_year, age, degree_level, degree_country, foreign_languages, admin_positions)
            SELECT p.id, y.y, rd.d, u.unit_id, u.hist_unit_id, ou.path, u.staff_position,
              coalesce((sp.meta->>'academic')::boolean, false),
              (SELECT t.title_code FROM academic_title_award t WHERE t.person_id = p.id AND t.deleted_at IS NULL
                 AND (t.conferred_on IS NULL OR t.conferred_on <= rd.d)
                 ORDER BY t.conferred_on DESC NULLS LAST, (SELECT r.sort_order FROM ref_item r WHERE r.list_code = 'academic_title' AND r.code = t.title_code AND r.deleted_at IS NULL) NULLS LAST LIMIT 1),
              p.gender, p.birth_year, CASE WHEN p.birth_year IS NOT NULL THEN y.y - p.birth_year END,
              hd.level_code, hd.country_code,
              coalesce((SELECT array_agg(DISTINCT ls.language_code ORDER BY ls.language_code) FROM language_skill ls
                 WHERE ls.person_id = p.id AND ls.deleted_at IS NULL AND NOT ls.native
                   AND (greatest(ls.reading, ls.writing, ls.speaking, ls.listening) >= 'B2' OR ls.exam_code IS NOT NULL)), '{}'),
              coalesce((SELECT array_agg(DISTINCT aa.position_code ORDER BY aa.position_code) FROM admin_appointment aa
                 WHERE aa.person_id = p.id AND aa.deleted_at IS NULL AND aa.start_date <= rd.d
                   AND (aa.end_date IS NULL OR aa.end_date >= rd.d)), '{}')
            FROM person p
            CROSS JOIN LATERAL generate_series(
                (SELECT min(extract(year FROM a.start_date))::int FROM affiliation a WHERE a.person_id = p.id AND a.deleted_at IS NULL),
                extract(year FROM current_date)::int) AS y(y)
            CROSS JOIN LATERAL (SELECT least(make_date(y.y, 12, 31), current_date) AS d) rd
            JOIN LATERAL analytics_units_on(p.id, rd.d) u ON u.is_primary
            LEFT JOIN org_unit ou ON ou.id = u.unit_id
            LEFT JOIN ref_item sp ON sp.list_code = 'staff_position' AND sp.code = u.staff_position AND sp.deleted_at IS NULL
            LEFT JOIN LATERAL (SELECT d.level_code, upper(d.country_code) AS country_code FROM degree d
                LEFT JOIN ref_item dl ON dl.list_code = 'degree_level' AND dl.code = d.level_code AND dl.deleted_at IS NULL
               WHERE d.person_id = p.id AND d.deleted_at IS NULL AND (d.year IS NULL OR d.year <= y.y)
               ORDER BY coalesce(dl.sort_order, 0) DESC, d.year DESC NULLS LAST, d.id LIMIT 1) hd ON true
            WHERE p.id = ANY(?::uuid[]) AND p.deleted_at IS NULL
              AND NOT (p.status = 'LEFT' AND rd.d = current_date)""";

    static final String TERM_DATE = """
            CASE WHEN r.academic_year ~ '^\\d{4}' THEN
              CASE r.semester_code
                WHEN 'core:spring' THEN make_date(substr(r.academic_year, 1, 4)::int + 1, 3, 1)
                WHEN 'core:summer' THEN make_date(substr(r.academic_year, 1, 4)::int + 1, 7, 1)
                ELSE make_date(substr(r.academic_year, 1, 4)::int, 10, 1) END END""";

    static final String RECORD = """
            INSERT INTO {T} (record_id, public_id, core_kind, type_code, group_code, sub_type, status_code, start_date, end_date,
              ongoing, event_date, application_date, registration_date, office_code, scope_code, role_code, country_code,
              programme_code, funder_class, amount, currency, academic_year, ay_start, semester_code, weekly_hours,
              student_count, advisor_main, internal_student, sdgs, is_public, anchor_date, cancelled, eligible, title,
              funder_key, funder_name, grantor_key, grantor_name, awarding_body, partner_countries, partner_count)
            SELECT r.id, r.public_id, r.core_kind, r.record_type_code, rt.group_code, r.sub_type, r.status_code,
              analytics_date(r.period_start, false), analytics_date(r.period_end, true), r.period_ongoing,
              analytics_date(r.event_date, false), analytics_date(r.application_date, false),
              analytics_date(r.registration_date, false),
              r.office_code, r.scope_code, r.role_code, r.country_code, r.programme_code, fp.meta->>'class',
              r.amount, r.currency, r.academic_year,
              CASE WHEN r.academic_year ~ '^\\d{4}' THEN substr(r.academic_year, 1, 4)::int END, r.semester_code,
              CASE WHEN r.core_kind = 'TEACHING' THEN coalesce(r.weekly_theory_hours, 0) + coalesce(r.weekly_practice_hours, 0) END,
              r.student_count,
              CASE WHEN r.core_kind = 'SUPERVISION' THEN coalesce((sr.meta->>'main')::boolean, true) END,
              r.internal_student, r.sdgs, r.visibility = 'PUBLIC',
              coalesce(analytics_date(r.period_start, false), analytics_date(r.event_date, false),
                       analytics_date(r.application_date, false), analytics_date(r.registration_date, false),
                       """ + TERM_DATE + """
            ),
              coalesce(r.status_code = 'core:cancelled', false),
              EXISTS (SELECT 1 FROM record_participant rp WHERE rp.record_id = r.id AND rp.person_id IS NOT NULL AND rp.confirmed),
              left(coalesce(r.title->>(r.title->>'lang'), r.title->>'tr', r.title->>'en', r.title->>'az', r.title->>'und'), 500),
              CASE WHEN r.core_kind = 'PROJECT' THEN coalesce(
                  'ror:' || nullif(regexp_replace(lower(btrim(r.funder_ror)), '^https{0,1}://ror\\.org/', ''), ''),
                  'ror:' || nullif(regexp_replace(lower(btrim(fp.meta->>'ror')), '^https{0,1}://ror\\.org/', ''), ''),
                  'ror:' || nullif(regexp_replace(lower(btrim(fpp.meta->>'ror')), '^https{0,1}://ror\\.org/', ''), ''),
                  'name:' || left(nullif(lower(btrim(regexp_replace(r.funder, '\\s+', ' ', 'g'))), ''), 500),
                  'programme:' || coalesce(fpp.code, r.programme_code)) END,
              CASE WHEN r.core_kind = 'PROJECT' THEN left(nullif(btrim(r.funder), ''), 500) END,
              CASE WHEN r.core_kind = 'AWARD' THEN coalesce('body:' || nullif(btrim(r.extra->>'awarding_body'), ''),
                  'name:' || left(nullif(lower(btrim(regexp_replace(r.grantor, '\\s+', ' ', 'g'))), ''), 500)) END,
              CASE WHEN r.core_kind = 'AWARD' THEN left(nullif(btrim(r.grantor), ''), 500) END,
              nullif(btrim(r.extra->>'awarding_body'), ''),
              coalesce((SELECT array_agg(DISTINCT upper(x->>'country') ORDER BY upper(x->>'country'))
                 FROM jsonb_array_elements(CASE WHEN jsonb_typeof(r.extra->'partners') = 'array' THEN r.extra->'partners'
                                                ELSE '[]'::jsonb END) AS x
                 WHERE x->>'country' ~ '^[A-Za-z]{2}$'), '{}'),
              CASE WHEN jsonb_typeof(r.extra->'partners') = 'array' THEN jsonb_array_length(r.extra->'partners') ELSE 0 END
            FROM cv_record r
            LEFT JOIN record_type rt ON rt.code = r.record_type_code AND rt.deleted_at IS NULL
            LEFT JOIN ref_item fp ON fp.list_code = 'funding_programme' AND fp.code = r.programme_code AND fp.deleted_at IS NULL
            LEFT JOIN ref_item fpp ON fpp.list_code = 'funding_programme' AND fpp.code = fp.parent_code AND fpp.deleted_at IS NULL
            LEFT JOIN ref_item sr ON sr.list_code = 'supervision_role' AND sr.code = r.advisor_role AND sr.deleted_at IS NULL
            WHERE r.id = ANY(?::uuid[]) AND r.deleted_at IS NULL""";

    /** Member's primary unit on the record's anchor date; today's unit when they had none then. */
    static final String RECORD_MEMBER = """
            INSERT INTO {T} (record_id, person_id, role, unit_id, hist_unit_id, unit_path, title_code, cur_unit_id, cur_unit_path)
            SELECT rp.record_id, rp.person_id, rp.role, coalesce(u.unit_id, cu.unit_id), coalesce(u.hist_unit_id, cu.hist_unit_id),
              CASE WHEN u.unit_id IS NOT NULL THEN ou.path ELSE cou.path END,
              (SELECT t.title_code FROM academic_title_award t WHERE t.person_id = rp.person_id AND t.deleted_at IS NULL
                 AND (t.conferred_on IS NULL OR t.conferred_on <= coalesce(fr.anchor_date, current_date))
                 ORDER BY t.conferred_on DESC NULLS LAST, (SELECT r.sort_order FROM ref_item r WHERE r.list_code = 'academic_title' AND r.code = t.title_code AND r.deleted_at IS NULL) NULLS LAST LIMIT 1),
              cu.unit_id, cou.path
            FROM (SELECT DISTINCT ON (x.record_id, x.person_id) x.* FROM record_participant x
                   WHERE x.record_id = ANY(?::uuid[]) AND x.person_id IS NOT NULL AND x.confirmed
                   ORDER BY x.record_id, x.person_id, x.position) rp
            JOIN {R} fr ON fr.record_id = rp.record_id
            LEFT JOIN LATERAL (SELECT z.* FROM analytics_units_on(rp.person_id, fr.anchor_date) z WHERE z.is_primary) u ON true
            LEFT JOIN org_unit ou ON ou.id = u.unit_id
            LEFT JOIN LATERAL (SELECT z.* FROM analytics_units_on(rp.person_id, current_date) z WHERE z.is_primary) cu ON true
            LEFT JOIN org_unit cou ON cou.id = cu.unit_id""";

    private static final String PERSON_WORKS = """
            FROM publication_contributor c JOIN publication p ON p.id = c.publication_id AND p.deleted_at IS NULL
            WHERE c.person_id = pe.id AND c.confirmed""";

    static final String DATA_QUALITY = """
            INSERT INTO {T} (person_id, identifier_schemes, unknown_year_works, pending_inbox, unmatched_works, removed_works,
              retracted_works, last_user_edit_at, academic, active, cur_unit_id, cur_unit_path)
            SELECT pe.id,
              coalesce((SELECT array_agg(DISTINCT i.scheme ORDER BY i.scheme) FROM person_identifier i
                         WHERE i.person_id = pe.id AND i.deleted_at IS NULL), '{}'),
              (SELECT count(DISTINCT p.id) """ + PERSON_WORKS + " AND p.year IS NULL),\n"
            + "  (SELECT count(*) FROM ingestion_candidate ic WHERE ic.person_id = pe.id AND ic.status = 'PENDING'),\n"
            + "  (SELECT count(DISTINCT p.id) " + PERSON_WORKS + " AND p.institution_address_match IN ('UNKNOWN', 'NOT_MATCHED')),\n"
            + "  (SELECT count(DISTINCT p.id) " + PERSON_WORKS + " AND " + REMOVED_AT_SOURCE + "),\n"
            + "  (SELECT count(DISTINCT p.id) " + PERSON_WORKS + " AND " + RETRACTED + "),\n"
            + """
              pe.last_user_edit_at, coalesce((sp.meta->>'academic')::boolean, false),
              (pe.status = 'ACTIVE' AND cu.unit_id IS NOT NULL), cu.unit_id, cou.path
            FROM person pe
            LEFT JOIN LATERAL (SELECT z.* FROM analytics_units_on(pe.id, current_date) z WHERE z.is_primary) cu ON true
            LEFT JOIN org_unit cou ON cou.id = cu.unit_id
            LEFT JOIN ref_item sp ON sp.list_code = 'staff_position' AND sp.code = cu.staff_position AND sp.deleted_at IS NULL
            WHERE pe.id = ANY(?::uuid[]) AND pe.deleted_at IS NULL""";
}
