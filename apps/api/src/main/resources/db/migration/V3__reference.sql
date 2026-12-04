-- Reference data: admin-editable code lists with tr/en/az labels (PLAN §6, rdl-sis audit F6/F7).
-- Data stores CODES, never labels. Codes are namespaced: core:… (shipped) or inst:… (institution-defined).

CREATE TABLE ref_list (
    code        varchar(64) PRIMARY KEY,
    version     bigint      NOT NULL DEFAULT 0,
    name        jsonb       NOT NULL,
    description jsonb,
    hierarchical boolean    NOT NULL DEFAULT false,
    system_list boolean     NOT NULL DEFAULT false,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ref_item (
    id          uuid PRIMARY KEY,
    version     bigint       NOT NULL DEFAULT 0,
    created_at  timestamptz  NOT NULL,
    created_by  uuid,
    updated_at  timestamptz  NOT NULL,
    updated_by  uuid,
    deleted_at  timestamptz,
    list_code   varchar(64)  NOT NULL REFERENCES ref_list (code),
    code        varchar(128) NOT NULL,
    parent_code varchar(128),
    sort_order  int          NOT NULL DEFAULT 0,
    active      boolean      NOT NULL DEFAULT true,
    region      varchar(8),
    labels      jsonb        NOT NULL,
    meta        jsonb        NOT NULL DEFAULT '{}'::jsonb
);
CREATE UNIQUE INDEX ux_ref_item_code ON ref_item (list_code, code) WHERE deleted_at IS NULL;
CREATE INDEX ix_ref_item_list ON ref_item (list_code, sort_order) WHERE deleted_at IS NULL;

-- Lists ---------------------------------------------------------------------------------------
INSERT INTO ref_list (code, name, hierarchical, system_list) VALUES
('unit_type',      '{"tr":"Birim türü","en":"Unit type","az":"Struktur bölmənin növü"}', false, true),
('academic_title', '{"tr":"Akademik unvan","en":"Academic title","az":"Elmi ad"}', false, true),
('staff_position', '{"tr":"Kadro / görev unvanı","en":"Staff position","az":"Vəzifə"}', false, true),
('admin_position', '{"tr":"İdari görev","en":"Administrative appointment","az":"İnzibati vəzifə"}', false, true),
('degree_level',   '{"tr":"Öğrenim düzeyi","en":"Degree level","az":"Təhsil səviyyəsi"}', false, true),
('identifier_scheme', '{"tr":"Araştırmacı kimlik türü","en":"Researcher identifier scheme","az":"Tədqiqatçı identifikatorunun növü"}', false, true);

-- Unit types ----------------------------------------------------------------------------------
INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'unit_type', 'core:rectorate', 10, '{"tr":"Rektörlük","en":"Rectorate","az":"Rektorluq"}', '{"root":true}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:faculty', 20, '{"tr":"Fakülte","en":"Faculty","az":"Fakültə"}', '{"academic":true,"headRole":"BIRIM_YONETICISI"}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:graduate_school', 30, '{"tr":"Enstitü","en":"Graduate School","az":"İnstitut"}', '{"academic":true,"headRole":"BIRIM_YONETICISI"}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:school', 40, '{"tr":"Yüksekokul","en":"School","az":"Ali məktəb"}', '{"academic":true,"headRole":"BIRIM_YONETICISI"}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:vocational_school', 50, '{"tr":"Meslek Yüksekokulu","en":"Vocational School","az":"Peşə məktəbi"}', '{"academic":true,"headRole":"BIRIM_YONETICISI"}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:department', 60, '{"tr":"Bölüm","en":"Department","az":"Kafedra"}', '{"academic":true,"headRole":"BOLUM_BASKANI"}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:division', 70, '{"tr":"Anabilim Dalı","en":"Division (Türkiye)","az":"Anabilim Dalı (Türkiyə)"}', '{"academic":true,"headRole":"ABD_BASKANI"}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:programme', 80, '{"tr":"Program","en":"Programme","az":"Proqram"}', '{"academic":true}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:research_centre', 90, '{"tr":"Araştırma ve Uygulama Merkezi","en":"Research Centre","az":"Tədqiqat mərkəzi"}', '{"headRole":"MERKEZ_MUDURU"}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:coordinatorship', 100, '{"tr":"Koordinatörlük","en":"Coordinatorship","az":"Koordinatorluq"}', '{}'),
(gen_random_uuid(), now(), now(), 'unit_type', 'core:administrative_unit', 110, '{"tr":"İdari Birim","en":"Administrative Unit","az":"İnzibati bölmə"}', '{}');

-- Academic titles (conferred titles; TR = ÜAK/YÖK, AZ = AAK). Separate systems, linked by crosswalk notes.
INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, region, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'academic_title', 'core:professor', 10, NULL, '{"tr":"Profesör","en":"Professor","az":"Professor"}', '{"abbr":{"tr":"Prof. Dr.","en":"Prof.","az":"Prof."}}'),
(gen_random_uuid(), now(), now(), 'academic_title', 'core:associate_professor', 20, NULL, '{"tr":"Doçent","en":"Associate Professor","az":"Dosent"}', '{"abbr":{"tr":"Doç. Dr.","en":"Assoc. Prof.","az":"Dos."}}');

-- Staff positions (kadro / vəzifə). academic=true positions count in academic headcount (istatistik.md §2.8).
INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, region, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'staff_position', 'core:professor', 10, NULL, '{"tr":"Profesör","en":"Professor","az":"Professor"}', '{"academic":true,"group":"faculty_member"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'core:associate_professor', 20, NULL, '{"tr":"Doçent","en":"Associate Professor","az":"Dosent"}', '{"academic":true,"group":"faculty_member"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'tr:assistant_professor', 30, 'TR', '{"tr":"Doktor Öğretim Üyesi","en":"Assistant Professor (Türkiye)","az":"Doktor Öğretim Üyesi (Türkiyə)"}', '{"academic":true,"group":"faculty_member","crosswalkNote":"AZ: tam karşılığı yoktur; en yakın görev baş müəllim"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'az:senior_lecturer', 35, 'AZ', '{"tr":"Baş müəllim (Azerbaycan)","en":"Senior Lecturer (Azerbaijan)","az":"Baş müəllim"}', '{"academic":true,"group":"faculty_member"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'core:lecturer', 40, NULL, '{"tr":"Öğretim Görevlisi","en":"Lecturer","az":"Müəllim"}', '{"academic":true,"group":"lecturer"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'core:research_assistant', 50, NULL, '{"tr":"Araştırma Görevlisi","en":"Research Assistant","az":"Assistent"}', '{"academic":true,"group":"research_assistant"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'az:leading_researcher', 60, 'AZ', '{"tr":"Aparıcı elmi işçi (Azerbaycan)","en":"Leading Researcher (Azerbaijan)","az":"Aparıcı elmi işçi"}', '{"academic":true,"group":"researcher"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'az:senior_researcher', 61, 'AZ', '{"tr":"Böyük elmi işçi (Azerbaycan)","en":"Senior Researcher (Azerbaijan)","az":"Böyük elmi işçi"}', '{"academic":true,"group":"researcher"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'az:researcher', 62, 'AZ', '{"tr":"Elmi işçi (Azerbaycan)","en":"Researcher (Azerbaijan)","az":"Elmi işçi"}', '{"academic":true,"group":"researcher"}'),
(gen_random_uuid(), now(), now(), 'staff_position', 'core:administrative_staff', 90, NULL, '{"tr":"İdari Personel","en":"Administrative Staff","az":"İnzibati heyət"}', '{"academic":false,"group":"administrative"}');

-- Administrative appointments → derived permissions (K20). meta.role = role code; meta.unitTypes = where allowed.
INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, region, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'admin_position', 'core:rector', 10, NULL, '{"tr":"Rektör","en":"Rector","az":"Rektor"}', '{"role":"REKTOR","unitTypes":["core:rectorate"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:vice_rector', 20, NULL, '{"tr":"Rektör Yardımcısı","en":"Vice-Rector","az":"Prorektor"}', '{"role":"REKTOR_YRD","unitTypes":["core:rectorate"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:dean', 30, NULL, '{"tr":"Dekan","en":"Dean","az":"Dekan"}', '{"role":"BIRIM_YONETICISI","unitTypes":["core:faculty"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:director', 40, NULL, '{"tr":"Müdür","en":"Director","az":"Direktor"}', '{"role":"BIRIM_YONETICISI","unitTypes":["core:graduate_school","core:school","core:vocational_school"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:vice_dean', 50, NULL, '{"tr":"Dekan Yardımcısı","en":"Vice-Dean","az":"Dekan müavini"}', '{"role":"BIRIM_YONETICI_YRD","unitTypes":["core:faculty"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:deputy_director', 60, NULL, '{"tr":"Müdür Yardımcısı","en":"Deputy Director","az":"Direktor müavini"}', '{"role":"BIRIM_YONETICI_YRD","unitTypes":["core:graduate_school","core:school","core:vocational_school"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:head_of_department', 70, NULL, '{"tr":"Bölüm Başkanı","en":"Head of Department","az":"Kafedra müdiri"}', '{"role":"BOLUM_BASKANI","unitTypes":["core:department"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:head_of_division', 80, 'TR', '{"tr":"Anabilim Dalı Başkanı","en":"Head of Division (Türkiye)","az":"Anabilim Dalı Başkanı (Türkiyə)"}', '{"role":"ABD_BASKANI","unitTypes":["core:division"]}'),
(gen_random_uuid(), now(), now(), 'admin_position', 'core:centre_director', 90, NULL, '{"tr":"Merkez Müdürü","en":"Centre Director","az":"Mərkəzin müdiri"}', '{"role":"MERKEZ_MUDURU","unitTypes":["core:research_centre"]}');

-- Degree levels ---------------------------------------------------------------------------------
INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, region, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'degree_level', 'core:associate', 10, NULL, '{"tr":"Ön Lisans","en":"Associate Degree","az":"Subbakalavr"}', '{}'),
(gen_random_uuid(), now(), now(), 'degree_level', 'core:bachelor', 20, NULL, '{"tr":"Lisans","en":"Bachelor''s Degree","az":"Bakalavr"}', '{}'),
(gen_random_uuid(), now(), now(), 'degree_level', 'core:master', 30, NULL, '{"tr":"Yüksek Lisans","en":"Master''s Degree","az":"Magistr"}', '{}'),
(gen_random_uuid(), now(), now(), 'degree_level', 'core:doctorate', 40, NULL, '{"tr":"Doktora","en":"Doctorate (PhD)","az":"Fəlsəfə doktoru"}', '{"doctoral":true}'),
(gen_random_uuid(), now(), now(), 'degree_level', 'core:medical_specialty', 45, 'TR', '{"tr":"Tıpta Uzmanlık","en":"Medical Specialty","az":"Tıpta Uzmanlık (Türkiyə)"}', '{"doctoralEquivalent":true}'),
(gen_random_uuid(), now(), now(), 'degree_level', 'core:proficiency_in_art', 46, 'TR', '{"tr":"Sanatta Yeterlik","en":"Proficiency in Art","az":"Sanatta Yeterlik (Türkiyə)"}', '{"doctoralEquivalent":true}'),
(gen_random_uuid(), now(), now(), 'degree_level', 'az:doctor_of_sciences', 50, 'AZ', '{"tr":"Elmlər doktoru (Azerbaycan)","en":"Doctor of Sciences (Azerbaijan)","az":"Elmlər doktoru"}', '{"doctoral":true,"higherDoctorate":true}');

-- Identifier schemes ----------------------------------------------------------------------------
INSERT INTO ref_item (id, created_at, updated_at, list_code, code, sort_order, labels, meta) VALUES
(gen_random_uuid(), now(), now(), 'identifier_scheme', 'orcid', 10, '{"tr":"ORCID","en":"ORCID","az":"ORCID"}', '{"pattern":"^\\d{4}-\\d{4}-\\d{4}-\\d{3}[\\dX]$","url":"https://orcid.org/{v}","maw":"orcid"}'),
(gen_random_uuid(), now(), now(), 'identifier_scheme', 'scopus', 20, '{"tr":"Scopus Yazar Kimliği","en":"Scopus Author ID","az":"Scopus müəllif identifikatoru"}', '{"pattern":"^\\d{6,12}$","url":"https://www.scopus.com/authid/detail.uri?authorId={v}","maw":"scopus_id"}'),
(gen_random_uuid(), now(), now(), 'identifier_scheme', 'wos_researcher_id', 30, '{"tr":"Web of Science ResearcherID","en":"Web of Science ResearcherID","az":"Web of Science ResearcherID"}', '{"pattern":"^[A-Z]{1,3}-\\d{4}-\\d{4}$","url":"https://www.webofscience.com/wos/author/record/{v}","maw":"wos_id"}'),
(gen_random_uuid(), now(), now(), 'identifier_scheme', 'google_scholar', 40, '{"tr":"Google Akademik","en":"Google Scholar","az":"Google Akademik"}', '{"pattern":"^[A-Za-z0-9_-]{12}$","url":"https://scholar.google.com/citations?user={v}","maw":"scholar_id"}'),
(gen_random_uuid(), now(), now(), 'identifier_scheme', 'openalex', 50, '{"tr":"OpenAlex","en":"OpenAlex","az":"OpenAlex"}', '{"pattern":"^A\\d{4,12}$","url":"https://openalex.org/{v}"}'),
(gen_random_uuid(), now(), now(), 'identifier_scheme', 'yoksis', 60, '{"tr":"YÖKSİS Kimliği","en":"YÖKSİS ID","az":"YÖKSİS identifikatoru"}', '{"pattern":"^\\d{1,12}$","sensitive":false}'),
(gen_random_uuid(), now(), now(), 'identifier_scheme', 'trdizin', 70, '{"tr":"TR Dizin Yazar Kimliği","en":"TR Dizin Author ID","az":"TR Dizin müəllif identifikatoru"}', '{"pattern":"^\\d{1,12}$"}');
