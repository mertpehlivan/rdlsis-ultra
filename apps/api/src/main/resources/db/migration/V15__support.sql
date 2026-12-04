-- F8 support: tickets from signed-in users and the anonymous contact form (PLAN §5 support, §13 anonymous forms).
-- Anonymous tickets stay invisible to staff until the submitter verifies the address (verified_at).

CREATE TABLE support_ticket (
    id                       uuid PRIMARY KEY,
    version                  bigint       NOT NULL DEFAULT 0,
    created_at               timestamptz  NOT NULL,
    created_by               uuid,
    updated_at               timestamptz  NOT NULL,
    updated_by               uuid,
    deleted_at               timestamptz,
    reference                varchar(16)  NOT NULL UNIQUE,
    channel                  varchar(16)  NOT NULL CHECK (channel IN ('PORTAL', 'CONTACT_FORM')),
    requester_user_id        uuid,
    requester_person_id      uuid,
    requester_email          varchar(320) NOT NULL,
    requester_name           varchar(200),
    locale                   varchar(5)   NOT NULL,
    category_code            varchar(128) NOT NULL,
    subject                  varchar(300) NOT NULL,
    body                     text         NOT NULL,
    status                   varchar(16)  NOT NULL CHECK (status IN ('OPEN', 'IN_PROGRESS', 'WAITING_USER', 'RESOLVED', 'CLOSED')),
    priority                 varchar(8)   NOT NULL CHECK (priority IN ('LOW', 'NORMAL', 'HIGH', 'URGENT')),
    assignee_user_id         uuid,
    sla_due_at               timestamptz  NOT NULL,
    first_response_at        timestamptz,
    resolved_at              timestamptz,
    closed_at                timestamptz,
    verified_at              timestamptz,
    verification_hash        varchar(64),
    verification_expires_at  timestamptz,
    tracking_hash            varchar(64),
    tracking_token_sealed    bytea
);
CREATE INDEX ix_support_ticket_staff ON support_ticket (status, sla_due_at) WHERE verified_at IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX ix_support_ticket_requester ON support_ticket (requester_user_id) WHERE requester_user_id IS NOT NULL;
CREATE UNIQUE INDEX ux_support_ticket_verification ON support_ticket (verification_hash) WHERE verification_hash IS NOT NULL;
CREATE UNIQUE INDEX ux_support_ticket_tracking ON support_ticket (tracking_hash) WHERE tracking_hash IS NOT NULL;

CREATE TABLE support_message (
    id             uuid PRIMARY KEY,
    ticket_id      uuid        NOT NULL REFERENCES support_ticket (id),
    created_at     timestamptz NOT NULL,
    author_user_id uuid,
    author_kind    varchar(12) NOT NULL CHECK (author_kind IN ('REQUESTER', 'STAFF', 'SYSTEM')),
    internal       boolean     NOT NULL DEFAULT false,
    body           text        NOT NULL
);
CREATE INDEX ix_support_message_ticket ON support_message (ticket_id, created_at);

INSERT INTO ref_list (code, name, hierarchical, system_list) VALUES
('support_category', '{"tr":"Destek talebi konusu","en":"Support request category","az":"Dəstək sorğusunun mövzusu"}', false, true);

INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'support_category', 'core:account', 10, '{"tr":"Hesap ve oturum açma","en":"Account and sign-in","az":"Hesab və sistemə giriş"}', '{}'),
(gen_random_uuid(), now(), now(), 'support_category', 'core:profile', 20, '{"tr":"Profil bilgileri","en":"Profile information","az":"Profil məlumatları"}', '{}'),
(gen_random_uuid(), now(), now(), 'support_category', 'core:publications', 30, '{"tr":"Eserler ve veri aktarımı","en":"Publications and data import","az":"Əsərlər və məlumat idxalı"}', '{}'),
(gen_random_uuid(), now(), now(), 'support_category', 'core:data_correction', 40, '{"tr":"Veri düzeltme talebi","en":"Data correction request","az":"Məlumatların düzəldilməsi sorğusu"}', '{}'),
(gen_random_uuid(), now(), now(), 'support_category', 'core:statistics', 50, '{"tr":"İstatistik ve raporlar","en":"Statistics and reports","az":"Statistika və hesabatlar"}', '{}'),
(gen_random_uuid(), now(), now(), 'support_category', 'core:privacy', 60, '{"tr":"Kişisel verilerin korunması (KVKK) başvurusu","en":"Personal data protection request","az":"Şəxsi məlumatların qorunması üzrə müraciət"}', '{}'),
(gen_random_uuid(), now(), now(), 'support_category', 'core:technical', 70, '{"tr":"Teknik sorun","en":"Technical problem","az":"Texniki problem"}', '{}'),
(gen_random_uuid(), now(), now(), 'support_category', 'core:other', 90, '{"tr":"Diğer","en":"Other","az":"Digər"}', '{}');

-- Templates. support.contact_verify deliberately contains NO submitted content (no name, subject or text):
-- the address is not yet proven, so nothing a stranger typed may reach it (no open relay).
INSERT INTO email_template (id, created_at, updated_at, code, locale, subject, body_html, body_text) VALUES
(gen_random_uuid(), now(), now(), 'support.contact_verify', 'tr',
 'İletişim talebinizi doğrulayınız',
 '<p>Sayın ilgili,</p><p>{{institution}} iletişim formu aracılığıyla bu e-posta adresi belirtilerek bir ileti gönderilmiştir. İletinin ilgili birime ulaştırılabilmesi için e-posta adresinizi aşağıdaki bağlantıyla doğrulayınız:</p><p><a href="{{link}}">E-posta adresimi doğrula</a></p><p>Bağlantı {{expires}} tarihine kadar geçerlidir. Bu iletiyi siz göndermediyseniz bu e-postayı dikkate almayınız; ileti kimseye iletilmeyecek ve kısa süre içinde silinecektir.</p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın ilgili,

{{institution}} iletişim formu aracılığıyla bu e-posta adresi belirtilerek bir ileti gönderilmiştir. İletinin ilgili birime ulaştırılabilmesi için e-posta adresinizi aşağıdaki bağlantıyla doğrulayınız:

{{link}}

Bağlantı {{expires}} tarihine kadar geçerlidir. Bu iletiyi siz göndermediyseniz bu e-postayı dikkate almayınız; ileti kimseye iletilmeyecek ve kısa süre içinde silinecektir.

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'support.contact_verify', 'en',
 'Please verify your contact request',
 '<p>Dear Sir or Madam,</p><p>A message giving this e-mail address was submitted through the {{institution}} contact form. To have it forwarded to the responsible office, please verify your e-mail address using the link below:</p><p><a href="{{link}}">Verify my e-mail address</a></p><p>The link is valid until {{expires}}. If you did not send this message, please disregard this e-mail; the message will not be forwarded and will be deleted shortly.</p><p>Kind regards,<br>{{institution}}</p>',
 'Dear Sir or Madam,

A message giving this e-mail address was submitted through the {{institution}} contact form. To have it forwarded to the responsible office, please verify your e-mail address using the link below:

{{link}}

The link is valid until {{expires}}. If you did not send this message, please disregard this e-mail; the message will not be forwarded and will be deleted shortly.

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'support.contact_verify', 'az',
 'Əlaqə sorğunuzu təsdiqləyin',
 '<p>Hörmətli istifadəçi,</p><p>{{institution}} əlaqə forması vasitəsilə bu e-poçt ünvanı göstərilməklə məktub göndərilmişdir. Məktubun aidiyyəti üzrə ötürülməsi üçün e-poçt ünvanınızı aşağıdakı keçid vasitəsilə təsdiqləyin:</p><p><a href="{{link}}">E-poçt ünvanımı təsdiqlə</a></p><p>Keçid {{expires}} tarixinədək etibarlıdır. Bu məktubu Siz göndərməmisinizsə, bu e-poçtu nəzərə almayın; məktub heç kimə ötürülməyəcək və qısa müddətdə silinəcəkdir.</p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli istifadəçi,

{{institution}} əlaqə forması vasitəsilə bu e-poçt ünvanı göstərilməklə məktub göndərilmişdir. Məktubun aidiyyəti üzrə ötürülməsi üçün e-poçt ünvanınızı aşağıdakı keçid vasitəsilə təsdiqləyin:

{{link}}

Keçid {{expires}} tarixinədək etibarlıdır. Bu məktubu Siz göndərməmisinizsə, bu e-poçtu nəzərə almayın; məktub heç kimə ötürülməyəcək və qısa müddətdə silinəcəkdir.

Hörmətlə,
{{institution}}'),

(gen_random_uuid(), now(), now(), 'support.ticket_received', 'tr',
 'Talebiniz alınmıştır ({{reference}})',
 '<p>Sayın {{name}},</p><p>Talebiniz {{reference}} numarasıyla kayda alınmıştır. Talebinizin durumunu izlemek ve ek bilgi iletmek için aşağıdaki bağlantıyı kullanabilirsiniz:</p><p><a href="{{link}}">Talebimi görüntüle</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

Talebiniz {{reference}} numarasıyla kayda alınmıştır. Talebinizin durumunu izlemek ve ek bilgi iletmek için aşağıdaki bağlantıyı kullanabilirsiniz:

{{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'support.ticket_received', 'en',
 'Your request has been received ({{reference}})',
 '<p>Dear {{name}},</p><p>Your request has been registered under reference {{reference}}. You can follow its progress and send further information using the link below:</p><p><a href="{{link}}">View my request</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

Your request has been registered under reference {{reference}}. You can follow its progress and send further information using the link below:

{{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'support.ticket_received', 'az',
 'Sorğunuz qəbul edilmişdir ({{reference}})',
 '<p>Hörmətli {{name}},</p><p>Sorğunuz {{reference}} nömrəsi ilə qeydə alınmışdır. Sorğunun icra vəziyyətini izləmək və əlavə məlumat göndərmək üçün aşağıdakı keçiddən istifadə edə bilərsiniz:</p><p><a href="{{link}}">Sorğuma bax</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

Sorğunuz {{reference}} nömrəsi ilə qeydə alınmışdır. Sorğunun icra vəziyyətini izləmək və əlavə məlumat göndərmək üçün aşağıdakı keçiddən istifadə edə bilərsiniz:

{{link}}

Hörmətlə,
{{institution}}'),

(gen_random_uuid(), now(), now(), 'support.reply', 'tr',
 'Talebiniz yanıtlanmıştır ({{reference}})',
 '<p>Sayın {{name}},</p><p>{{reference}} numaralı talebiniz yanıtlanmıştır:</p><blockquote>{{reply}}</blockquote><p>Yanıtınızı iletmek için: <a href="{{link}}">Talebimi görüntüle</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

{{reference}} numaralı talebiniz yanıtlanmıştır:

{{reply}}

Yanıtınızı iletmek için: {{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'support.reply', 'en',
 'Your request has been answered ({{reference}})',
 '<p>Dear {{name}},</p><p>Your request {{reference}} has been answered:</p><blockquote>{{reply}}</blockquote><p>To respond: <a href="{{link}}">View my request</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

Your request {{reference}} has been answered:

{{reply}}

To respond: {{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'support.reply', 'az',
 'Sorğunuz cavablandırılmışdır ({{reference}})',
 '<p>Hörmətli {{name}},</p><p>{{reference}} nömrəli sorğunuz cavablandırılmışdır:</p><blockquote>{{reply}}</blockquote><p>Cavab yazmaq üçün: <a href="{{link}}">Sorğuma bax</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

{{reference}} nömrəli sorğunuz cavablandırılmışdır:

{{reply}}

Cavab yazmaq üçün: {{link}}

Hörmətlə,
{{institution}}');
