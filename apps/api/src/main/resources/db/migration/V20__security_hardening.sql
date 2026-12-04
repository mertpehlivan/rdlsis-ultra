-- Security review 2026-11-05 (docs/analiz/guvenlik-incelemesi-2026-11-05.md): API fixes.

-- M4: sessions authenticated before this instant are rejected (disable, password reset/change, MFA reset, erasure).
-- L2: last accepted TOTP time step (a code is accepted once).
ALTER TABLE user_account
    ADD COLUMN sessions_valid_from timestamptz,
    ADD COLUMN mfa_last_step       bigint;

-- M5: one-time MFA enrolment tokens (e-mailed, admin-issued or handed out by the installation setup).
ALTER TABLE user_token DROP CONSTRAINT IF EXISTS user_token_purpose_check;
ALTER TABLE user_token ADD CONSTRAINT user_token_purpose_check
    CHECK (purpose IN ('INVITATION', 'PASSWORD_RESET', 'MFA_ENROLMENT'));

-- H1: request to join a shared record (author / participant slot) when the claim cannot be matched automatically.
CREATE TABLE record_join_request (
    id                uuid PRIMARY KEY,
    created_at        timestamptz  NOT NULL,
    record_kind       varchar(16)  NOT NULL CHECK (record_kind IN ('PUBLICATION', 'CV_RECORD')),
    record_id         uuid         NOT NULL,
    person_id         uuid         NOT NULL REFERENCES person (id),
    position          int,
    status            varchar(16)  NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    requested_by_user uuid,
    decided_by_user   uuid,
    decided_at        timestamptz
);
CREATE UNIQUE INDEX ux_join_request_pending ON record_join_request (record_kind, record_id, person_id)
    WHERE status = 'PENDING';
CREATE INDEX ix_join_request_record ON record_join_request (record_kind, record_id, status);

-- M7: privacy defaults. New people get the institution default (installation default: no public profile, opt-in);
-- existing people keep their current public_profile value. Section-level visibility on the public profile:
-- employment history and language skills (exam scores) are hidden unless the person publishes them.
ALTER TABLE person ALTER COLUMN public_profile SET DEFAULT false;
ALTER TABLE person
    ADD COLUMN employment_public     boolean NOT NULL DEFAULT false,
    ADD COLUMN languages_public      boolean NOT NULL DEFAULT false,
    ADD COLUMN research_areas_public boolean NOT NULL DEFAULT true;
ALTER TABLE institution_settings ADD COLUMN public_profile_default boolean NOT NULL DEFAULT false;

-- U1: folded default-locale name of a unit; the partial unique index (parent_id, name_key) over active units is
-- created at startup by OrganizationService once existing duplicates are resolved (a migration must not fail on
-- existing data; duplicates are reported in the log and in the rdlultra_org_duplicate_units gauge).
ALTER TABLE org_unit ADD COLUMN name_key varchar(400);

-- E-mail templates (tr / en / az) --------------------------------------------------------------------------------
INSERT INTO email_template (id, created_at, updated_at, code, locale, subject, body_html, body_text) VALUES
(gen_random_uuid(), now(), now(), 'identity.mfa_enrolment', 'tr',
 'İki adımlı doğrulama kayıt bağlantısı',
 '<p>Sayın {{name}},</p><p>Hesabınız için iki adımlı doğrulama (doğrulayıcı uygulama) kaydı talep edildi. Kaydı tamamlamak için aşağıdaki bağlantıyı kullanınız:</p><p><a href="{{link}}">Doğrulayıcıyı kaydet</a></p><p>Bağlantı {{expires}} tarihine kadar geçerlidir. Bu talebi siz yapmadıysanız parolanızı hemen değiştiriniz ve sistem yöneticisine bildiriniz.</p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

Hesabınız için iki adımlı doğrulama (doğrulayıcı uygulama) kaydı talep edildi. Kaydı tamamlamak için aşağıdaki bağlantıyı kullanınız:

{{link}}

Bağlantı {{expires}} tarihine kadar geçerlidir. Bu talebi siz yapmadıysanız parolanızı hemen değiştiriniz ve sistem yöneticisine bildiriniz.

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_enrolment', 'en',
 'Two-step verification enrolment link',
 '<p>Dear {{name}},</p><p>Enrolment of two-step verification (authenticator app) was requested for your account. Please use the link below to complete it:</p><p><a href="{{link}}">Enrol my authenticator</a></p><p>The link is valid until {{expires}}. If you did not make this request, change your password immediately and inform the system administrator.</p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

Enrolment of two-step verification (authenticator app) was requested for your account. Please use the link below to complete it:

{{link}}

The link is valid until {{expires}}. If you did not make this request, change your password immediately and inform the system administrator.

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_enrolment', 'az',
 'İkiaddımlı təsdiqləmənin qeydiyyat keçidi',
 '<p>Hörmətli {{name}},</p><p>Hesabınız üçün ikiaddımlı təsdiqləmənin (autentifikator tətbiqi) qeydiyyatı tələb olunub. Qeydiyyatı tamamlamaq üçün aşağıdakı keçiddən istifadə edin:</p><p><a href="{{link}}">Autentifikatoru qeydiyyatdan keçir</a></p><p>Keçid {{expires}} tarixinədək etibarlıdır. Bu tələbi Siz etməmisinizsə, şifrənizi dərhal dəyişin və sistem inzibatçısına məlumat verin.</p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

Hesabınız üçün ikiaddımlı təsdiqləmənin (autentifikator tətbiqi) qeydiyyatı tələb olunub. Qeydiyyatı tamamlamaq üçün aşağıdakı keçiddən istifadə edin:

{{link}}

Keçid {{expires}} tarixinədək etibarlıdır. Bu tələbi Siz etməmisinizsə, şifrənizi dərhal dəyişin və sistem inzibatçısına məlumat verin.

Hörmətlə,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_enabled', 'tr',
 'İki adımlı doğrulama etkinleştirildi',
 '<p>Sayın {{name}},</p><p>Hesabınızda iki adımlı doğrulama {{expires}} itibarıyla etkinleştirildi. Bu işlemi siz yapmadıysanız hemen sistem yöneticisine bildiriniz.</p><p><a href="{{link}}">Hesap güvenliği</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

Hesabınızda iki adımlı doğrulama {{expires}} itibarıyla etkinleştirildi. Bu işlemi siz yapmadıysanız hemen sistem yöneticisine bildiriniz.

{{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_enabled', 'en',
 'Two-step verification enabled',
 '<p>Dear {{name}},</p><p>Two-step verification was enabled on your account as of {{expires}}. If you did not do this, inform the system administrator immediately.</p><p><a href="{{link}}">Account security</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

Two-step verification was enabled on your account as of {{expires}}. If you did not do this, inform the system administrator immediately.

{{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_enabled', 'az',
 'İkiaddımlı təsdiqləmə aktivləşdirildi',
 '<p>Hörmətli {{name}},</p><p>Hesabınızda ikiaddımlı təsdiqləmə {{expires}} tarixindən aktivləşdirildi. Bunu Siz etməmisinizsə, dərhal sistem inzibatçısına məlumat verin.</p><p><a href="{{link}}">Hesabın təhlükəsizliyi</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

Hesabınızda ikiaddımlı təsdiqləmə {{expires}} tarixindən aktivləşdirildi. Bunu Siz etməmisinizsə, dərhal sistem inzibatçısına məlumat verin.

{{link}}

Hörmətlə,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_reset', 'tr',
 'İki adımlı doğrulamanız sıfırlandı',
 '<p>Sayın {{name}},</p><p>Hesabınızın iki adımlı doğrulaması bir yönetici tarafından {{expires}} itibarıyla sıfırlandı ve tüm oturumlarınız kapatıldı. Bir sonraki girişte doğrulayıcınızı yeniden kaydetmeniz gerekecektir. Bu işlemden haberiniz yoksa hemen sistem yöneticisine başvurunuz.</p><p><a href="{{link}}">Hesap güvenliği</a></p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

Hesabınızın iki adımlı doğrulaması bir yönetici tarafından {{expires}} itibarıyla sıfırlandı ve tüm oturumlarınız kapatıldı. Bir sonraki girişte doğrulayıcınızı yeniden kaydetmeniz gerekecektir. Bu işlemden haberiniz yoksa hemen sistem yöneticisine başvurunuz.

{{link}}

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_reset', 'en',
 'Your two-step verification was reset',
 '<p>Dear {{name}},</p><p>An administrator reset the two-step verification of your account as of {{expires}} and all your sessions were closed. You will need to enrol your authenticator again at your next sign-in. If you were not aware of this, contact the system administrator immediately.</p><p><a href="{{link}}">Account security</a></p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

An administrator reset the two-step verification of your account as of {{expires}} and all your sessions were closed. You will need to enrol your authenticator again at your next sign-in. If you were not aware of this, contact the system administrator immediately.

{{link}}

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.mfa_reset', 'az',
 'İkiaddımlı təsdiqləməniz sıfırlandı',
 '<p>Hörmətli {{name}},</p><p>Hesabınızın ikiaddımlı təsdiqləməsi {{expires}} tarixindən inzibatçı tərəfindən sıfırlandı və bütün sessiyalarınız bağlandı. Növbəti girişdə autentifikatorunuzu yenidən qeydiyyatdan keçirməlisiniz. Bundan xəbəriniz yoxdursa, dərhal sistem inzibatçısına müraciət edin.</p><p><a href="{{link}}">Hesabın təhlükəsizliyi</a></p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

Hesabınızın ikiaddımlı təsdiqləməsi {{expires}} tarixindən inzibatçı tərəfindən sıfırlandı və bütün sessiyalarınız bağlandı. Növbəti girişdə autentifikatorunuzu yenidən qeydiyyatdan keçirməlisiniz. Bundan xəbəriniz yoxdursa, dərhal sistem inzibatçısına müraciət edin.

{{link}}

Hörmətlə,
{{institution}}');

-- L13: OAI-PMH may announce a deleted/withdrawn work only when it was public at some point. The flag is kept by a
-- trigger so every write path (forms, MAW ingest, migration tool) maintains it. Existing deleted works whose last
-- visibility is not PUBLIC stay unexposed (unknown history = never public).
ALTER TABLE publication ADD COLUMN oai_exposed boolean NOT NULL DEFAULT false;
UPDATE publication SET oai_exposed = true WHERE visibility = 'PUBLIC';
CREATE FUNCTION publication_oai_exposed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.visibility = 'PUBLIC' AND NEW.deleted_at IS NULL THEN
        NEW.oai_exposed := true;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER trg_publication_oai_exposed BEFORE INSERT OR UPDATE OF visibility, deleted_at ON publication
    FOR EACH ROW EXECUTE FUNCTION publication_oai_exposed();
