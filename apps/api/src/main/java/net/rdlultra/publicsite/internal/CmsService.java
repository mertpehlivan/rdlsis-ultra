package net.rdlultra.publicsite.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.text.Slugs;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Editable public-site content (about page, home blocks, FAQ, announcements) and URL redirects.
 * Bodies are Markdown per locale; the portal renders them without raw HTML (no stored XSS).
 */
@Service
class CmsService {

    static final Set<String> KINDS = Set.of("PAGE", "HOME_BLOCK", "FAQ", "ANNOUNCEMENT");
    static final Set<String> REASONS = Set.of("SLUG_CHANGE", "MERGE", "LEGACY_RDLSIS", "MANUAL");

    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final Clock clock;

    CmsService(JdbcTemplate jdbc, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    record PageView(UUID id, long version, String slug, String kind, LocalizedText title, LocalizedText body,
                    int sortOrder, boolean published, Instant publishFrom, Instant publishTo, Instant updatedAt) {
    }

    record PageInput(String slug, String kind, LocalizedText title, LocalizedText body, Integer sortOrder,
                     Boolean published, Instant publishFrom, Instant publishTo, Long version) {
    }

    private static final RowMapper<PageView> PAGE = (rs, i) -> new PageView(
            (UUID) rs.getObject("id"), rs.getLong("version"), rs.getString("slug"), rs.getString("kind"),
            Json.read(rs.getString("title"), LocalizedText.class), Json.read(rs.getString("body"), LocalizedText.class),
            rs.getInt("sort_order"), rs.getBoolean("published"), instant(rs.getTimestamp("publish_from")),
            instant(rs.getTimestamp("publish_to")), instant(rs.getTimestamp("updated_at")));

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static final String LIVE = """
            deleted_at is null and published and (publish_from is null or publish_from <= now())
              and (publish_to is null or publish_to > now())""";

    List<PageView> published(String kind) {
        if (kind != null && !KINDS.contains(kind)) {
            throw new DomainException.Invalid("unknown_kind", kind);
        }
        return kind == null
                ? jdbc.query("select * from cms_page where " + LIVE + " order by kind, sort_order, slug", PAGE)
                : jdbc.query("select * from cms_page where kind = ? and " + LIVE + " order by sort_order, slug", PAGE, kind);
    }

    PageView publishedPage(String slug) {
        return jdbc.query("select * from cms_page where kind = 'PAGE' and slug = ? and " + LIVE, PAGE, slug)
                .stream().findFirst().orElseThrow(() -> new DomainException.NotFound("Page", slug));
    }

    List<PageView> all() {
        return jdbc.query("select * from cms_page where deleted_at is null order by kind, sort_order, slug", PAGE);
    }

    PageView byId(UUID id) {
        return jdbc.query("select * from cms_page where id = ? and deleted_at is null", PAGE, id)
                .stream().findFirst().orElseThrow(() -> new DomainException.NotFound("Page", id));
    }

    private static void validate(PageInput in) {
        if (in.kind() == null || !KINDS.contains(in.kind())) {
            throw new DomainException.Invalid("unknown_kind", String.valueOf(in.kind()));
        }
        if (in.title() == null || in.title().isEmpty()) {
            throw new DomainException.Invalid("title_required", "title");
        }
        if (in.publishFrom() != null && in.publishTo() != null && !in.publishTo().isAfter(in.publishFrom())) {
            throw new DomainException.Invalid("invalid_window", "publishTo");
        }
    }

    private static String slugOf(PageInput in) {
        String s = Slugs.slugify(in.slug() != null && !in.slug().isBlank() ? in.slug()
                : in.title().resolve("tr"), 120);
        if (s.isEmpty()) {
            throw new DomainException.Invalid("slug_required", "slug");
        }
        return s;
    }

    @Transactional
    PageView create(PageInput in) {
        validate(in);
        UUID id = Ids.newId();
        Instant now = clock.instant();
        UUID by = CurrentUser.id().orElse(null);
        try {
            jdbc.update("""
                    insert into cms_page (id, created_at, created_by, updated_at, updated_by, slug, kind, title, body,
                      sort_order, published, publish_from, publish_to)
                    values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?)""",
                    id, Timestamp.from(now), by, Timestamp.from(now), by, slugOf(in), in.kind(), Json.write(in.title()),
                    Json.write(in.body() == null ? LocalizedText.of(null, null, null) : in.body()),
                    in.sortOrder() == null ? 0 : in.sortOrder(), Boolean.TRUE.equals(in.published()),
                    ts(in.publishFrom()), ts(in.publishTo()));
        } catch (DuplicateKeyException e) {
            throw new DomainException.Conflict("slug_taken", "slug");
        }
        audit.record(AuditEntry.of("cms.page.create", "CmsPage", id));
        return byId(id);
    }

    @Transactional
    PageView update(UUID id, PageInput in) {
        validate(in);
        PageView current = byId(id);
        if (in.version() != null && in.version() != current.version()) {
            throw new DomainException.Conflict("stale_version", "version");
        }
        String newSlug = slugOf(in);
        try {
            jdbc.update("""
                    update cms_page set version = version + 1, updated_at = ?, updated_by = ?, slug = ?, kind = ?,
                      title = ?::jsonb, body = ?::jsonb, sort_order = ?, published = ?, publish_from = ?, publish_to = ?
                    where id = ?""",
                    Timestamp.from(clock.instant()), CurrentUser.id().orElse(null), newSlug, in.kind(),
                    Json.write(in.title()), Json.write(in.body() == null ? LocalizedText.of(null, null, null) : in.body()),
                    in.sortOrder() == null ? current.sortOrder() : in.sortOrder(),
                    in.published() == null ? current.published() : in.published(),
                    ts(in.publishFrom()), ts(in.publishTo()), id);
        } catch (DuplicateKeyException e) {
            throw new DomainException.Conflict("slug_taken", "slug");
        }
        if ("PAGE".equals(current.kind()) && !current.slug().equals(newSlug)) {
            addRedirect("/pages/" + current.slug(), "/pages/" + newSlug, "SLUG_CHANGE");
        }
        audit.record(AuditEntry.of("cms.page.update", "CmsPage", id)
                .withChanges(Map.of("slug", List.of(current.slug(), newSlug))));
        return byId(id);
    }

    @Transactional
    void delete(UUID id) {
        byId(id);
        jdbc.update("update cms_page set deleted_at = ?, version = version + 1 where id = ?", Timestamp.from(clock.instant()), id);
        audit.record(AuditEntry.of("cms.page.delete", "CmsPage", id));
    }

    // ---------------------------------------------------------------- redirects

    record Redirect(UUID id, String fromPath, String toPath, String reason, Instant createdAt) {
    }

    private static final RowMapper<Redirect> REDIRECT = (rs, i) -> new Redirect((UUID) rs.getObject("id"),
            rs.getString("from_path"), rs.getString("to_path"), rs.getString("reason"), instant(rs.getTimestamp("created_at")));

    List<Redirect> redirects(String q) {
        return q == null || q.isBlank()
                ? jdbc.query("select * from url_redirect order by created_at desc limit 500", REDIRECT)
                : jdbc.query("select * from url_redirect where from_path ilike ? or to_path ilike ? order by created_at desc limit 500",
                REDIRECT, "%" + q.strip() + "%", "%" + q.strip() + "%");
    }

    static String normalisePath(String p) {
        if (p == null || p.isBlank() || !p.startsWith("/") || p.startsWith("//") || p.contains("://")) {
            throw new DomainException.Invalid("invalid_path", String.valueOf(p));
        }
        String s = p.strip();
        return s.length() > 1 && s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    /**
     * Upserts a redirect. Chains are collapsed (A→B, B→C becomes A→C, B→C) so crawlers never see
     * multi-hop redirects; a loop is rejected.
     */
    @Transactional
    Redirect addRedirect(String from, String to, String reason) {
        String f = normalisePath(from);
        String t = normalisePath(to);
        if (!REASONS.contains(reason)) {
            throw new DomainException.Invalid("unknown_reason", reason);
        }
        String finalTarget = jdbc.queryForList("select to_path from url_redirect where from_path = ?", String.class, t)
                .stream().findFirst().orElse(t);
        if (f.equals(finalTarget)) {
            throw new DomainException.Conflict("redirect_loop", "toPath");
        }
        jdbc.update("update url_redirect set to_path = ? where to_path = ?", finalTarget, f);
        jdbc.update("""
                insert into url_redirect (id, from_path, to_path, reason, created_at) values (?, ?, ?, ?, ?)
                on conflict (from_path) do update set to_path = excluded.to_path, reason = excluded.reason""",
                Ids.newId(), f, finalTarget, reason, Timestamp.from(clock.instant()));
        audit.record(AuditEntry.of("publicsite.redirect.upsert", "UrlRedirect", f)
                .withChanges(Map.of("to", finalTarget, "reason", reason)));
        return jdbc.query("select * from url_redirect where from_path = ?", REDIRECT, f).getFirst();
    }

    @Transactional
    void deleteRedirect(UUID id) {
        if (jdbc.update("delete from url_redirect where id = ?", id) == 0) {
            throw new DomainException.NotFound("UrlRedirect", id);
        }
        audit.record(AuditEntry.of("publicsite.redirect.delete", "UrlRedirect", id));
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
