package net.rdlultra.people.internal;

import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;

import java.util.List;
import java.util.UUID;

/**
 * Which people a signed-in user may see in colleague pickers (name, unit, photo): active people with a public
 * profile, the caller themself, people who share a current unit with the caller, and everyone in the caller's
 * people-management scope (institution-wide managers see everyone). Shared by the lookup and the avatar endpoint
 * so both apply the same rule (security review M7).
 */
final class ColleagueVisibility {

    /** SQL predicate on a {@code person p} (leading space; text blocks drop trailing ones); bind {@link #args} in order. */
    static final String PREDICATE = " " + """
            p.deleted_at is null and p.status = 'ACTIVE'
              and (? or p.public_profile or p.id = ?
                   or exists (select 1 from affiliation x where x.person_id = p.id and x.deleted_at is null
                              and (x.end_date is null or x.end_date >= current_date)
                              and (x.unit_id = any (cast(? as uuid[])) or x.unit_id in (
                                   select y.unit_id from affiliation y where y.person_id = ? and y.deleted_at is null
                                     and (y.end_date is null or y.end_date >= current_date)))))""";

    private ColleagueVisibility() {
    }

    static List<Object> args(PeopleAccess.LookupScope scope) {
        UUID me = CurrentUser.get().map(UltraPrincipal::personId).orElse(null);
        String units = "{" + String.join(",", scope.units().stream().map(UUID::toString).toList()) + "}";
        return java.util.Arrays.asList(scope.all(), me, units, me);
    }
}
