-- Accepted schema change requests from the rdl-sis migration (docs/spec/goc.md §7, Ş1–Ş8; Ş9 rejected).

-- Ş1: a conferred title may have an unknown date (rdl-sis kept titles as free text without dates).
-- Ordering rule everywhere: an undated award counts as the OLDEST award of the person (dated awards win;
-- among undated awards the higher title, i.e. lower ref sort order, wins).
ALTER TABLE academic_title_award ALTER COLUMN conferred_on DROP NOT NULL;

-- Ş2: the membership start date is an estimate (e.g. the rdl-sis account creation date).
ALTER TABLE affiliation ADD COLUMN start_date_estimated boolean NOT NULL DEFAULT false;

-- Ş7: a doctorate known only from the title may lack the awarding institution.
ALTER TABLE degree ALTER COLUMN institution_name DROP NOT NULL;

-- Ş4: contact details; shown on the public profile only when contact_public.
ALTER TABLE person
    ADD COLUMN phone          varchar(50),
    ADD COLUMN office         varchar(200),
    ADD COLUMN website        varchar(500),
    ADD COLUMN contact_public boolean NOT NULL DEFAULT false;

-- Ş6: rejection memory for works without DOI/UT/EID: folded title key "<fold(title) alnum only>|<year>".
ALTER TABLE rejected_match ADD COLUMN title_key varchar(600);
CREATE INDEX ix_rejected_title_key ON rejected_match (person_id, title_key) WHERE title_key IS NOT NULL;

-- Ş3: employment history outside the institution (CV data; owner-editable). Month precision.
CREATE TABLE employment_history (
    id             uuid PRIMARY KEY,
    version        bigint       NOT NULL DEFAULT 0,
    created_at     timestamptz  NOT NULL,
    created_by     uuid,
    updated_at     timestamptz  NOT NULL,
    updated_by     uuid,
    deleted_at     timestamptz,
    person_id      uuid         NOT NULL REFERENCES person (id),
    employer_name  varchar(300) NOT NULL,
    employer_ror   varchar(64),
    country_code   char(2),
    position_title varchar(300),
    sector_code    varchar(128),
    start_year     smallint CHECK (start_year BETWEEN 1900 AND 2200),
    start_month    smallint CHECK (start_month BETWEEN 1 AND 12),
    end_year       smallint CHECK (end_year BETWEEN 1900 AND 2200),
    end_month      smallint CHECK (end_month BETWEEN 1 AND 12),
    CHECK (start_month IS NULL OR start_year IS NOT NULL),
    CHECK (end_month IS NULL OR end_year IS NOT NULL),
    CHECK (end_year IS NULL OR start_year IS NULL
           OR (end_year * 100 + coalesce(end_month, 12)) >= (start_year * 100 + coalesce(start_month, 1)))
);
CREATE INDEX ix_employment_person ON employment_history (person_id) WHERE deleted_at IS NULL;

-- Ş5: language proficiency (CEFR self-assessment per skill) and optional exam result.
CREATE TABLE language_skill (
    id             uuid PRIMARY KEY,
    version        bigint       NOT NULL DEFAULT 0,
    created_at     timestamptz  NOT NULL,
    created_by     uuid,
    updated_at     timestamptz  NOT NULL,
    updated_by     uuid,
    deleted_at     timestamptz,
    person_id      uuid         NOT NULL REFERENCES person (id),
    language_code  varchar(16)  NOT NULL,
    native         boolean      NOT NULL DEFAULT false,
    reading        varchar(2) CHECK (reading IN ('A1', 'A2', 'B1', 'B2', 'C1', 'C2')),
    writing        varchar(2) CHECK (writing IN ('A1', 'A2', 'B1', 'B2', 'C1', 'C2')),
    speaking       varchar(2) CHECK (speaking IN ('A1', 'A2', 'B1', 'B2', 'C1', 'C2')),
    listening      varchar(2) CHECK (listening IN ('A1', 'A2', 'B1', 'B2', 'C1', 'C2')),
    exam_code      varchar(128),
    exam_score     varchar(32),
    exam_date      date
);
CREATE INDEX ix_language_skill_person ON language_skill (person_id) WHERE deleted_at IS NULL;

-- Reference lists ------------------------------------------------------------------------------
INSERT INTO ref_list (code, name, hierarchical, system_list) VALUES
('employment_sector', '{"tr":"Çalışılan sektör","en":"Employment sector","az":"İş sektoru"}', false, true),
('language_exam', '{"tr":"Yabancı dil sınavı","en":"Language proficiency test","az":"Xarici dil imtahanı"}', false, true);

INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, region, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:higher_education', 10, NULL, '{"tr":"Yükseköğretim kurumu","en":"Higher education institution","az":"Ali təhsil müəssisəsi"}', '{"academic":true}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:research_institute', 20, NULL, '{"tr":"Araştırma kurumu","en":"Research institute","az":"Elmi-tədqiqat müəssisəsi"}', '{"academic":true}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:public_sector', 30, NULL, '{"tr":"Kamu sektörü","en":"Public sector","az":"Dövlət sektoru"}', '{}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:private_sector', 40, NULL, '{"tr":"Özel sektör","en":"Private sector","az":"Özəl sektor"}', '{}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:healthcare', 50, NULL, '{"tr":"Sağlık kuruluşu","en":"Healthcare institution","az":"Səhiyyə müəssisəsi"}', '{}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:non_profit', 60, NULL, '{"tr":"Kâr amacı gütmeyen kuruluş","en":"Non-profit organisation","az":"Qeyri-kommersiya təşkilatı"}', '{}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:international_organisation', 70, NULL, '{"tr":"Uluslararası kuruluş","en":"International organisation","az":"Beynəlxalq təşkilat"}', '{}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:self_employed', 80, NULL, '{"tr":"Serbest çalışma","en":"Self-employed","az":"Fərdi fəaliyyət"}', '{}'),
(gen_random_uuid(), now(), now(), 'employment_sector', 'core:other', 90, NULL, '{"tr":"Diğer","en":"Other","az":"Digər"}', '{}'),

-- Exams keep their official names (abbreviations are the established terms in every language).
(gen_random_uuid(), now(), now(), 'language_exam', 'tr:yds', 10, 'TR', '{"tr":"YDS (Yabancı Dil Bilgisi Seviye Tespit Sınavı)","en":"YDS (Foreign Language Proficiency Exam, Türkiye)","az":"YDS (Xarici dil bilik səviyyəsinin müəyyənləşdirilməsi imtahanı, Türkiyə)"}', '{"scoreMax":100}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'tr:e_yds', 11, 'TR', '{"tr":"e-YDS (Elektronik Yabancı Dil Sınavı)","en":"e-YDS (Electronic Foreign Language Exam, Türkiye)","az":"e-YDS (Elektron xarici dil imtahanı, Türkiyə)"}', '{"scoreMax":100}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'tr:yokdil', 12, 'TR', '{"tr":"YÖKDİL (Yükseköğretim Kurumları Yabancı Dil Sınavı)","en":"YÖKDİL (Higher Education Foreign Language Exam, Türkiye)","az":"YÖKDİL (Ali təhsil müəssisələri üzrə xarici dil imtahanı, Türkiyə)"}', '{"scoreMax":100}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:toefl_ibt', 20, NULL, '{"tr":"TOEFL iBT","en":"TOEFL iBT","az":"TOEFL iBT"}', '{"scoreMax":120,"language":"en"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:ielts_academic', 21, NULL, '{"tr":"IELTS Academic","en":"IELTS Academic","az":"IELTS Academic"}', '{"scoreMax":9,"language":"en"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:pte_academic', 22, NULL, '{"tr":"PTE Academic","en":"PTE Academic","az":"PTE Academic"}', '{"scoreMax":90,"language":"en"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:cambridge_english', 23, NULL, '{"tr":"Cambridge English (C1 Advanced / C2 Proficiency)","en":"Cambridge English (C1 Advanced / C2 Proficiency)","az":"Cambridge English (C1 Advanced / C2 Proficiency)"}', '{"language":"en"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:delf_dalf', 30, NULL, '{"tr":"DELF / DALF","en":"DELF / DALF","az":"DELF / DALF"}', '{"language":"fr"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:goethe_zertifikat', 31, NULL, '{"tr":"Goethe-Zertifikat","en":"Goethe-Zertifikat","az":"Goethe-Zertifikat"}', '{"language":"de"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:testdaf', 32, NULL, '{"tr":"TestDaF","en":"TestDaF","az":"TestDaF"}', '{"language":"de"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:dele', 33, NULL, '{"tr":"DELE","en":"DELE","az":"DELE"}', '{"language":"es"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:torfl', 34, NULL, '{"tr":"TORFL (ТРКИ)","en":"TORFL (ТРКИ)","az":"TORFL (ТРКИ)"}', '{"language":"ru"}'),
(gen_random_uuid(), now(), now(), 'language_exam', 'core:other', 90, NULL, '{"tr":"Diğer sınav","en":"Other test","az":"Digər imtahan"}', '{}'),

-- Ş8: Turkish staff positions without an exact Azerbaijani counterpart keep the original term (+ note),
-- the convention already used for tr:assistant_professor.
(gen_random_uuid(), now(), now(), 'staff_position', 'tr:instructor_okutman', 45, 'TR', '{"tr":"Okutman","en":"Instructor (Okutman)","az":"Okutman (Türkiyə)"}', '{"academic":true,"group":"lecturer","crosswalkNote":"AZ: tam karşılığı yoktur; en yakın görev müəllim (xarici dil müəllimi)"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'tr:specialist', 85, 'TR', '{"tr":"Uzman","en":"Specialist","az":"Uzman (Türkiyə)"}', '{"academic":false,"group":"specialist","crosswalkNote":"AZ: 2547 sayılı Kanun md. 33 kadrosu; en yakın görev mütəxəssis"}');
