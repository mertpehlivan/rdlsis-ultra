package net.rdlultra.publicsite.internal;

import net.rdlultra.organization.UnitEvents;
import net.rdlultra.people.PeopleEvents;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** Keeps old public URLs alive (301) when a slug changes or units merge — PLAN A16, SEO. */
@Component
class RedirectRecorder {

    private final CmsService cms;
    private final JdbcTemplate jdbc;

    RedirectRecorder(CmsService cms, JdbcTemplate jdbc) {
        this.cms = cms;
        this.jdbc = jdbc;
    }

    @ApplicationModuleListener
    void on(PeopleEvents.PersonSlugChanged e) {
        cms.addRedirect("/researchers/" + e.oldSlug(), "/researchers/" + e.newSlug(), "SLUG_CHANGE");
    }

    /**
     * M6: an erased person's old public URLs must not keep pointing at (or revealing) the former slug. Deletes the
     * redirects ending at the last profile path (identified by its SHA-256 only) and every redirect chained to them.
     */
    @ApplicationModuleListener
    void on(PeopleEvents.PersonErased e) {
        if (e.profilePathHash() == null) {
            return;
        }
        jdbc.update("""
                with recursive chain as (
                  select id, from_path from url_redirect
                  where encode(sha256(convert_to(to_path, 'UTF8')), 'hex') = ?
                     or encode(sha256(convert_to(from_path, 'UTF8')), 'hex') = ?
                  union
                  select u.id, u.from_path from url_redirect u join chain c on u.to_path = c.from_path)
                delete from url_redirect where id in (select id from chain)""", e.profilePathHash(), e.profilePathHash());
    }

    @ApplicationModuleListener
    void on(UnitEvents.UnitSlugChanged e) {
        cms.addRedirect("/units/" + e.oldSlug(), "/units/" + e.newSlug(), "SLUG_CHANGE");
    }

    @ApplicationModuleListener
    void on(UnitEvents.UnitsMerged e) {
        String from = jdbc.queryForObject("select slug from org_unit where id = ?", String.class, e.sourceId());
        String to = jdbc.queryForObject("select slug from org_unit where id = ?", String.class, e.targetId());
        cms.addRedirect("/units/" + from, "/units/" + to, "MERGE");
    }
}
