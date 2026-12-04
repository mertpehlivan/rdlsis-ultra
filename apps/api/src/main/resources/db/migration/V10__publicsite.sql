-- F5 public site: redirects for changed/legacy URLs (A16) and editable CMS content.

CREATE TABLE url_redirect (
    id          uuid PRIMARY KEY,
    from_path   varchar(500) NOT NULL UNIQUE,
    to_path     varchar(500) NOT NULL,
    reason      varchar(32)  NOT NULL CHECK (reason IN ('SLUG_CHANGE', 'MERGE', 'LEGACY_RDLSIS', 'MANUAL')),
    created_at  timestamptz  NOT NULL
);

CREATE TABLE cms_page (
    id          uuid PRIMARY KEY,
    version     bigint       NOT NULL DEFAULT 0,
    created_at  timestamptz  NOT NULL,
    created_by  uuid,
    updated_at  timestamptz  NOT NULL,
    updated_by  uuid,
    deleted_at  timestamptz,
    slug        varchar(120) NOT NULL,
    kind        varchar(16)  NOT NULL CHECK (kind IN ('PAGE', 'HOME_BLOCK', 'FAQ', 'ANNOUNCEMENT')),
    title       jsonb        NOT NULL,
    body        jsonb        NOT NULL,
    sort_order  int          NOT NULL DEFAULT 0,
    published   boolean      NOT NULL DEFAULT false,
    publish_from timestamptz,
    publish_to   timestamptz
);
CREATE UNIQUE INDEX ux_cms_page_slug ON cms_page (kind, slug) WHERE deleted_at IS NULL;

-- public listing of works by year
CREATE INDEX ix_publication_public ON publication (visibility, year) WHERE deleted_at IS NULL;

-- COAR resource types for OAI-PMH oai_openaire / JSON-LD (editable per item in reference admin).
UPDATE ref_item SET meta = meta || jsonb_build_object('coar', v.coar)
FROM (VALUES ('core:article', 'c_6501'), ('core:review', 'c_dcae04bc'), ('core:conference_paper', 'c_5794'),
             ('core:book', 'c_2f33'), ('core:book_chapter', 'c_3248'), ('core:edited_book', 'c_2f33'),
             ('core:editorial', 'c_b239'), ('core:letter', 'c_545b'), ('core:dataset', 'c_ddb1'),
             ('core:preprint', 'c_816b'), ('core:thesis', 'c_46ec'), ('core:report', 'c_93fc'),
             ('core:poster', 'c_6670'), ('core:software', 'c_5ce6'), ('core:other', 'c_1843')) AS v(code, coar)
WHERE ref_item.list_code = 'publication_type' AND ref_item.code = v.code;
