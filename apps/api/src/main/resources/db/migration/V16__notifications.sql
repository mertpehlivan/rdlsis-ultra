-- F8 in-app notification centre, per-user preferences and periodic digests
-- (PLAN §5 communication; docs/spec/istatistik-roller-panolar.md §6).

CREATE TABLE notification (
    id          uuid PRIMARY KEY,
    user_id     uuid         NOT NULL REFERENCES user_account (id),
    type        varchar(64)  NOT NULL,
    payload     jsonb        NOT NULL DEFAULT '{}'::jsonb,
    link        varchar(500),
    dedupe_key  varchar(200),
    in_app      boolean      NOT NULL DEFAULT true,  -- false: e-mail-only delivery record (keeps ONCE semantics)
    created_at  timestamptz  NOT NULL,
    read_at     timestamptz,
    emailed_at  timestamptz
);
CREATE INDEX ix_notification_user ON notification (user_id, created_at DESC);
CREATE INDEX ix_notification_unread ON notification (user_id) WHERE read_at IS NULL AND in_app;
CREATE INDEX ix_notification_dedupe ON notification (user_id, type, dedupe_key) WHERE dedupe_key IS NOT NULL;

CREATE TABLE notification_preference (
    user_id              uuid PRIMARY KEY REFERENCES user_account (id),
    types                jsonb       NOT NULL DEFAULT '{}'::jsonb, -- {"TYPE": {"inApp": bool, "email": bool}}
    digest               varchar(8)  NOT NULL DEFAULT 'WEEKLY' CHECK (digest IN ('DAILY', 'WEEKLY', 'OFF')),
    stats_digest         varchar(8)  NOT NULL DEFAULT 'MONTHLY' CHECK (stats_digest IN ('MONTHLY', 'OFF')),
    last_digest_at       timestamptz,
    last_stats_digest_at timestamptz,
    updated_at           timestamptz NOT NULL
);

INSERT INTO email_template (id, created_at, updated_at, code, locale, subject, body_html, body_text) VALUES
(gen_random_uuid(), now(), now(), 'notification.event', 'tr',
 '{{title}}',
 '<p>Sayın {{name}},</p><p>{{title}}</p><p><a href="{{link}}">Ayrıntıları görüntüle</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

{{title}}

{{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'notification.event', 'en',
 '{{title}}',
 '<p>Dear {{name}},</p><p>{{title}}</p><p><a href="{{link}}">View details</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

{{title}}

{{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'notification.event', 'az',
 '{{title}}',
 '<p>Hörmətli {{name}},</p><p>{{title}}</p><p><a href="{{link}}">Ətraflı bax</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

{{title}}

{{link}}

Hörmətlə,
{{institution}}'),

(gen_random_uuid(), now(), now(), 'notification.digest', 'tr',
 '{{institution}}: okunmamış bildirimleriniz ({{count}})',
 '<p>Sayın {{name}},</p><p>Araştırma Bilgi Sistemi''nde okunmamış {{count}} bildiriminiz bulunmaktadır:</p><p>{{items}}</p><p><a href="{{link}}">Bildirim merkezine git</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

Araştırma Bilgi Sistemi''nde okunmamış {{count}} bildiriminiz bulunmaktadır:

{{items}}

{{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'notification.digest', 'en',
 '{{institution}}: your unread notifications ({{count}})',
 '<p>Dear {{name}},</p><p>You have {{count}} unread notifications in the Research Information System:</p><p>{{items}}</p><p><a href="{{link}}">Open the notification centre</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

You have {{count}} unread notifications in the Research Information System:

{{items}}

{{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'notification.digest', 'az',
 '{{institution}}: oxunmamış bildirişləriniz ({{count}})',
 '<p>Hörmətli {{name}},</p><p>Tədqiqat İnformasiya Sistemində {{count}} oxunmamış bildirişiniz var:</p><p>{{items}}</p><p><a href="{{link}}">Bildiriş mərkəzinə keç</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

Tədqiqat İnformasiya Sistemində {{count}} oxunmamış bildirişiniz var:

{{items}}

{{link}}

Hörmətlə,
{{institution}}'),

(gen_random_uuid(), now(), now(), 'notification.stats_digest', 'tr',
 '{{institution}} araştırma göstergeleri bülteni: {{scope}}',
 '<p>Sayın {{name}},</p><p>{{scope}} için {{period}} dönemine ait temel göstergeler aşağıdadır (yetki kapsamınızdaki veriler):</p><p>{{items}}</p><p><a href="{{link}}">Panolara git</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

{{scope}} için {{period}} dönemine ait temel göstergeler aşağıdadır (yetki kapsamınızdaki veriler):

{{items}}

{{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'notification.stats_digest', 'en',
 '{{institution}} research indicators bulletin: {{scope}}',
 '<p>Dear {{name}},</p><p>Key indicators for {{scope}}, {{period}} (data within your access scope):</p><p>{{items}}</p><p><a href="{{link}}">Open the dashboards</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

Key indicators for {{scope}}, {{period}} (data within your access scope):

{{items}}

{{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'notification.stats_digest', 'az',
 '{{institution}} tədqiqat göstəriciləri bülleteni: {{scope}}',
 '<p>Hörmətli {{name}},</p><p>{{scope}} üzrə {{period}} dövrü üçün əsas göstəricilər (səlahiyyət əhatənizdəki məlumatlar):</p><p>{{items}}</p><p><a href="{{link}}">İdarə panellərinə keç</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

{{scope}} üzrə {{period}} dövrü üçün əsas göstəricilər (səlahiyyət əhatənizdəki məlumatlar):

{{items}}

{{link}}

Hörmətlə,
{{institution}}');
