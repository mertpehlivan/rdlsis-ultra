-- Small realistic rdl-sis dataset (applied on top of rdl-sis' own V1..V20 schema).
-- Covers: Turkish/Azerbaijani names (İ ı ş ğ ç ö ü ə), a duplicate unit (merge), a division under a
-- department, a unit resolved only from profile strings, duplicate DOIs across researchers (form
-- entries and staged rows), staged↔form pairing, PENDING/REJECTED staged rows, multi-currency and
-- free-text budgets, shared patent, corrigendum relation, legacy slugs, MAW harvest snapshot,
-- identifier conflicts, out-of-scope/unmapped categories, pending (e-mail-less) users.

-- ------------------------------------------------------------------ units
INSERT INTO academic_units (id, name_tr, name_en, type, parent_id) VALUES
('00000000-0000-0000-0000-00000000a001', 'Rektörlük', 'Rectorate', 'RECTORATE', NULL),
('00000000-0000-0000-0000-00000000a002', 'Mühendislik Fakültesi', 'Faculty of Engineering', 'FACULTY', '00000000-0000-0000-0000-00000000a001'),
('00000000-0000-0000-0000-00000000a003', 'MÜHENDİSLİK FAKÜLTESİ', 'Engineering Faculty', 'FACULTY', '00000000-0000-0000-0000-00000000a001'),
('00000000-0000-0000-0000-00000000a004', 'Bilgisayar Mühendisliği Bölümü', 'Department of Computer Engineering', 'DEPARTMENT', '00000000-0000-0000-0000-00000000a002'),
('00000000-0000-0000-0000-00000000a005', 'Yapay Zekâ Anabilim Dalı', 'Artificial Intelligence Division', 'DEPARTMENT', '00000000-0000-0000-0000-00000000a004'),
('00000000-0000-0000-0000-00000000a006', 'Elektrik-Elektronik Mühendisliği Bölümü', 'Department of Electrical and Electronics Engineering', 'DEPARTMENT', '00000000-0000-0000-0000-00000000a003'),
('00000000-0000-0000-0000-00000000a007', 'Fen-Edebiyat Fakültesi', 'Faculty of Arts and Sciences', 'FACULTY', '00000000-0000-0000-0000-00000000a001'),
('00000000-0000-0000-0000-00000000a008', 'Kimya Bölümü', 'Department of Chemistry', 'DEPARTMENT', '00000000-0000-0000-0000-00000000a007');

-- ------------------------------------------------------------------ users
INSERT INTO users (id, email, first_name, last_name, is_active, password_hash, role, unit_id, password_setup_email_sent_at, password_set_at) VALUES
('11111111-0000-0000-0000-000000000001', 'ayse.yilmaz@ornek.edu.tr', 'Ayşe', 'Yılmaz', true, '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'ROLE_RESEARCHER', '00000000-0000-0000-0000-00000000a004', '2025-01-10 09:00', '2025-01-11 10:00'),
('11111111-0000-0000-0000-000000000002', 'ismail.caglar@ornek.edu.tr', 'İsmail', 'Çağlar', true, '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'ROLE_DEAN', '00000000-0000-0000-0000-00000000a002', NULL, NULL),
('11111111-0000-0000-0000-000000000003', 'sule.isik@ornek.edu.tr', 'Şule', 'Işık', true, 'not-a-bcrypt-hash', 'ROLE_RESEARCHER', NULL, NULL, NULL),
('11111111-0000-0000-0000-000000000004', 'eli.hesenov@ornek.edu.tr', 'Əli', 'Həsənov', true, '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'ROLE_RESEARCHER', '00000000-0000-0000-0000-00000000a003', NULL, '2025-02-01 08:00'),
('11111111-0000-0000-0000-000000000005', 'admin@ornek.edu.tr', 'Sistem', 'Yöneticisi', true, '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'ROLE_SYSTEM_ADMIN', NULL, NULL, '2024-12-01 08:00'),
('11111111-0000-0000-0000-000000000006', 'mehmet.ozturk@ornek.edu.tr', 'Mehmet', 'Öztürk', true, '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'ROLE_RESEARCHER', '00000000-0000-0000-0000-00000000a008', '2025-03-01 08:00', NULL),
('11111111-0000-0000-0000-000000000007', 'a.yilmaz@ornek.edu.tr', 'Ayşe', 'Yılmaz', false, '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy', 'ROLE_RESEARCHER', '00000000-0000-0000-0000-00000000a008', NULL, NULL);

INSERT INTO researcher_profiles (id, user_id, title, staff_title, slug, orcid, scopus_id, publons_id, google_scholar_id, yoksis_id,
  birth_date, gender, biography, biography_en, research_areas, phone, faculty, department, division, created_at, updated_at,
  wos_h_index, wos_citations, wos_documents, wos_last_updated, scopus_h_index, scopus_citations, scopus_documents, scopus_last_updated,
  rdl_h_index, rdl_citations, rdl_documents, rdl_i10_index, rdl_last_updated, profile_visibility, alternative_names, doctorate_date) VALUES
('99999999-0000-0000-0000-000000000001', '11111111-0000-0000-0000-000000000001', 'Prof. Dr.', 'Professor', 'ayse-yilmaz', '0000-0002-1825-0097', '57203751801', 'AAQ-2658-2020', 'AbCdEfGhIjKl', '998877',
  '1975-04-23', 'Kadın', 'Doğal dil işleme üzerine çalışır.', 'Works on natural language processing.', 'Doğal dil işleme; makine öğrenmesi', '+90 312 000 0000',
  'Mühendislik Fakültesi', 'Bilgisayar Mühendisliği Bölümü', NULL, '2023-05-01 12:00', '2026-10-01 11:00',
  11, 160, 21, '2026-10-01 10:30', 12, 170, 23, '2026-10-01 10:30', 13, 210, 25, 18, '2026-10-01 10:30', '{"publications": true, "projects": false}', 'Yilmaz, A.; Ayse Yilmaz', '2005-06-30'),
('99999999-0000-0000-0000-000000000002', '11111111-0000-0000-0000-000000000002', 'Doç. Dr.', 'Associate Professor', 'ismail-caglar', NULL, NULL, NULL, NULL, NULL,
  NULL, 'Erkek', NULL, NULL, NULL, NULL, 'Mühendislik Fakültesi', NULL, NULL, '2023-06-01 12:00', '2026-09-01 11:00',
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),
('99999999-0000-0000-0000-000000000003', '11111111-0000-0000-0000-000000000003', 'Arş. Gör.', 'Research Assistant', 'sule-isik', '0000-0002-1825-0098', NULL, NULL, NULL, NULL,
  NULL, NULL, NULL, NULL, NULL, NULL, 'Mühendislik Fakültesi', 'Elektrik-Elektronik Mühendisliği Bölümü', NULL, '2024-01-15 12:00', '2026-09-01 11:00',
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),
('99999999-0000-0000-0000-000000000004', '11111111-0000-0000-0000-000000000004', 'Dr. Öğr. Üyesi', 'Assistant Professor', 'li-h-s-nov', '0000-0003-1415-9269', NULL, NULL, NULL, NULL,
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, '2024-02-01 12:00', '2026-09-01 11:00',
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),
('99999999-0000-0000-0000-000000000006', '11111111-0000-0000-0000-000000000006', 'Uzman', 'Specialist', 'mehmet-ozturk', NULL, NULL, NULL, NULL, NULL,
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, '2024-03-01 12:00', '2026-09-01 11:00',
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),
('99999999-0000-0000-0000-000000000007', '11111111-0000-0000-0000-000000000007', 'Öğr. Gör.', 'Lecturer', 'ayse-yilmaz-2', '0000-0002-1825-0097', NULL, NULL, NULL, NULL,
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, '2024-04-01 12:00', '2026-09-01 11:00',
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL);

INSERT INTO pending_users (id, name, title, faculty, department, orcid, yok_id, created_at) VALUES
(1, 'Hüseyin Gündoğdu', 'Öğretim Görevlisi', 'Fen-Edebiyat Fakültesi', 'Kimya Bölümü', '0000-0002-7182-8185', '123456', '2025-04-01 10:00'),
(2, 'Ayşe Yılmaz', 'Profesör', 'Mühendislik Fakültesi', NULL, NULL, '998877', '2025-04-01 10:00');

-- ------------------------------------------------------------------ form entries
INSERT INTO form_entries (id, user_id, category, is_visible, sort_order, created_at, updated_at, data) VALUES
('22222222-0000-0000-0000-000000000001', '11111111-0000-0000-0000-000000000001', 'pub_article', true, 0, '2023-06-01 10:00', '2024-01-01 10:00', $j${
  "title": "Derin öğrenme ile Türkçe metin sınıflandırma",
  "authors": [{"name": "Ayşe Yılmaz", "userId": "11111111-0000-0000-0000-000000000001"}, {"name": "İsmail Çağlar", "userId": "11111111-0000-0000-0000-000000000002"}, {"name": "John Smith"}],
  "journal": "Journal of Artificial Intelligence Research", "issn": "0378-5955", "volume": "12", "issue": "3", "pages": "1-10",
  "doi": "https://doi.org/10.1234/ABC.2021.001", "year": 2021, "language": "English", "index": ["SCI-Expanded"],
  "keywords": ["derin öğrenme", "NLP"], "sdgs": ["SDG 9"], "quartile": "Q1", "references": "1. Vaswani 2017",
  "abstract": {"tr": "Türkçe metinler için derin öğrenme.", "en": "Deep learning for Turkish texts."}}$j$),
('22222222-0000-0000-0000-000000000002', '11111111-0000-0000-0000-000000000002', 'pub_article', true, 0, '2023-07-01 10:00', '2023-07-01 10:00', $j${
  "title": "Derin Öğrenme ile Türkçe Metin Sınıflandırma", "authors": "Yılmaz A., Çağlar İ., Smith J.",
  "journal": "Journal of Artificial Intelligence Research", "doi": "10.1234/abc.2021.001", "year": 2021}$j$),
('22222222-0000-0000-0000-000000000003', '11111111-0000-0000-0000-000000000001', 'pub_conference_paper', true, 0, '2023-08-01 10:00', '2023-08-01 10:00', $j${
  "title": "Akıllı şebekelerde enerji tahmini", "authors": [{"name": "Ayşe Yılmaz", "userId": "11111111-0000-0000-0000-000000000001"}],
  "conference_name": "UBMK 2022", "date": "2022-09-15", "conference_type": {"en": "National", "tr": "Ulusal"},
  "presentation_type": {"en": "Oral", "tr": "Sözlü"}, "language": "Türkçe", "location": "İstanbul"}$j$),
('22222222-0000-0000-0000-000000000005', '11111111-0000-0000-0000-000000000004', 'pub_book', true, 0, '2024-03-01 10:00', '2024-03-01 10:00', $j${
  "title": "Kimyada Hesaplamalı Yöntemler", "authors": [{"name": "Əli Həsənov", "userId": "11111111-0000-0000-0000-000000000004"}],
  "publisher": "Nobel Yayınevi", "isbn": "978-0-306-40615-7", "year": 2019, "language": "tr", "co_editors": "Ali Veli"}$j$),
('22222222-0000-0000-0000-000000000006', '11111111-0000-0000-0000-000000000001', 'pub_research_project', true, 0, '2023-06-02 10:00', '2023-06-02 10:00', $j${
  "title": "TÜBİTAK 1001: Türkçe doğal dil işleme altyapısı", "authors": [{"name": "Ayşe Yılmaz", "userId": "11111111-0000-0000-0000-000000000001"}],
  "beginning_date": "2020-01-01", "completed_date": "2022-12-31", "is_completed": true, "organization": "TÜBİTAK",
  "grant_number": "120E123", "amount": {"en": "500000 TRY", "tr": "500000 TRY"}}$j$),
('22222222-0000-0000-0000-000000000007', '11111111-0000-0000-0000-000000000002', 'projects', true, 0, '2023-06-03 10:00', '2023-06-03 10:00', $j${
  "title": "Türkçe NLP altyapısı", "funder": "TÜBİTAK", "program": "TÜBİTAK 1001", "program_code": {"en": "TÜBİTAK 1005 / 3001", "tr": "TÜBİTAK 1005 / 3001"},
  "budget": "1.500.000 TL", "role": {"en": "Co-Investigator", "tr": "Araştırmacı (Eş-Yürütücü)"}, "start_date": "2020-01-01", "end_date": "2022-12-31",
  "status": {"en": "Completed", "tr": "Tamamlandı"}, "scope": {"en": "National", "tr": "Ulusal"}, "description": "Ortak proje."}$j$),
('22222222-0000-0000-0000-000000000008', '11111111-0000-0000-0000-000000000001', 'patents', true, 0, '2023-06-04 10:00', '2023-06-04 10:00', $j${
  "title": "Akıllı sensör düzeneği", "patent_number": "TR2020/12345", "inventors": ["Ayşe Yılmaz", "İsmail Çağlar"],
  "filing_date": "2020-03-01", "grant_date": "2021-06-15", "status": {"en": "Granted", "tr": "Tescil edildi"}, "country": "Türkiye",
  "examined": {"en": "Examined", "tr": "İncelemeli"}, "ipc_class": "G01N 33/00"}$j$),
('22222222-0000-0000-0000-000000000009', '11111111-0000-0000-0000-000000000002', 'patents', true, 0, '2023-06-05 10:00', '2023-06-05 10:00', $j${
  "title": "Akıllı Sensör Düzeneği", "patent_number": "tr2020/12345", "inventors": ["İsmail Çağlar", "Ayşe Yılmaz"], "filing_date": "2020-03-01"}$j$),
('22222222-0000-0000-0000-000000000010', '11111111-0000-0000-0000-000000000001', 'grants_contracts', true, 0, '2023-06-06 10:00', '2023-06-06 10:00', $j${
  "title": "Ufuk 2020 araştırma hibesi", "grantor": "European Commission", "amount": "250000 EUR", "start_date": "2019-01-01", "end_date": "2021-12-31"}$j$),
('22222222-0000-0000-0000-000000000011', '11111111-0000-0000-0000-000000000004', 'projects', true, 0, '2024-03-02 10:00', '2024-03-02 10:00', $j${
  "title": "Bakü–İstanbul ortak kimya projesi", "funder": "Azerbaijan Science Foundation", "budget": {"en": "75000 USD", "tr": "75000 USD"},
  "role": {"en": "Principal Investigator", "tr": "Yürütücü"}, "start_date": "2024-01-01", "status": {"en": "Active", "tr": "Devam Ediyor"},
  "scope": {"en": "International", "tr": "Uluslararası"}}$j$),
('22222222-0000-0000-0000-000000000012', '11111111-0000-0000-0000-000000000001', 'thesis_advisory', true, 0, '2023-06-07 10:00', '2023-06-07 10:00', $j${
  "thesis_title": "Türkçe doğal dil işlemede dikkat mekanizmaları", "student_name": "Nesrin Akbulut", "degree": "Doktora", "position": "advisor",
  "university": "Örnek Üniversitesi", "year": "2023", "language": "Türkçe", "status": "Tamamlandı"}$j$),
('22222222-0000-0000-0000-000000000013', '11111111-0000-0000-0000-000000000001', 'awards', true, 0, '2023-06-08 10:00', '2023-06-08 10:00', $j${
  "title": "TÜBA-GEBİP Ödülü", "awarding_org": "Türkiye Bilimler Akademisi", "role": {"en": "Science Award", "tr": "Bilim Ödülü"}, "year": 2020,
  "country": "Türkiye", "recipient_count": 1}$j$),
('22222222-0000-0000-0000-000000000014', '11111111-0000-0000-0000-000000000001', 'academic_incentive', true, 0, '2023-06-09 10:00', '2023-06-09 10:00', $j${
  "title": "2023 teşvik", "year": 2023, "score": 40}$j$),
('22222222-0000-0000-0000-000000000015', '11111111-0000-0000-0000-000000000002', 'languages', true, 0, '2023-06-10 10:00', '2023-06-10 10:00', $j${
  "language": "English", "level": "C1"}$j$),
('22222222-0000-0000-0000-000000000016', '11111111-0000-0000-0000-000000000001', 'education', true, 0, '2023-06-11 10:00', '2023-06-11 10:00', $j${
  "institution": "Orta Doğu Teknik Üniversitesi", "degree": "Doktora", "field_of_study": "Bilgisayar Mühendisliği", "country": "Türkiye",
  "start_date": "2000-09-01", "end_date": "2005-06-30", "thesis_title": "Türkçe için biçimbilimsel çözümleme"}$j$),
('22222222-0000-0000-0000-000000000017', '11111111-0000-0000-0000-000000000002', 'admin_experience', true, 0, '2023-06-12 10:00', '2023-06-12 10:00', $j${
  "position": "Dekan", "faculty": "Mühendislik Fakültesi", "begin_date": "2019-09-01", "institution": "Örnek Üniversitesi"}$j$),
('22222222-0000-0000-0000-000000000018', '11111111-0000-0000-0000-000000000001', 'pub_corrigendum', true, 0, '2023-09-01 10:00', '2023-09-01 10:00', $j${
  "title": "Düzeltme: Derin öğrenme ile Türkçe metin sınıflandırma", "authors": [{"name": "Ayşe Yılmaz", "userId": "11111111-0000-0000-0000-000000000001"}],
  "journal": "Journal of Artificial Intelligence Research", "year": 2022, "doi": "10.1234/abc.2022.002",
  "original_publication": "22222222-0000-0000-0000-000000000001"}$j$),
('22222222-0000-0000-0000-000000000019', '11111111-0000-0000-0000-000000000003', 'courses_taught', true, 0, '2024-02-01 10:00', '2024-02-01 10:00', $j${
  "course_name": "Veri Yapıları", "level": {"en": "Undergraduate", "tr": "Lisans"}, "semester": {"en": "Fall", "tr": "Güz"}, "weekly_hours": 3,
  "academic_year": "2023-2024", "language": "Türkçe"}$j$),
('22222222-0000-0000-0000-000000000020', '11111111-0000-0000-0000-000000000001', 'legacy_misc', true, 0, '2023-06-13 10:00', '2023-06-13 10:00', $j${
  "note": "eski kategori"}$j$);

-- ------------------------------------------------------------------ staged publications
INSERT INTO staged_publications (id, user_id, title, authors, doi, year, journal, open_alex_id, wos_id, scopus_eid, mapped_category, source, status,
  verification_status, citation_count_wos, citation_count_scopus, citation_count_scholar, citation_count_rdl, citation_count_crossref,
  citation_count_mendeley, q_value, quartile_source, index_types, author_count, metrics_ext, created_at, updated_at, language, volume) VALUES
('33333333-0000-0000-0000-000000000001', '11111111-0000-0000-0000-000000000001', 'Deep learning for Turkish text classification',
  '[{"name": "Yilmaz, Ayse"}, {"name": "Caglar, Ismail"}, {"name": "Smith, John"}]', '10.1234/abc.2021.001', 2021, 'Journal of Artificial Intelligence Research',
  'W3100000001', 'WOS:000123456700001', '2-s2.0-85100000001', 'pub_article', 'WOS', 'APPROVED', 'VERIFIED', 10, 12, 20, 11, 0, 0, 'Q1', 'SJR', 'SCI-EXPANDED', 3,
  '{"mawPublicationId": 501, "linkedFormEntryId": "22222222-0000-0000-0000-000000000001", "citationsByYear": {"WOS": {"2022": 4, "2023": 6}}, "sourceRecords": [{"name": "X"}]}',
  '2023-05-20 10:00', '2026-10-01 10:30', 'English', '12'),
('33333333-0000-0000-0000-000000000002', '11111111-0000-0000-0000-000000000002', 'Deep learning for Turkish text classification',
  '[{"name": "Yilmaz, Ayse"}, {"name": "Caglar, Ismail"}, {"name": "Smith, John"}]', '10.1234/abc.2021.001', 2021, 'Journal of Artificial Intelligence Research',
  'W3100000001', 'WOS:000123456700001', NULL, 'pub_article', 'WOS', 'APPROVED', 'VERIFIED', 9, 12, 18, 11, 0, 0, NULL, NULL, NULL, 3,
  '{}', '2023-06-20 10:00', '2026-09-01 10:30', 'English', '12'),
('33333333-0000-0000-0000-000000000003', '11111111-0000-0000-0000-000000000003', 'Grafen tabanlı sensörler',
  '[{"name": "Işık, Şule"}, {"name": "Həsənov, Əli"}]', '10.5555/xyz.2020.77', 2020, 'Sensors', 'manual-1', NULL, NULL, 'pub_article', 'SCOPUS', 'APPROVED',
  'VERIFIED', 0, 5, 0, 0, 0, 0, NULL, NULL, NULL, 2, '{}', '2024-01-20 10:00', '2024-01-20 10:00', 'Turkish', '4'),
('33333333-0000-0000-0000-000000000006', '11111111-0000-0000-0000-000000000004', 'Grafen tabanlı sensörler',
  '[{"name": "Işık, Şule"}, {"name": "Həsənov, Əli"}]', 'https://doi.org/10.5555/XYZ.2020.77', 2020, 'Sensors', 'manual-2', NULL, NULL, 'pub_article', 'SCOPUS', 'APPROVED',
  'VERIFIED', 0, 4, 0, 0, 0, 0, NULL, NULL, NULL, 2, '{}', '2024-02-20 10:00', '2024-02-20 10:00', 'Turkish', '4'),
('33333333-0000-0000-0000-000000000004', '11111111-0000-0000-0000-000000000001', 'Henüz onaylanmamış bir çalışma',
  '[]', '10.7777/pending.1', 2024, 'Pending Journal', 'W3100000004', NULL, NULL, 'pub_article', 'OPENALEX', 'PENDING', 'PENDING_VERIFICATION',
  0, 0, 0, 3, 0, 0, NULL, NULL, NULL, 1, '{}', '2026-10-01 10:30', '2026-10-01 10:30', NULL, NULL),
('33333333-0000-0000-0000-000000000005', '11111111-0000-0000-0000-000000000001', 'Reddedilmiş eski öneri',
  '[]', '10.9999/rej.1', 2018, 'Other Journal', 'W3100000005', NULL, NULL, 'pub_article', 'OPENALEX', 'REJECTED', 'UNVERIFIED',
  0, 0, 0, 0, 0, 0, NULL, NULL, NULL, 1, '{}', '2022-10-01 10:30', '2022-10-02 10:30', NULL, NULL);

INSERT INTO publication_authors (id, staged_publication_id, author_name, author_order, is_corresponding, status, user_id, created_at) VALUES
('44444444-0000-0000-0000-000000000001', '33333333-0000-0000-0000-000000000003', 'Həsənov, Əli', 2, false, 'CONFIRMED', '11111111-0000-0000-0000-000000000004', '2024-01-20 10:00');

-- ------------------------------------------------------------------ rejections, MAW harvest, metric history, identifiers
INSERT INTO rejected_publications (id, user_id, source_id, doi_norm, title_key, title, source, created_at, reason, note) VALUES
('55555555-0000-0000-0000-000000000001', '11111111-0000-0000-0000-000000000001', 'WOS:000999999900001', '10.8888/notmine', 'baska birinin makalesi|2020', 'Başka birinin makalesi', 'WOS', '2025-05-01 10:00', 'NOT_MINE', 'Aynı isimli başka araştırmacı'),
('55555555-0000-0000-0000-000000000002', '11111111-0000-0000-0000-000000000002', 'W123', NULL, 'sadece baslik|2019', 'Sadece başlık', 'OPENALEX', '2025-05-02 10:00', NULL, NULL);

INSERT INTO external_harvest_requests (id, user_id, provider, external_request_id, external_researcher_id, status, payload_snapshot, created_at, updated_at, finished_at, applied_at) VALUES
('66666666-0000-0000-0000-000000000001', '11111111-0000-0000-0000-000000000001', 'MAW', 7001, 42, 'APPLIED',
  '{"request": {"id": 7001, "requested_at": "2026-10-01T09:59:30Z"}, "overview": {"publications": {"total": 3}}, "researcher": {"display_name": "Ayşe Yılmaz"}}',
  '2026-10-01 10:00', '2026-10-01 10:30', '2026-10-01 10:20', '2026-10-01 10:30');

INSERT INTO researcher_metric_snapshots (id, user_id, source, snapshot_at, h_index, citations, documents, i10_index) VALUES
('77777777-0000-0000-0000-000000000001', '11111111-0000-0000-0000-000000000001', 'WOS', '2026-09-01 10:00', 10, 150, 20, NULL),
('77777777-0000-0000-0000-000000000002', '11111111-0000-0000-0000-000000000001', 'WOS', '2026-10-01 10:30', 11, 160, 21, NULL);

INSERT INTO external_identifier (id, owner_type, owner_id, scheme, value_plain, value_enc, value_hash, connector, created_at) VALUES
('88888888-0000-0000-0000-000000000001', 'USER', '11111111-0000-0000-0000-000000000002', 'ORCID', '0000-0001-5109-3700', NULL, 'h1', 'ORCID', '2025-01-01 10:00'),
('88888888-0000-0000-0000-000000000002', 'USER', '11111111-0000-0000-0000-000000000001', 'NATIONAL_ID', NULL, 'ZW5jcnlwdGVk', 'h2', 'YOKSIS', '2025-01-01 10:00'),
('88888888-0000-0000-0000-000000000003', 'UNIT', '00000000-0000-0000-0000-00000000a004', 'YOKSIS_UNIT', '55501', NULL, 'h3', 'YOKSIS', '2025-01-01 10:00');
