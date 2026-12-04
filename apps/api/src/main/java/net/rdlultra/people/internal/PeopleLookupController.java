package net.rdlultra.people.internal;

import net.rdlultra.shared.text.Slugs;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Colleague picker for any signed-in user (co-author / participant selection in CV forms). Returns name, slug and
 * primary unit name — no e-mail, no sensitive attributes. Security review M7: only active people who have a public
 * profile, share a current unit with the caller, or lie in the caller's people-management scope (institution-wide
 * managers see everyone); LIKE wildcards in the query are escaped.
 */
@RestController
class PeopleLookupController {

    private final JdbcTemplate jdbc;
    private final PeopleAccess peopleAccess;

    PeopleLookupController(JdbcTemplate jdbc, PeopleAccess peopleAccess) {
        this.jdbc = jdbc;
        this.peopleAccess = peopleAccess;
    }

    record PersonOption(UUID id, String displayName, String slug, UUID unitId, String unitName) {
    }

    @GetMapping("/api/v1/people/lookup")
    List<PersonOption> lookup(@RequestParam String q, @RequestParam(defaultValue = "tr") String locale,
                              @RequestParam(defaultValue = "20") int limit) {
        String folded = Slugs.fold(q.strip());
        if (folded.length() < 2) {
            return List.of();
        }
        String loc = locale.matches("tr|en|az") ? locale : "tr";
        PeopleAccess.LookupScope scope = peopleAccess.lookupScope();
        java.util.UUID me = net.rdlultra.shared.security.CurrentUser.get()
                .map(net.rdlultra.shared.security.UltraPrincipal::personId).orElse(null);
        String units = "{" + String.join(",", scope.units().stream().map(java.util.UUID::toString).toList()) + "}";
        return jdbc.query("""
                select p.id, p.given_name || ' ' || p.family_name as name, p.slug, a.unit_id,
                       coalesce(u.name ->> ?, u.name ->> 'tr', u.name ->> 'en') as unit_name
                from person p
                left join lateral (select unit_id from affiliation af where af.person_id = p.id and af.deleted_at is null
                                   and (af.end_date is null or af.end_date >= current_date)
                                   order by af.is_primary desc, af.start_date limit 1) a on true
                left join org_unit u on u.id = a.unit_id
                where p.deleted_at is null and p.status = 'ACTIVE' and p.search_text like ? escape '\\'
                  and (? or p.public_profile or p.id = ?
                       or exists (select 1 from affiliation x where x.person_id = p.id and x.deleted_at is null
                                  and (x.end_date is null or x.end_date >= current_date)
                                  and (x.unit_id = any (cast(? as uuid[])) or x.unit_id in (
                                       select y.unit_id from affiliation y where y.person_id = ? and y.deleted_at is null
                                         and (y.end_date is null or y.end_date >= current_date)))))
                order by p.family_name, p.given_name limit ?""",
                (rs, i) -> new PersonOption((UUID) rs.getObject("id"), rs.getString("name"), rs.getString("slug"),
                        (UUID) rs.getObject("unit_id"), rs.getString("unit_name")),
                loc, "%" + net.rdlultra.shared.text.Slugs.likeEscape(folded) + "%", scope.all(), me, units, me,
                Math.min(Math.max(limit, 1), 50));
    }
}
