package net.rdlultra.communication.internal;

import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Rows;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Audience builder for bulk e-mail: people selected by current membership (unit subtree, staff position),
 * current academic title, role, person status, account and ORCID presence. One recipient per address:
 * the account e-mail when the person has a (non-disabled) account, else the person's e-mail. A read model
 * over the people/identity/access tables (plain SQL, like the other read models), so communication does
 * not depend on those modules' Java APIs.
 */
@Service
class AudienceService {

    /** Audience definition; every list is OR within itself, the criteria are AND-ed. Null/empty = no restriction. */
    record Audience(List<UUID> unitIds, List<String> staffPositions, List<String> academicTitles, List<String> roles,
                    List<String> personStatuses, Boolean hasAccount, Boolean hasOrcid) {

        List<String> statuses() {
            return personStatuses == null || personStatuses.isEmpty() ? List.of("ACTIVE") : personStatuses;
        }
    }

    record Recipient(UUID personId, UUID userId, String email, String locale, String givenName, String familyName) {
    }

    private static final Set<String> STATUSES = Set.of("ACTIVE", "LEFT");

    private final JdbcTemplate jdbc;

    AudienceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private record Query(String sql, List<Object> args) {
    }

    /** SELECT person_id, user_id, email, locale, given_name, family_name — one row per lower(email). */
    private Query build(Audience a, String defaultLocale) {
        for (String s : a.statuses()) {
            if (!STATUSES.contains(s)) {
                throw new DomainException.Invalid("invalid_person_status", s);
            }
        }
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("p.deleted_at is null and p.status = any(?::text[])");
        args.add(array(a.statuses()));
        where.append(" and coalesce(u.email, p.email) is not null");
        boolean units = notEmpty(a.unitIds());
        boolean positions = notEmpty(a.staffPositions());
        if (units || positions) {
            where.append(" ").append("""
                     and exists (select 1 from affiliation af join org_unit ou on ou.id = af.unit_id
                       where af.person_id = p.id and af.deleted_at is null and af.start_date <= current_date
                         and (af.end_date is null or af.end_date >= current_date)""");
            if (units) {
                where.append(" and ou.path <@ array(select r.path from org_unit r where r.id = any(?::uuid[]) and r.deleted_at is null)");
                args.add(uuids(a.unitIds()));
            }
            if (positions) {
                where.append(" and af.staff_position = any(?::text[])");
                args.add(array(a.staffPositions()));
            }
            where.append(")");
        }
        if (notEmpty(a.academicTitles())) {
            where.append(" ").append("""
                     and (select t.title_code from academic_title_award t
                          left join ref_item tr on tr.list_code = 'academic_title' and tr.code = t.title_code and tr.deleted_at is null
                          where t.person_id = p.id and t.deleted_at is null
                          order by t.conferred_on desc nulls last, tr.sort_order nulls last limit 1) = any(?::text[])""");
            args.add(array(a.academicTitles()));
        }
        if (notEmpty(a.roles())) {
            where.append(" ").append("""
                     and u.id is not null and exists (select 1 from role_assignment ra where ra.user_id = u.id
                       and ra.deleted_at is null and ra.role_code = any(?::text[]) and ra.valid_from <= current_date
                       and (ra.valid_to is null or ra.valid_to >= current_date))""");
            args.add(array(a.roles()));
        }
        if (a.hasAccount() != null) {
            where.append(a.hasAccount() ? " and u.id is not null" : " and u.id is null");
        }
        if (a.hasOrcid() != null) {
            where.append(a.hasOrcid() ? " and" : " and not").append(" ").append("""
                     exists (select 1 from person_identifier pi where pi.person_id = p.id
                       and pi.deleted_at is null and pi.scheme = 'orcid')""");
        }
        String sql = """
                select distinct on (lower(coalesce(u.email, p.email))) p.id as person_id, u.id as user_id,
                  coalesce(u.email, p.email) as email, coalesce(u.locale, ?) as locale, p.given_name, p.family_name
                from person p
                left join user_account u on u.person_id = p.id and u.deleted_at is null and u.status <> 'DISABLED'
                where %s
                order by lower(coalesce(u.email, p.email)), u.id nulls last""".formatted(where);
        List<Object> all = new ArrayList<>();
        all.add(defaultLocale);
        all.addAll(args);
        return new Query(sql, all);
    }

    long count(Audience a, String defaultLocale) {
        Query q = build(a, defaultLocale);
        Long n = jdbc.queryForObject("select count(*) from (" + q.sql() + ") x", Long.class, q.args().toArray());
        return n == null ? 0 : n;
    }

    List<Map<String, Object>> sample(Audience a, String defaultLocale, int limit) {
        Query q = build(a, defaultLocale);
        List<Object> args = new ArrayList<>(q.args());
        args.add(limit);
        return Rows.camel(jdbc.queryForList("select x.person_id, x.email, x.locale, x.given_name || ' ' || x.family_name as name, "
                + "x.user_id is not null as has_account from (" + q.sql() + ") x order by x.family_name, x.given_name limit ?",
                args.toArray()));
    }

    /** Snapshot of the audience as PENDING recipients of a campaign; returns the number of recipients. */
    int materialize(UUID campaignId, Audience a, String defaultLocale, Instant now) {
        Query q = build(a, defaultLocale);
        List<Object> args = new ArrayList<>();
        args.add(campaignId);
        args.add(Timestamp.from(now));
        args.addAll(q.args());
        return jdbc.update("""
                insert into email_campaign_recipient (id, campaign_id, person_id, user_id, email, locale, given_name, family_name,
                  status, created_at)
                select gen_random_uuid(), ?, x.person_id, x.user_id, lower(x.email), x.locale, x.given_name, x.family_name,
                  'PENDING', ? from (""" + q.sql() + ") x on conflict do nothing", args.toArray());
    }

    private static boolean notEmpty(Collection<?> c) {
        return c != null && !c.isEmpty();
    }

    private static String array(Collection<String> values) {
        return values.stream().map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static String uuids(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }
}
