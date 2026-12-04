-- Identity MFA e-mails use the glossary term (packages/i18n/glossary.json, id "twoFactor"):
--   tr "iki aşamalı doğrulama", en "two-factor authentication", az "iki mərhələli autentifikasiya".
-- V20 seeded "iki adımlı doğrulama" / "two-step verification" / "ikiaddımlı təsdiqləmə". The rows are updated in
-- place (also on existing installs; templates edited by an administrator keep their wording apart from the term).
-- Azerbaijani suffixes follow vowel harmony (təsdiqləmə-nin → autentifikasiya-nın), so inflected forms come first.

UPDATE email_template SET
    subject   = replace(replace(subject, 'İki adımlı', 'İki aşamalı'), 'iki adımlı', 'iki aşamalı'),
    body_html = replace(replace(body_html, 'İki adımlı', 'İki aşamalı'), 'iki adımlı', 'iki aşamalı'),
    body_text = replace(replace(body_text, 'İki adımlı', 'İki aşamalı'), 'iki adımlı', 'iki aşamalı'),
    updated_at = now()
WHERE locale = 'tr' AND deleted_at IS NULL
  AND code IN ('identity.mfa_enrolment', 'identity.mfa_enabled', 'identity.mfa_reset')
  AND (subject || body_html || body_text) LIKE '%ki adımlı%';

UPDATE email_template SET
    subject   = replace(replace(subject, 'Two-step verification', 'Two-factor authentication'), 'two-step verification', 'two-factor authentication'),
    body_html = replace(replace(body_html, 'Two-step verification', 'Two-factor authentication'), 'two-step verification', 'two-factor authentication'),
    body_text = replace(replace(body_text, 'Two-step verification', 'Two-factor authentication'), 'two-step verification', 'two-factor authentication'),
    updated_at = now()
WHERE locale = 'en' AND deleted_at IS NULL
  AND code IN ('identity.mfa_enrolment', 'identity.mfa_enabled', 'identity.mfa_reset')
  AND (subject || body_html || body_text) LIKE '%wo-step verification%';

CREATE FUNCTION pg_temp.az_two_factor(s text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
    SELECT replace(replace(replace(replace(replace(replace(replace(s,
        'İkiaddımlı təsdiqləmənin', 'İki mərhələli autentifikasiyanın'),
        'ikiaddımlı təsdiqləmənin', 'iki mərhələli autentifikasiyanın'),
        'İkiaddımlı təsdiqləməniz', 'İki mərhələli autentifikasiyanız'),
        'ikiaddımlı təsdiqləməniz', 'iki mərhələli autentifikasiyanız'),
        'ikiaddımlı təsdiqləməsi', 'iki mərhələli autentifikasiyası'),
        'İkiaddımlı təsdiqləmə', 'İki mərhələli autentifikasiya'),
        'ikiaddımlı təsdiqləmə', 'iki mərhələli autentifikasiya')
$$;

UPDATE email_template SET
    subject   = pg_temp.az_two_factor(subject),
    body_html = pg_temp.az_two_factor(body_html),
    body_text = pg_temp.az_two_factor(body_text),
    updated_at = now()
WHERE locale = 'az' AND deleted_at IS NULL
  AND code IN ('identity.mfa_enrolment', 'identity.mfa_enabled', 'identity.mfa_reset')
  AND (subject || body_html || body_text) LIKE '%kiaddımlı%';
DROP FUNCTION pg_temp.az_two_factor(text);
