-- People-module gaps from the catalogue coverage file (catalog/coverage/rdlsis-field-coverage.json, "peopleGap")
-- and T4 research areas (person_research_area + research_field = OECD Fields of R&D, FORD 2007 / Frascati 2015).

-- education (degree): faculty / department text, start year, thesis status, supervisor
ALTER TABLE degree
    ADD COLUMN faculty_name      varchar(300),
    ADD COLUMN department_name   varchar(300),
    ADD COLUMN start_year        smallint CHECK (start_year BETWEEN 1900 AND 2200),
    ADD COLUMN thesis_status     varchar(128),
    ADD COLUMN supervisor_name   varchar(300);

-- languages: exam period (e.g. "2019 Spring", "YDS 2021/1") — free text as in rdl-sis
ALTER TABLE language_skill ADD COLUMN exam_period varchar(64);

-- academic appointments (affiliation): employment type (kadro türü) and specialty
ALTER TABLE affiliation
    ADD COLUMN employment_type varchar(128),
    ADD COLUMN specialty       varchar(300);

-- non-academic / external administrative experience (employment_history): rdl-sis "admin_experience" outside the
-- institution and "non_academic_experience" both land here (admin_appointment stays internal: unit FK + derived
-- roles). country_code already exists.
ALTER TABLE employment_history
    ADD COLUMN department       varchar(300),
    ADD COLUMN duty_category    varchar(128),
    ADD COLUMN institution_type varchar(128),
    ADD COLUMN description      varchar(4000),
    ADD COLUMN university_staff boolean;

-- T4: research areas (keywords/text per locale + optional OECD FORD classification code)
CREATE TABLE person_research_area (
    id                  uuid PRIMARY KEY,
    version             bigint       NOT NULL DEFAULT 0,
    created_at          timestamptz  NOT NULL,
    created_by          uuid,
    updated_at          timestamptz  NOT NULL,
    updated_by          uuid,
    deleted_at          timestamptz,
    person_id           uuid         NOT NULL REFERENCES person (id),
    area                jsonb        NOT NULL,
    sub_area            jsonb,
    keywords            text[]       NOT NULL DEFAULT '{}',
    classification_code varchar(128),
    sort_order          int          NOT NULL DEFAULT 0
);
CREATE INDEX ix_research_area_person ON person_research_area (person_id) WHERE deleted_at IS NULL;
CREATE INDEX ix_research_area_code ON person_research_area (classification_code) WHERE deleted_at IS NULL;

-- Reference lists ------------------------------------------------------------------------------------------------
INSERT INTO ref_list (code, name, hierarchical, system_list) VALUES
('employment_type', '{"tr":"Kadro türü","en":"Employment type","az":"Məşğulluq növü"}', false, true),
('institution_type', '{"tr":"Kurum türü","en":"Institution type","az":"Təşkilatın növü"}', false, true),
('duty_category', '{"tr":"Görev kategorisi","en":"Duty category","az":"Vəzifə kateqoriyası"}', false, true),
('research_field', '{"tr":"Araştırma alanı (OECD FORD)","en":"Field of research (OECD FORD)","az":"Tədqiqat sahəsi (OECD FORD)"}', true, true)
ON CONFLICT (code) DO NOTHING;
-- thesis_status is also shipped by the catalogue (insert-only on both sides, same codes)
INSERT INTO ref_list (code, name, hierarchical, system_list) VALUES
('thesis_status', '{"tr":"Tez durumu","en":"Thesis status","az":"Dissertasiyanın statusu"}', false, false)
ON CONFLICT (code) DO NOTHING;

INSERT INTO ref_item (id, created_at, updated_at, list_code, code, parent_code, sort_order, region, labels, meta)
SELECT gen_random_uuid(), now(), now(), v.list_code, v.code, v.parent_code, v.sort_order, NULL, v.labels::jsonb, '{}'::jsonb
FROM (VALUES
('thesis_status', 'core:ongoing', NULL, 10, '{"tr":"Devam ediyor","en":"In progress","az":"Davam edir"}'),
('thesis_status', 'core:graduated', NULL, 20, '{"tr":"Savunuldu / mezun oldu","en":"Defended / graduated","az":"Müdafiə olunub"}'),
('thesis_status', 'core:discontinued', NULL, 30, '{"tr":"Sonlandı (ayrılma, kayıt silme)","en":"Discontinued","az":"Dayandırılıb"}'),

('employment_type', 'core:permanent', NULL, 10, '{"tr":"Kadrolu","en":"Permanent","az":"Ştatda"}'),
('employment_type', 'core:assignment', NULL, 20, '{"tr":"Görevlendirme","en":"Assignment (secondment)","az":"Ezamiyyət"}'),
('employment_type', 'core:visiting', NULL, 30, '{"tr":"Misafir","en":"Visiting","az":"Qonaq"}'),

('institution_type', 'core:university', NULL, 10, '{"tr":"Üniversite","en":"University","az":"Universitet"}'),
('institution_type', 'core:institute', NULL, 20, '{"tr":"Enstitü / araştırma kurumu","en":"Institute / research organisation","az":"İnstitut / elmi-tədqiqat təşkilatı"}'),
('institution_type', 'core:public_institution', NULL, 30, '{"tr":"Kamu kuruluşu","en":"Public institution","az":"Dövlət müəssisəsi"}'),
('institution_type', 'core:private_sector', NULL, 40, '{"tr":"Özel sektör","en":"Private sector","az":"Özəl sektor"}'),
('institution_type', 'core:non_profit', NULL, 50, '{"tr":"Kâr amacı gütmeyen kuruluş","en":"Non-profit organisation","az":"Qeyri-kommersiya təşkilatı"}'),
('institution_type', 'core:other', NULL, 90, '{"tr":"Diğer","en":"Other","az":"Digər"}'),

('duty_category', 'core:general_manager', NULL, 10, '{"tr":"Genel müdür","en":"General manager","az":"Baş direktor"}'),
('duty_category', 'core:senior_manager', NULL, 20, '{"tr":"Üst düzey yönetici","en":"Senior manager","az":"Yüksək səviyyəli rəhbər"}'),
('duty_category', 'core:middle_manager', NULL, 30, '{"tr":"Orta düzey yönetici","en":"Middle manager","az":"Orta səviyyəli rəhbər"}'),
('duty_category', 'core:board_chair', NULL, 40, '{"tr":"Yönetim kurulu başkanı","en":"Chair of the board","az":"İdarə heyətinin sədri"}'),
('duty_category', 'core:board_member', NULL, 50, '{"tr":"Yönetim kurulu üyesi","en":"Board member","az":"İdarə heyətinin üzvü"}'),
('duty_category', 'core:commission_member', NULL, 60, '{"tr":"Komisyon üyesi","en":"Commission member","az":"Komissiya üzvü"}'),
('duty_category', 'core:expert', NULL, 70, '{"tr":"Uzman","en":"Expert","az":"Mütəxəssis"}'),
('duty_category', 'core:assistant_expert', NULL, 80, '{"tr":"Uzman yardımcısı","en":"Assistant expert","az":"Mütəxəssis köməkçisi"}'),
('duty_category', 'core:engineer', NULL, 90, '{"tr":"Mühendis","en":"Engineer","az":"Mühəndis"}'),
('duty_category', 'core:consultant', NULL, 100, '{"tr":"Danışman","en":"Consultant","az":"Məsləhətçi"}'),
('duty_category', 'core:blue_collar', NULL, 110, '{"tr":"Mavi yakalı","en":"Blue-collar worker","az":"Fəhlə peşəsi işçisi"}'),
('duty_category', 'core:worker', NULL, 120, '{"tr":"İşçi","en":"Worker","az":"İşçi"}'),
('duty_category', 'core:professional_staff', NULL, 130, '{"tr":"Profesyonel personel","en":"Professional staff","az":"Peşəkar heyət"}'),
('duty_category', 'core:head_of_department', NULL, 140, '{"tr":"Bölüm başkanı","en":"Head of department","az":"Kafedra müdiri"}'),
('duty_category', 'core:dean', NULL, 150, '{"tr":"Dekan / dekan yardımcısı","en":"Dean / vice-dean","az":"Dekan / dekan müavini"}'),
('duty_category', 'core:programme_coordinator', NULL, 160, '{"tr":"Program koordinatörü","en":"Programme coordinator","az":"Proqram koordinatoru"}'),
('duty_category', 'core:software_developer', NULL, 170, '{"tr":"Yazılım geliştirici","en":"Software developer","az":"Proqram təminatı tərtibatçısı"}'),
('duty_category', 'core:rd_centre_manager', NULL, 180, '{"tr":"Ar-Ge merkezi yöneticisi","en":"R&D centre manager","az":"Elmi-tədqiqat mərkəzinin rəhbəri"}'),
('duty_category', 'core:technical_manager', NULL, 190, '{"tr":"Teknik müdür","en":"Technical manager","az":"Texniki direktor"}'),
('duty_category', 'core:other', NULL, 900, '{"tr":"Diğer","en":"Other","az":"Digər"}'),

-- OECD Fields of Research and Development (FORD, Frascati Manual 2015 / Revised Field of Science and Technology
-- Classification 2007): 6 major fields + 42 fields. Turkish: TÜBİTAK / YÖK usage; Azerbaijani: established
-- scientific terminology (AMEA), where no settled term exists the English term is kept in the meta note.
('research_field', 'ford:1', NULL, 100, '{"tr":"Doğa bilimleri","en":"Natural sciences","az":"Təbiət elmləri"}'),
('research_field', 'ford:1.1', 'ford:1', 101, '{"tr":"Matematik","en":"Mathematics","az":"Riyaziyyat"}'),
('research_field', 'ford:1.2', 'ford:1', 102, '{"tr":"Bilgisayar ve enformasyon bilimleri","en":"Computer and information sciences","az":"Kompüter və informasiya elmləri"}'),
('research_field', 'ford:1.3', 'ford:1', 103, '{"tr":"Fizik bilimleri","en":"Physical sciences","az":"Fizika elmləri"}'),
('research_field', 'ford:1.4', 'ford:1', 104, '{"tr":"Kimya bilimleri","en":"Chemical sciences","az":"Kimya elmləri"}'),
('research_field', 'ford:1.5', 'ford:1', 105, '{"tr":"Yer bilimleri ve ilgili çevre bilimleri","en":"Earth and related environmental sciences","az":"Yer haqqında elmlər və əlaqəli ətraf mühit elmləri"}'),
('research_field', 'ford:1.6', 'ford:1', 106, '{"tr":"Biyolojik bilimler","en":"Biological sciences","az":"Biologiya elmləri"}'),
('research_field', 'ford:1.7', 'ford:1', 107, '{"tr":"Diğer doğa bilimleri","en":"Other natural sciences","az":"Digər təbiət elmləri"}'),
('research_field', 'ford:2', NULL, 200, '{"tr":"Mühendislik ve teknoloji","en":"Engineering and technology","az":"Mühəndislik və texnologiya"}'),
('research_field', 'ford:2.1', 'ford:2', 201, '{"tr":"İnşaat mühendisliği","en":"Civil engineering","az":"İnşaat mühəndisliyi"}'),
('research_field', 'ford:2.2', 'ford:2', 202, '{"tr":"Elektrik, elektronik ve bilgi mühendisliği","en":"Electrical engineering, electronic engineering, information engineering","az":"Elektrik mühəndisliyi, elektron mühəndisliyi, informasiya mühəndisliyi"}'),
('research_field', 'ford:2.3', 'ford:2', 203, '{"tr":"Makine mühendisliği","en":"Mechanical engineering","az":"Maşınqayırma mühəndisliyi"}'),
('research_field', 'ford:2.4', 'ford:2', 204, '{"tr":"Kimya mühendisliği","en":"Chemical engineering","az":"Kimya mühəndisliyi"}'),
('research_field', 'ford:2.5', 'ford:2', 205, '{"tr":"Malzeme mühendisliği","en":"Materials engineering","az":"Materiallar mühəndisliyi"}'),
('research_field', 'ford:2.6', 'ford:2', 206, '{"tr":"Tıp mühendisliği","en":"Medical engineering","az":"Tibbi mühəndislik"}'),
('research_field', 'ford:2.7', 'ford:2', 207, '{"tr":"Çevre mühendisliği","en":"Environmental engineering","az":"Ətraf mühit mühəndisliyi"}'),
('research_field', 'ford:2.8', 'ford:2', 208, '{"tr":"Çevre biyoteknolojisi","en":"Environmental biotechnology","az":"Ekoloji biotexnologiya"}'),
('research_field', 'ford:2.9', 'ford:2', 209, '{"tr":"Endüstriyel biyoteknoloji","en":"Industrial biotechnology","az":"Sənaye biotexnologiyası"}'),
('research_field', 'ford:2.10', 'ford:2', 210, '{"tr":"Nanoteknoloji","en":"Nano-technology","az":"Nanotexnologiya"}'),
('research_field', 'ford:2.11', 'ford:2', 211, '{"tr":"Diğer mühendislik ve teknolojiler","en":"Other engineering and technologies","az":"Digər mühəndislik və texnologiyalar"}'),
('research_field', 'ford:3', NULL, 300, '{"tr":"Tıp ve sağlık bilimleri","en":"Medical and health sciences","az":"Tibb və səhiyyə elmləri"}'),
('research_field', 'ford:3.1', 'ford:3', 301, '{"tr":"Temel tıp","en":"Basic medicine","az":"Fundamental tibb"}'),
('research_field', 'ford:3.2', 'ford:3', 302, '{"tr":"Klinik tıp","en":"Clinical medicine","az":"Kliniki tibb"}'),
('research_field', 'ford:3.3', 'ford:3', 303, '{"tr":"Sağlık bilimleri","en":"Health sciences","az":"Səhiyyə elmləri"}'),
('research_field', 'ford:3.4', 'ford:3', 304, '{"tr":"Tıbbi biyoteknoloji","en":"Medical biotechnology","az":"Tibbi biotexnologiya"}'),
('research_field', 'ford:3.5', 'ford:3', 305, '{"tr":"Diğer tıp bilimleri","en":"Other medical sciences","az":"Digər tibb elmləri"}'),
('research_field', 'ford:4', NULL, 400, '{"tr":"Tarım bilimleri","en":"Agricultural sciences","az":"Kənd təsərrüfatı elmləri"}'),
('research_field', 'ford:4.1', 'ford:4', 401, '{"tr":"Tarım, ormancılık ve su ürünleri","en":"Agriculture, forestry, and fisheries","az":"Kənd təsərrüfatı, meşəçilik və balıqçılıq"}'),
('research_field', 'ford:4.2', 'ford:4', 402, '{"tr":"Hayvan ve süt bilimi","en":"Animal and dairy science","az":"Heyvandarlıq və süd məhsulları elmi"}'),
('research_field', 'ford:4.3', 'ford:4', 403, '{"tr":"Veteriner bilimleri","en":"Veterinary science","az":"Baytarlıq elmi"}'),
('research_field', 'ford:4.4', 'ford:4', 404, '{"tr":"Tarımsal biyoteknoloji","en":"Agricultural biotechnology","az":"Kənd təsərrüfatı biotexnologiyası"}'),
('research_field', 'ford:4.5', 'ford:4', 405, '{"tr":"Diğer tarım bilimleri","en":"Other agricultural sciences","az":"Digər kənd təsərrüfatı elmləri"}'),
('research_field', 'ford:5', NULL, 500, '{"tr":"Sosyal bilimler","en":"Social sciences","az":"Sosial elmlər"}'),
('research_field', 'ford:5.1', 'ford:5', 501, '{"tr":"Psikoloji","en":"Psychology","az":"Psixologiya"}'),
('research_field', 'ford:5.2', 'ford:5', 502, '{"tr":"İktisat ve işletme","en":"Economics and business","az":"İqtisadiyyat və biznes"}'),
('research_field', 'ford:5.3', 'ford:5', 503, '{"tr":"Eğitim bilimleri","en":"Educational sciences","az":"Təhsil elmləri"}'),
('research_field', 'ford:5.4', 'ford:5', 504, '{"tr":"Sosyoloji","en":"Sociology","az":"Sosiologiya"}'),
('research_field', 'ford:5.5', 'ford:5', 505, '{"tr":"Hukuk","en":"Law","az":"Hüquq"}'),
('research_field', 'ford:5.6', 'ford:5', 506, '{"tr":"Siyaset bilimi","en":"Political science","az":"Siyasi elmlər"}'),
('research_field', 'ford:5.7', 'ford:5', 507, '{"tr":"Sosyal ve ekonomik coğrafya","en":"Social and economic geography","az":"Sosial və iqtisadi coğrafiya"}'),
('research_field', 'ford:5.8', 'ford:5', 508, '{"tr":"Medya ve iletişim","en":"Media and communications","az":"Media və kommunikasiya"}'),
('research_field', 'ford:5.9', 'ford:5', 509, '{"tr":"Diğer sosyal bilimler","en":"Other social sciences","az":"Digər sosial elmlər"}'),
('research_field', 'ford:6', NULL, 600, '{"tr":"Beşerî bilimler","en":"Humanities","az":"Humanitar elmlər"}'),
('research_field', 'ford:6.1', 'ford:6', 601, '{"tr":"Tarih ve arkeoloji","en":"History and archaeology","az":"Tarix və arxeologiya"}'),
('research_field', 'ford:6.2', 'ford:6', 602, '{"tr":"Dil ve edebiyat","en":"Languages and literature","az":"Dil və ədəbiyyat"}'),
('research_field', 'ford:6.3', 'ford:6', 603, '{"tr":"Felsefe, etik ve din","en":"Philosophy, ethics and religion","az":"Fəlsəfə, etika və din"}'),
('research_field', 'ford:6.4', 'ford:6', 604, '{"tr":"Sanat (sanat, sanat tarihi, sahne sanatları, müzik)","en":"Arts (arts, history of arts, performing arts, music)","az":"İncəsənət (incəsənət, incəsənət tarixi, səhnə sənətləri, musiqi)"}'),
('research_field', 'ford:6.5', 'ford:6', 605, '{"tr":"Diğer beşerî bilimler","en":"Other humanities","az":"Digər humanitar elmlər"}')
) AS v(list_code, code, parent_code, sort_order, labels)
WHERE NOT EXISTS (SELECT 1 FROM ref_item r WHERE r.list_code = v.list_code AND r.code = v.code AND r.deleted_at IS NULL);
