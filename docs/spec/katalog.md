# Varsayılan Kayıt Tipi Kataloğu

> Sürüm 0.2 · 2026-11-05 · Kaynak: `rdl-sis/backend/src/main/resources/forms/*.json` (34 dosya, 104 tanım, 93 tekil kategori, 11 bayt bayt kopya, 732 alan)
>
> Dosyalar: `catalog/forms/{core,tr,az}/*.json` (her dosya bir kayıt tipi), `catalog/reference/{core,tr,az}/*.json` (her dosya bir referans listesi veya Flyway'de tohumlanmış bir listenin uzantısı), `catalog/coverage/rdlsis-field-coverage.json` (rdl-sis alan kapsamı). Yükleme: `POST /api/v1/admin/forms/catalog/install?region=TR|AZ` (yalnız ekleme; var olan kod atlanır). Doğrulama: `CatalogInstallTest`. Göç eşlemesi: `tools/migrate-rdlsis/src/main/resources/mapping/{category-map,value-crosswalk}.json`.

## 1. İlkeler

- **Kullanıcının tanıdığı her rdl-sis kategorisi = bir Ultra kayıt tipi.** 0.1 sürümü 93 kategoriyi 36 tipe sıkıştırmıştı (ör. 23 `pub_*` kategorisi 8 yayın tipine ve bir alt tür seçicisine); kullanıcılar alışık oldukları formları bulamadı. 0.2'de her kategori kendi formuyla, kendi alanları, bölümleri, etiketleri ve yardım metinleriyle gelir. Adlar rdl-sis'in kullanıcıya gösterdiği adlardır, akademik dil düzeyinde tr/en/az olarak düzeltilmiştir (`packages/i18n/glossary.json` terimleri).
- **Tekrar yok.** Tekrar şu dört durumla sınırlı tanımlanır ve yalnız bunlar birleştirilir/yönlendirilir:
  1. *Aynı şey:* bayt bayt aynı kopyalar (`scientific_data.json` içindeki 11 tanım) ve anlamca aynı kategoriler (`pub_dataset` = `datasets`, `exhibitions` = `exhibition`) → tek tip.
  2. *Kılık değiştirmiş başka alan:* `pub_intellectual_property` → fikri mülkiyet tipleri, `pub_research_project` → proje, `pub_retracted_article` → makale üzerinde geri çekme bayrağı + ilişki, `open_access` → türüne göre ilgili yayın tipi + açık erişim durumu. Kullanıcı bunları yine "Ekle" menüsünde eski adıyla bulur (§2.2).
  3. *Kişi verisi:* eğitim, dil, akademik görev, idari görev, akademi dışı deneyim, uzmanlık alanları form değil kişi modülü verisidir.
  4. *Kapsam dışı:* akademik teşvik (K19).
- **Saklama tektir.** Aynı çekirdek türdeki (CoreKind) tipler aynı tabloda durur: bütün yayın tipleri `publication`, proje ve hibe/sözleşme `cv_record` (PROJECT) vb. Bir yayın tipi `sourceMapping.publicationTypes` ile kanonik `publication_type` kodlarına bağlanır; **her kod tam bir tipe aittir** (MAW'dan gelen eser doğru tipe düşer), `core:other_publication` tek yedek tiptir.
- **Bir form içinde iki alan aynı bilgiyi tutmaz.** Çekirdek alanın kopyası olan ek alan yoktur (anahtar ve anlam düzeyinde test edilir). Bir formun kullanmadığı çekirdek alanlar gizlidir (silinemez); tarih bilgisi ya `year` ya `publication_date` olarak görünür, ikisi birden görünmez.
- **Değer olarak kod.** Bütün seçimler referans listesinden kod saklar. rdl-sis seçimlerinin seçenekleri kod olarak korunmuştur; aynı seçenek kümesini kullanan alanlar aynı listeyi paylaşır, iki liste aynı kod kümesini taşımaz. Kanonik bir listenin alt kümesi olan kopya listeler kaldırılmıştır (`publication_type_journal` …, `geo_scope`, `award_type_award`, `thesis_degree_level`, `thesis_supervision_role` …); alan kanonik listeye bağlanır, daraltma motorun `allowedCodes` özelliğine bırakılır (§6).
- **Çeyrek dilim kullanıcı alanı değildir.** Dergi çeyrek dilimleri ve metrikler MAW'dan, kaynak ve yıl bilgisiyle gelir. Kullanıcı yalnız tarandığı dizinleri beyan eder (`indexes`, `publication_index` MANUAL).
- **Tarih hassasiyeti** (`precision`) asgari hassasiyettir: `year` alanı "2024", "2024-05" ve "2024-05-17" değerlerinin hepsini kabul eder. Projeler `month`, diğerleri `year` kullanır.
- **Etiketler** tr/en/az: Türkçe akademik kullanım, İngiliz akademik İngilizcesi (encyclopaedia, licence, programme), Latin alfabeli resmî Azerbaycan dili (məqalə, monoqrafiya, dərslik, tezis/məruzə, ensiklopediya məqaləsi, rəy, ekspert rəyi, preprint, tərcümə, dissertasiya; abstract = annotasiya, retraction = geri çağırılma). Uydurma çeviri yerine özgün terim + açıklama tercih edilir ("Ön baskı (preprint)").

## 2. Kayıt tipleri

`groupCode` rdl-sis'in kullanıcıya gösterdiği bölümleri (Yayınlar, Projeler ve Tasarımlar, Fikri Haklar, Bilimsel Faaliyetler, Başarılar, Bilimsel Veri ve Paylaşım, Sanat Eserleri, Kurumsal İtibar, Eğitim, Akademik Deneyim) aynen yeniden kurar. Grup adları ve sırası `record_group` referans listesindedir (kod = `groupCode`, `meta.sortOrder`); bir tipin grup içi sırası rdl-sis'teki sırayı izler. rdl-sis'te bölümü dosyasından farklı olan kategoriler bölümüne göre yerleşir (`thesis_advisory`, `research_assignment`, `research_education_infra` → Akademik deneyim).

| Grup (`groupCode`) | Tip sayısı |
|---|---|
| Yayınlar / Publications / Nəşrlər (`publications`) | 21 |
| Projeler ve tasarımlar / Projects and designs / Layihələr və dizayn işləri (`projects`) | 5 |
| Fikri ve sınai haklar / Intellectual property / Əqli mülkiyyət (`intellectual_property`) | 6 |
| Bilimsel faaliyetler / Scholarly activities / Elmi fəaliyyət (`scientific_activities`) | 20 |
| Başarılar / Achievements / Nailiyyətlər (`achievements`) | 4 |
| Bilimsel veri ve paylaşım / Research data and software / Elmi məlumatlar və proqram təminatı (`scientific_data`) | 1 |
| Sanat eserleri / Artistic works / İncəsənət əsərləri (`art_works`) | 4 |
| Kurumsal itibar / Institutional reputation / Təşkilatın nüfuzu (`institutional_reputation`) | 6 |
| Eğitim / Education / Təhsil (`education`) | 2 |
| Akademik deneyim / Academic experience / Akademik təcrübə (`professional_experience`) | 14 |
| **Toplam** | **83** (TR 82, AZ 83) |


#### Yayınlar (`publications`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:journal_article` | PUBLICATION | Makale / Journal article / Məqalə | `pub_article`, `pub_retracted_article` | `core:article`, `core:review` |
| `core:book` | PUBLICATION | Kitap / Book / Kitab | `pub_book` | `core:book`, `core:edited_book` |
| `core:bulletin` | PUBLICATION | Bülten / Bulletin / Bülleten | `pub_bulletin` | `core:bulletin` |
| `core:book_chapter` | PUBLICATION | Kitap bölümü / Book chapter / Kitabda fəsil | `pub_book_chapter` | `core:book_chapter` |
| `core:test_report` | PUBLICATION | Şirket test raporu / Company test report / Şirkət sınaq hesabatı | `pub_company_test_report` | `core:test_report` |
| `core:conference_paper` | PUBLICATION | Konferans bildirisi / Conference paper / Konfrans məruzəsi | `pub_conference_paper` | `core:conference_paper` |
| `core:corrigendum` | PUBLICATION | Düzeltme (corrigendum) / Corrigendum / Düzəliş (korrigendum) | `pub_corrigendum` | `core:corrigendum` |
| `core:dataset` | PUBLICATION | Veri seti / Dataset / Verilənlər toplusu | `pub_dataset`, `datasets` | `core:dataset` |
| `core:editorial_material` | PUBLICATION | Editöryal materyal / Editorial material / Redaksiya materialı | `pub_editorial_material` | `core:editorial` |
| `core:encyclopedia` | PUBLICATION | Ansiklopedi / Encyclopaedia / Ensiklopediya | `pub_encyclopedia` | `core:encyclopedia` |
| `core:expert_report` | PUBLICATION | Uzmanlık raporu / Expert report / Ekspert rəyi | `pub_expert_report` | `core:expert_report` |
| `core:expert_witness_report` | PUBLICATION | Bilirkişi raporu / Expert witness report / Məhkəmə-ekspert rəyi | `pub_expertise_report` | `core:expert_witness_report` |
| `core:letter` | PUBLICATION | Mektup / Letter / Məktub | `pub_letter` | `core:letter` |
| `core:poster` | PUBLICATION | Poster / Poster / Poster məruzəsi | `pub_poster` | `core:poster` |
| `core:preprint` | PUBLICATION | Ön baskı (preprint) / Preprint / Preprint | `pub_preprint` | `core:preprint` |
| `core:report` | PUBLICATION | Rapor / Report / Hesabat | `pub_report` | `core:report` |
| `core:encyclopedia_entry` | PUBLICATION | Ansiklopedi maddesi / Encyclopaedia entry / Ensiklopediya məqaləsi | `pub_section_in_encyclopedia` | `core:encyclopedia_entry` |
| `core:teaching_document` | PUBLICATION | Ders kitabı / ders notu / Teaching material / Dərs vəsaiti / mühazirə mətni | `pub_teaching_document` | `core:teaching_material` |
| `core:thesis` | PUBLICATION | Tez / Thesis / Dissertasiya | `pub_thesis` | `core:thesis` |
| `core:translation` | PUBLICATION | Çeviri / Translation / Tərcümə | `pub_translator` | `core:translation` |
| `core:other_publication` | PUBLICATION | Diğer yayın / Other publication / Digər nəşr | `open_access` | `core:other` |

#### Projeler ve tasarımlar (`projects`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:project` | PROJECT | Proje / Project / Layihə | `projects`, `pub_research_project` |  |
| `core:design_restoration` | ACTIVITY | Tasarım ve restorasyon / Design and restoration / Dizayn və bərpa | `design_restoration` |  |
| `core:grant_contract` | PROJECT | Hibe ve sözleşme / Grant or contract / Qrant və müqavilə | `grants_contracts` |  |
| `core:excavation` | ACTIVITY | Kazı ve yüzey araştırması / Excavation and surface survey / Arxeoloji qazıntı və yerüstü kəşfiyyat | `excavation` |  |
| `core:student_project` | SUPERVISION | Öğrenci projesi / Student project / Tələbə layihəsi | `student_projects` |  |

#### Fikri ve sınai haklar (`intellectual_property`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:patent` | INTELLECTUAL_PROPERTY | Patent / Patent / Patent | `patents`, `pub_intellectual_property` |  |
| `core:utility_model` | INTELLECTUAL_PROPERTY | Faydalı model / Utility model / Faydalı model | `utility_models` |  |
| `core:industrial_design` | INTELLECTUAL_PROPERTY | Endüstriyel tasarım / Industrial design / Sənaye nümunəsi | `industrial_designs` |  |
| `core:trademark` | INTELLECTUAL_PROPERTY | Marka tescili / Trademark registration / Əmtəə nişanının qeydiyyatı | `trademarks` |  |
| `core:copyright_work` | INTELLECTUAL_PROPERTY | Bilimsel ve edebî eser tescili / Copyright registration of works / Elmi və ədəbi əsərlərin qeydiyyatı | `literary_works` |  |
| `core:other_intellectual_property` | INTELLECTUAL_PROPERTY | Diğer fikri mülkiyet / Other intellectual property / Digər əqli mülkiyyət | `pub_intellectual_property` «Diğer» seçeneği |  |

#### Bilimsel faaliyetler (`scientific_activities`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:jury_membership` | ACTIVITY | Jüri üyeliği / Jury membership / Münsiflər heyəti üzvlüyü | `jury_memberships` |  |
| `core:society_membership` | ACTIVITY | Bilimsel kuruluşlardaki üyelik ve görevler / Membership of scholarly bodies / Elmi qurumlarda üzvlük və vəzifələr | `society_memberships` |  |
| `core:journal_editorship` | ACTIVITY | Dergi görevi (editörlük) / Journal editorial role / Jurnalda redaktorluq vəzifəsi | `editorial_journal` |  |
| `core:book_editorship` | ACTIVITY | Kitap görevi (editörlük) / Book editorial role / Kitabda redaktorluq vəzifəsi | `editorial_book` |  |
| `core:conference_editorship` | ACTIVITY | Konferans görevi / Conference role / Konfransda vəzifə | `editorial_conference` |  |
| `core:invited_talk` | ACTIVITY | Davetli konuşma / Invited talk / Dəvətli məruzə | `invited_talks` |  |
| `core:conference_activity` | ACTIVITY | Konferans etkinliği / Conference participation / Konfransda iştirak | `conference_activities` |  |
| `core:journal_peer_review` | ACTIVITY | Bilimsel dergi hakemliği / Peer review for journals / Elmi jurnallarda rəyçilik | `referee_scientific_journals` |  |
| `core:project_evaluation` | ACTIVITY | Bilimsel proje değerlendiriciliği / Research proposal evaluation / Elmi layihələrin qiymətləndirilməsi | `scientific_project_evaluator` |  |
| `core:scientific_consultancy` | ACTIVITY | Bilimsel danışmanlık / Scientific consultancy / Elmi məsləhətçilik | `scientific_consultancy` |  |
| `core:event_organisation_duty` | ACTIVITY | Etkinlik organizasyonundaki görev / Event organisation role / Tədbirin təşkilində vəzifə | `event_tasks` |  |
| `core:research_group_membership` | ACTIVITY | Araştırma grubu üyeliği / Research group membership / Tədqiqat qrupunda üzvlük | `research_group_memberships` |  |
| `core:academic_mobility` | ACTIVITY | Akademik dolaşım (hareketlilik) / Academic mobility / Akademik mobillik | `academic_mobility` |  |
| `core:ethics_review` | ACTIVITY | Etik değerlendirme hakemliği / Ethics review / Etik qiymətləndirmə | `ethical_evaluations_referee` |  |
| `core:entrepreneurship` | ACTIVITY | Girişimcilik faaliyeti / Entrepreneurship / Sahibkarlıq fəaliyyəti | `entrepreneurship_activities` |  |
| `core:coaching` | ACTIVITY | Antrenörlük görevi / Coaching / Məşqçilik | `coaching_duties` |  |
| `core:sports_refereeing` | ACTIVITY | Sportif faaliyetlerde hakemlik / Sports officiating / İdman yarışlarında hakimlik | `sports_referee` |  |
| `core:panel` | ACTIVITY | Panel / Panel / Panel | `panel` |  |
| `core:education_seminar` | ACTIVITY | Eğitim semineri / Training seminar / Təlim seminarı | `education_seminar` |  |
| `az:dissertation_council` | ACTIVITY | Dissertasiya şurası üyeliği / Dissertation council membership / Dissertasiya şurasında üzvlük | — (yalnız AZ) |  |

#### Başarılar (`achievements`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:award` | AWARD | Ödül ve onur / Award or honour / Mükafat və fəxri ad | `awards` |  |
| `core:scholarship` | AWARD | Burs ve hibe / Scholarship, fellowship or grant / Təqaüd və qrant | `scholarships` |  |
| `core:media_coverage` | ACTIVITY | Medya yansıması / Media coverage / Media çıxışı | `media_coverage` |  |
| `core:certificate_of_appreciation` | AWARD | Teşekkür ve takdir belgesi / Certificate of appreciation / Təşəkkürnamə və fəxri fərman | `certificates_of_appreciation` |  |

#### Bilimsel veri ve paylaşım (`scientific_data`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:software` | PUBLICATION | Yazılım / Software / Proqram təminatı | `software` | `core:software` |

#### Sanat eserleri (`art_works`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:exhibition` | ACTIVITY | Sergi / Exhibition / Sərgi | `exhibitions`, `exhibition` |  |
| `core:performance` | ACTIVITY | Performans ve konser / Performance or concert / İfa və konsert | `performances` |  |
| `core:film_video` | ACTIVITY | Film ve video / Film or video / Film və video | `film_video` |  |
| `core:visual_artwork` | ACTIVITY | Görsel sanat eseri / Visual artwork / Təsviri sənət əsəri | `visual_arts` |  |

#### Kurumsal itibar (`institutional_reputation`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:international_activity` | ACTIVITY | Uluslararası faaliyet / International activity / Beynəlxalq fəaliyyət | `international_activities` |  |
| `core:social_contribution` | ACTIVITY | Sosyal katkı / Social contribution / İctimai töhfə | `social_contribution` |  |
| `core:industry_collaboration` | ACTIVITY | Sanayi iş birliği / Industry collaboration / Sənaye ilə əməkdaşlıq | `industry_collaborations` |  |
| `core:university_representation` | ACTIVITY | Üniversite temsilciliği / University representation / Universitetin təmsil edilməsi | `university_representation` |  |
| `core:community_service` | ACTIVITY | Topluma hizmet faaliyeti / Community service / İctimaiyyətə xidmət fəaliyyəti | `community_service` |  |
| `core:quality_accreditation` | ACTIVITY | Kalite ve akreditasyon / Quality assurance and accreditation / Keyfiyyət təminatı və akkreditasiya | `quality_accreditation` |  |

#### Eğitim (`education`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:certification` | ACTIVITY | Sertifika, lisans ve atölye / Certificate, licence or workshop / Sertifikat, lisenziya və vorkşop | `certifications` |  |
| `core:postdoctoral_research` | ACTIVITY | Doktora sonrası araştırma / Postdoctoral research / Postdoktorantura tədqiqatı | `postdoc_research` |  |

#### Akademik deneyim (`professional_experience`)

| Kod | Çekirdek | Ad (tr / en / az) | rdl-sis kaynakları | `publication_type` |
|---|---|---|---|---|
| `core:thesis_supervision` | SUPERVISION | Tez danışmanlığı / Thesis supervision / Dissertasiya rəhbərliyi | `thesis_advisory` |  |
| `core:research_assignment` | ACTIVITY | Araştırma görevlendirmesi / Research assignment / Elmi ezamiyyət | `research_assignment` |  |
| `core:course_taught` | TEACHING | Verilen ders / Course taught / Tədris olunan fənn | `courses_taught` |  |
| `core:clinical_field_training` | ACTIVITY | Klinik ve saha eğitimi / Clinical or field training / Klinik və sahə təlimi | `clinical_training` |  |
| `core:training_delivered` | ACTIVITY | Verilen kurs ve eğitim / Course or training delivered / Keçirilmiş kurs və təlim | `taught_courses_training` |  |
| `core:research_infrastructure` | ACTIVITY | Araştırma altyapısı kurulumu / Research infrastructure establishment / Tədqiqat infrastrukturunun yaradılması | `research_infra` |  |
| `core:education_infrastructure` | ACTIVITY | Eğitim altyapısı kurulumu / Teaching infrastructure establishment / Tədris infrastrukturunun yaradılması | `education_infra` |  |
| `core:research_education_infrastructure` | ACTIVITY | Araştırma ve eğitim altyapısı / Research and teaching infrastructure / Tədqiqat və tədris infrastrukturu | `research_education_infra` |  |
| `core:mentoring` | SUPERVISION | Öğrenci mentorluğu / Student mentoring / Tələbə mentorluğu | `mentoring` |  |
| `core:non_thesis_advising` | SUPERVISION | Lisansüstü öğrenci danışmanlığı (tezsiz) / Graduate student advising (non-thesis) / Magistrantlara rəhbərlik (dissertasiyasız) | `graduate_student_advising_non_thesis` |  |
| `core:designed_course` | ACTIVITY | Tasarlanan ders / Course designed / Hazırlanmış fənn | `designed_courses` |  |
| `core:designed_programme` | ACTIVITY | Tasarlanan program / Programme designed / Hazırlanmış proqram | `designed_programs` |  |
| `core:programme_improvement` | ACTIVITY | Program iyileştirme faaliyeti / Programme improvement activity / Proqramın təkmilləşdirilməsi | `program_improvement` |  |
| `core:designed_training` | ACTIVITY | Tasarlanan kurs ve eğitim / Course or training designed / Hazırlanmış kurs və təlim | `designed_courses_training` |  |

**Sayılar (önce → sonra):** PUBLICATION 8 → 22 (21 yayın + yazılım) · PROJECT 1 → 2 · INTELLECTUAL_PROPERTY 1 → 6 · SUPERVISION 2 → 4 · TEACHING 1 → 1 · AWARD 2 → 3 · ACTIVITY 21 (+1 AZ) → 44 (+1 AZ). TR profili 36 → **82**, AZ profili 37 → **83** tip. `catalog/forms/tr/` bilinçli olarak boştur (Türkiye'ye özgü ihtiyaçlar `tr:` kodlu liste öğeleriyle karşılanır).

### 2.1 MAW ve kanonik eser türü (`sourceMapping`)

Her yayın tipi, kanonik `publication_type` listesinden **kendi** kodlarını taşır; bir kod iki tipte bulunamaz (`CatalogInstallTest`). MAW eşlemesi (`MawPublicationMapper`: article, review, conference_paper, book, book_chapter, editorial, letter, erratum→corrigendum, data_paper→dataset, preprint, thesis, other) bu kodları üretir; eser `FormService.recordTypeForPublicationType` ile tipine düşer.

| Tip | `publication_type` kodları | COAR (yeni kodlar) |
|---|---|---|
| `core:journal_article` | `core:article`, `core:review` | |
| `core:book` | `core:book`, `core:edited_book` | |
| `core:bulletin` | `core:bulletin` (yeni) | `c_1843` (other) |
| `core:book_chapter` | `core:book_chapter` | |
| `core:test_report` | `core:test_report` (yeni) | `c_93fc` (report) |
| `core:conference_paper` | `core:conference_paper` | |
| `core:corrigendum` | `core:corrigendum` | |
| `core:dataset` | `core:dataset` | |
| `core:editorial_material` | `core:editorial` (V7; ayrı `editorial_material` kodu açılmadı, MAW `editorial` zaten buna eşleniyor) | |
| `core:encyclopedia` | `core:encyclopedia` (yeni) | `c_2f33` (book) |
| `core:expert_report` | `core:expert_report` (yeni) | `c_93fc` |
| `core:expert_witness_report` | `core:expert_witness_report` (yeni) | `c_93fc` |
| `core:letter` | `core:letter` | |
| `core:poster` | `core:poster` | |
| `core:preprint` | `core:preprint` | |
| `core:report` | `core:report` | |
| `core:encyclopedia_entry` | `core:encyclopedia_entry` | |
| `core:teaching_document` | `core:teaching_material` (katalog) | `c_e059` (learning object) |
| `core:thesis` | `core:thesis` | |
| `core:translation` | `core:translation` | |
| `core:software` | `core:software` | |
| `core:other_publication` (**yedek**, `fallback: true`) | `core:other` | |

Flyway (V7) ile gelen kodların `meta.coar` değeri yoktur; katalog yalnız ekleme yaptığı için bu kodların meta'sı bir Flyway göçüyle tamamlanmalıdır (§6). MAW'ın `patent` türü bugün `core:other`'a, dolayısıyla `core:other_publication`'a düşer (§6).

### 2.2 Eski adla erişim: ekleme menüsü kısayolları ve filtreler (`sourceMapping.legacyAliases`)

Kılık değiştirmiş kategoriler ayrı saklama tipi değildir; kullanıcı yine de eski adı görür. Bu, tipin `sourceMapping.legacyAliases` dizisinde makinece okunur biçimde tanımlıdır (form motoru bu anahtarı okumaz; web için veri):

| Eski kategori | Kısayolun bağlı olduğu tip | Davranış |
|---|---|---|
| `pub_retracted_article` "Geri çekilmiş makale" | `core:journal_article` | Menüde *Yayınlar* altında ayrı satır. Makale formunu `preset: {publication_type: core:article, retracted: true}` ile açar, `openSection: retraction` bölümünü açık getirir. Listede "Geri çekilmiş" filtresi: `publication.is_retracted` **veya** `extra.retracted = true` **veya** `RETRACTION_OF` ilişkisi (analitik `ProjectionSql.RETRACTED` ile aynı kural). Geri çekme bildirimi kayıtlıysa CV'deki ilişki düzenleyicisiyle `RETRACTION_OF` olarak bağlanır. |
| `pub_intellectual_property` "Fikri mülkiyet" | `core:patent` (`chooser`) | Menüde *Yayınlar* altında; tıklanınca beş fikri mülkiyet tipinden biri seçtirilir. |
| `pub_research_project` "Araştırma projesi" | `core:project` | Menüde *Yayınlar* altında; proje formunu açar. |
| `open_access` "Açık erişim kaynakları" | `core:other_publication` (`chooser`) | Menüde *Bilimsel veri* altında; makale / veri seti / yazılım / ders materyali / diğer seçtirilir, `open_access: core:open_unspecified` önceden doldurulur. Listede açık erişim filtresi (`open_access_status.meta.open = true`). |
| `datasets` "Veri setleri (açık veri)" | `core:dataset` | Menüde *Bilimsel veri* altında ikinci giriş (tip *Yayınlar* grubundadır). |

## 3. Eski kategori → yeni kayıt tipi (93 kategori)

Karar sütunu: *tip* = kategorinin kendi tipi; *birleşti (kopya)* = anlamca aynı başka bir kategoriyle tek tip; *yönlendirme* = kılık değiştirmiş başka alan (§1); *kişi modülü*; *kapsam dışı*. "×2" kategorinin rdl-sis'te iki dosyada bayt bayt aynı tanımlandığını gösterir (11 kopya; kopyalar asıl tanımla aynı yere gider). Alan düzeyindeki eşleme `catalog/coverage/rdlsis-field-coverage.json` dosyasındadır (§3.1).

| # | rdl-sis kategorisi (bölüm) | Karar | Hedef | Not |
|---|---|---|---|---|
| 1 | `awards` (ACHIEVEMENTS) | tip | `type:core:award` | `role` → `award_type`; `recipient_count` alanı korunur. |
| 2 | `scholarships` (ACHIEVEMENTS) | tip | `type:core:scholarship` | `role` → `award_type` (burs/hibe türleri). |
| 3 | `media_coverage` (ACHIEVEMENTS) | tip | `type:core:media_coverage` |  |
| 4 | `certificates_of_appreciation` (ACHIEVEMENTS) | tip | `type:core:certificate_of_appreciation` | `role` → `award_type` (teşekkür belgesi türleri). |
| 5 | `exhibitions` (ART_WORKS) ×2 | tip | `type:core:exhibition` |  |
| 6 | `performances` (ART_WORKS) ×2 | tip | `type:core:performance` |  |
| 7 | `film_video` (ART_WORKS) ×2 | tip | `type:core:film_video` |  |
| 8 | `visual_arts` (ART_WORKS) ×2 | tip | `type:core:visual_artwork` |  |
| 9 | `education` (EDUCATION) | kişi modülü | `people` | `degree`; fakülte, bölüm, başlangıç, tez durumu, danışman için kolon yok (§6). |
| 10 | `languages` (EDUCATION) | kişi modülü | `people` | `language_skill` (V13); `exam_period` için kolon yok. Göç aracı henüz taşımıyor. |
| 11 | `certifications` (EDUCATION) | tip | `type:core:certification` |  |
| 12 | `postdoc_research` (EDUCATION) | tip | `type:core:postdoctoral_research` |  |
| 13 | `international_activities` (INSTITUTIONAL_REPUTATION) ×2 | tip | `type:core:international_activity` |  |
| 14 | `social_contribution` (INSTITUTIONAL_REPUTATION) ×2 | tip | `type:core:social_contribution` |  |
| 15 | `industry_collaborations` (INSTITUTIONAL_REPUTATION) ×2 | tip | `type:core:industry_collaboration` |  |
| 16 | `university_representation` (INSTITUTIONAL_REPUTATION) ×2 | tip | `type:core:university_representation` |  |
| 17 | `community_service` (INSTITUTIONAL_REPUTATION) ×2 | tip | `type:core:community_service` |  |
| 18 | `quality_accreditation` (INSTITUTIONAL_REPUTATION) ×2 | tip | `type:core:quality_accreditation` |  |
| 19 | `patents` (INTELLECTUAL_PROPERTY) | tip | `type:core:patent` | `examined` dışlandı (6769 s. Kanun). |
| 20 | `utility_models` (INTELLECTUAL_PROPERTY) | tip | `type:core:utility_model` |  |
| 21 | `industrial_designs` (INTELLECTUAL_PROPERTY) | tip | `type:core:industrial_design` |  |
| 22 | `trademarks` (INTELLECTUAL_PROPERTY) | tip | `type:core:trademark` |  |
| 23 | `literary_works` (INTELLECTUAL_PROPERTY) | tip | `type:core:copyright_work` |  |
| 24 | `academic_incentive` (ONLINE_PROCESSING) ×2 | kapsam dışı | `excluded:incentive_k19` | PLAN K19. |
| 25 | `academic_appointments` (PROFESSIONAL_EXPERIENCE) | kişi modülü | `people` | Kendi kurumu → `affiliation`, başka kurum → `employment_history`; kadro türü ve uzmanlık için kolon yok. |
| 26 | `admin_experience` (PROFESSIONAL_EXPERIENCE) | kişi modülü | `people` | `admin_appointment`; ülke ve kurum türü için kolon yok. |
| 27 | `non_academic_experience` (PROFESSIONAL_EXPERIENCE) | kişi modülü | `people` | `employment_history` (V13); birim, görev kategorisi, açıklama, 'üniversitedeyken' için kolon yok. Göç aracı henüz taşımıyor. |
| 28 | `courses_taught` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:course_taught` | `year` → `academic_year`; `weekly_hours` → `weekly_theory_hours`. |
| 29 | `clinical_training` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:clinical_field_training` |  |
| 30 | `taught_courses_training` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:training_delivered` |  |
| 31 | `research_infra` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:research_infrastructure` |  |
| 32 | `education_infra` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:education_infrastructure` |  |
| 33 | `mentoring` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:mentoring` |  |
| 34 | `graduate_student_advising_non_thesis` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:non_thesis_advising` |  |
| 35 | `designed_courses` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:designed_course` |  |
| 36 | `designed_programs` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:designed_programme` |  |
| 37 | `program_improvement` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:programme_improvement` |  |
| 38 | `designed_courses_training` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:designed_training` |  |
| 39 | `projects` (PROJECTS) | tip | `type:core:project` | `program_code` (teşvik sınıfı) dışlandı (K19); `program` → `programme` (kodlu). |
| 40 | `design_restoration` (PROJECTS) | tip | `type:core:design_restoration` |  |
| 41 | `grants_contracts` (PROJECTS) | tip | `type:core:grant_contract` | Ayrı form, PROJECT çekirdeği: projelerle aynı saklama ve istatistik (D3 tekrarlanmaz). |
| 42 | `excavation` (PROJECTS) | tip | `type:core:excavation` |  |
| 43 | `student_projects` (PROJECTS) | tip | `type:core:student_project` |  |
| 44 | `research_education_infra` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:research_education_infrastructure` |  |
| 45 | `pub_article` (PUBLICATIONS) | tip | `type:core:journal_article` | `quartile` dışlandı (MAW); `index` → `indexes`. |
| 46 | `pub_book` (PUBLICATIONS) | tip | `type:core:book` |  |
| 47 | `pub_book_chapter` (PUBLICATIONS) | tip | `type:core:book_chapter` |  |
| 48 | `pub_bulletin` (PUBLICATIONS) | tip | `type:core:bulletin` |  |
| 49 | `pub_company_test_report` (PUBLICATIONS) | tip | `type:core:test_report` |  |
| 50 | `pub_conference_paper` (PUBLICATIONS) | tip | `type:core:conference_paper` | `presentation_type` → kodlu liste; `conference_type` → `scope`. |
| 51 | `pub_corrigendum` (PUBLICATIONS) | tip | `type:core:corrigendum` | `original_publication` → `CORRECTION_OF` ilişkisi. |
| 52 | `pub_dataset` (PUBLICATIONS) | tip | `type:core:dataset` |  |
| 53 | `pub_editorial_material` (PUBLICATIONS) | tip | `type:core:editorial_material` | `type` (18 WoS alt türü) → `editorial_material_type`. |
| 54 | `pub_encyclopedia` (PUBLICATIONS) | tip | `type:core:encyclopedia` |  |
| 55 | `pub_expert_report` (PUBLICATIONS) | tip | `type:core:expert_report` | `pub_expertise_report` ile alanları aynı ama belge türü farklı → ayrı tip. |
| 56 | `pub_expertise_report` (PUBLICATIONS) | tip | `type:core:expert_witness_report` | Bilirkişi raporu; `pub_expert_report` ile alanları aynı ama hukuki niteliği farklı → ayrı tip. |
| 57 | `pub_intellectual_property` (PUBLICATIONS) | yönlendirme | `type:core:patent` | Yayın değil: `registration_type`'a göre patent / faydalı model / endüstriyel tasarım / eser tescili / diğer fikri mülkiyet. |
| 58 | `pub_letter` (PUBLICATIONS) | tip | `type:core:letter` | `type` (8 seçenek) → `letter_type`. |
| 59 | `pub_poster` (PUBLICATIONS) | tip | `type:core:poster` |  |
| 60 | `pub_preprint` (PUBLICATIONS) | tip | `type:core:preprint` | `related_article` → `VERSION_OF` ilişkisi. |
| 61 | `pub_report` (PUBLICATIONS) | tip | `type:core:report` |  |
| 62 | `pub_research_project` (PUBLICATIONS) | yönlendirme | `type:core:project` | Yayın değil: `core:project` (tek proje saklaması, D3). `is_completed` → `status`, `organization` → `funder`. |
| 63 | `pub_retracted_article` (PUBLICATIONS) | yönlendirme | `type:core:journal_article` | Geri çekme tür değil, makalenin durumudur: `retracted = true` (+ bildirim kayıtlıysa `RETRACTION_OF`); ekleme menüsü kısayolu ve liste filtresi (§2.2). `quartile` dışlandı (MAW). |
| 64 | `pub_section_in_encyclopedia` (PUBLICATIONS) | tip | `type:core:encyclopedia_entry` |  |
| 65 | `pub_teaching_document` (PUBLICATIONS) | tip | `type:core:teaching_document` |  |
| 66 | `pub_thesis` (PUBLICATIONS) | tip | `type:core:thesis` | `month` + `year` → `publication_date`; `degree` → `degree_level`. |
| 67 | `pub_translator` (PUBLICATIONS) | tip | `type:core:translation` | `type` (22 seçenek) → `original_work_type` (`publication_type` listesi). |
| 68 | `research_assignment` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:research_assignment` |  |
| 69 | `thesis_advisory` (PROFESSIONAL_EXPERIENCE) | tip | `type:core:thesis_supervision` | `position`: `second_advisor` = `co_advisor` (ikinci tez danışmanı = eş danışman, tek kod); `degree` → `degree_level`. |
| 70 | `jury_memberships` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:jury_membership` |  |
| 71 | `research_areas_activity` (SCIENTIFIC_ACTIVITIES) | kişi modülü | `people` | Kişi modülü boşluğu: uzmanlık alanları tablosu yok (T4). |
| 72 | `society_memberships` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:society_membership` |  |
| 73 | `editorial_journal` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:journal_editorship` |  |
| 74 | `editorial_book` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:book_editorship` |  |
| 75 | `editorial_conference` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:conference_editorship` |  |
| 76 | `invited_talks` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:invited_talk` |  |
| 77 | `conference_activities` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:conference_activity` |  |
| 78 | `referee_scientific_journals` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:journal_peer_review` | `year` + `month` → `period`. |
| 79 | `scientific_project_evaluator` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:project_evaluation` |  |
| 80 | `scientific_consultancy` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:scientific_consultancy` |  |
| 81 | `event_tasks` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:event_organisation_duty` |  |
| 82 | `research_group_memberships` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:research_group_membership` |  |
| 83 | `academic_mobility` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:academic_mobility` | `role` → `mobility_type`. |
| 84 | `ethical_evaluations_referee` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:ethics_review` |  |
| 85 | `entrepreneurship_activities` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:entrepreneurship` |  |
| 86 | `coaching_duties` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:coaching` |  |
| 87 | `sports_referee` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:sports_refereeing` | `role` (müsabaka düzeyi) → `refereeing_level`. |
| 88 | `panel` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:panel` |  |
| 89 | `exhibition` (SCIENTIFIC_ACTIVITIES) | birleşti (kopya) | `type:core:exhibition` | `exhibitions` ile aynı şey → tek tip; `role` → `exhibition_role`, `exhibitions.type` → `exhibition_type`. |
| 90 | `education_seminar` (SCIENTIFIC_ACTIVITIES) | tip | `type:core:education_seminar` |  |
| 91 | `datasets` (SCIENTIFIC_DATA) | birleşti (kopya) | `type:core:dataset` | `pub_dataset` ile aynı şey (rdl-sis iki bölümde listeliyordu) → tek tip; `description` → `abstract`. |
| 92 | `software` (SCIENTIFIC_DATA) | tip | `type:core:software` |  |
| 93 | `open_access` (SCIENTIFIC_DATA) | yönlendirme | `type:core:other_publication` | Açık erişim tür değil, özelliktir: `type`'a göre makale / veri seti / yazılım / ders materyali, aksi halde diğer yayın; `open_access = core:open_unspecified`. |

**Ayrılan gruplar ve gerekçesi** (0.1'de tek tipte toplanmışlardı; rdl-sis'te ayrı kategoriydiler ve aynı şey değiller): fikri mülkiyet (patent / faydalı model / endüstriyel tasarım / marka / eser tescili — aynı INTELLECTUAL_PROPERTY saklaması, `ip_type` çekirdek alanı tip başına sabit); altyapı (araştırma / eğitim / araştırma-eğitim); müfredat (tasarlanan ders / program / program iyileştirme / kurs-eğitim); editörlük (dergi / kitap / konferans görevi); konferans etkinlikleri, panel, eğitim semineri, davetli konuşma, etkinlik organizasyonu görevi; mentorluk / tezsiz danışmanlık / öğrenci projesi; antrenörlük / sportif hakemlik; film-video / görsel sanat / tasarım-restorasyon; ödül / teşekkür belgesi / burs; sosyal katkı / topluma hizmet; üniversite temsilciliği / kalite-akreditasyon; araştırma görevlendirmesi / akademik dolaşım / doktora sonrası araştırma; bilimsel danışmanlık / sanayi iş birliği; proje değerlendiriciliği / etik değerlendirme; uzmanlık raporu / bilirkişi raporu (rdl-sis'te alanları bayt bayt aynıdır ama kullanıcıya iki ayrı belge türü olarak sunulmuştu; hukuki niteliği farklıdır).

**Hibeler ve sözleşmeler** (`grants_contracts`): denetim D3 (üç proje kategorisini puanlama ve istatistik farklı yerlerden okuyordu) saklama düzeyinde çözülür — `core:grant_contract` PROJECT çekirdeğinde, projelerle aynı tabloda ve aynı istatistikte durur; kullanıcıya tanıdığı ayrı form sunulur. Lider isterse tek satırla `core:project`'e yönlendirilebilir (göç haritası ve kapsam dosyası birlikte değişir).

### 3.1 Alan kapsamı (`catalog/coverage/rdlsis-field-coverage.json`)

93 kategori × 732 alanın her biri bir hedefe sahiptir; eşlenmemiş alan yoktur (test edilir).

| Hedef | Alan sayısı |
|---|---|
| `type:<tip>.<alan>` (form alanı; `core: true` çekirdek kolon) | 649 |
| `relation:<KIND>` (`publication_relation`: düzeltme → `CORRECTION_OF`, ön baskı → `VERSION_OF`) | 2 |
| `people:<tablo>.<kolon>` (kişi modülü; mevcut kolon) | 32 |
| `people:…` + `peopleGap: true` (kişi modülünde henüz kolon yok, §6) | 17 |
| `excluded:duplicate_of_core` (rdl-sis `sources` rozetleri = kaynak kökeni; Ultra'da sistem verisi: `publication.source`, `field_provenance`, `publication_source_record`) | 23 |
| `excluded:incentive_k19` (akademik teşvik formu ve proje "Program sınıfı (teşvik)") | 6 |
| `excluded:manual_quartile_maw` (makale ve geri çekilen makalede elle çeyrek dilim) | 2 |
| `excluded:examined_abolished_2017` (patent incelemeli/incelemesiz) | 1 |

0.1'de düşürülen `chapter_no`, `bulletin_no`, `section_number`, `references` (kaynakça, tüm yayınlarda), `co_editors`, `recipient_count`, `report_no`, `institution` (raporlar), `company_name`, `instructor`, `activity_type`, `duration`, `proof_file`, `language` ve `references` (araştırma projesi, fikri mülkiyet) artık isteğe bağlı alan olarak vardır.

## 4. Referans listeleri

### 4.1 Flyway listelerinin uzantıları (yalnız yeni öğe)

| Liste | Eklenen öğeler |
|---|---|
| `publication_type` | `core:bulletin`, `core:test_report`, `core:expert_report`, `core:expert_witness_report`, `core:encyclopedia`, `core:teaching_material` (`meta.coar`) |
| `award_type` | rdl-sis ödül türleri (akademik ödül, başarı ödülü, en iyi sunum, fahri doktora, hizmet, seyahat/kongre, burs/onur ödülü), burs/hibe türleri (`meta.scholarship`), teşekkür belgesi türleri (`meta.certificate`) — 22 öğe; üç AWARD tipi aynı kanonik listeyi kullanır |
| `index` | rdl-sis dizin listesinin geri kalanı (SCI, Index Chemicus, CCR, DOAJ, ERIC, EBSCO, MEDLINE, MathSciNet, INSPEC, … "Diğer dizin") — 36 öğe; `Compendex`/`Ei Compendex` tek kod |
| `ip_type` | `core:other` (diğer fikri mülkiyet) |
| `supervision_role` | `core:thesis_committee_member` (`meta.main: false`); az: `az:scientific_consultant` (eski `thesis_supervision_role` ile birleşti — analitik `advisor_main` bu listeden okunur) |
| `open_access_status` | `core:open_unspecified` (açık erişim, türü belirtilmemiş; rdl-sis "Açık erişim kaynakları" kayıtları için) |

Flyway listeleri olduğu gibi kullanılır: `language`, `country`, `scope` (geo_scope yerine), `record_status` (proje ve fikri mülkiyet durumu; `project_status`/`ip_status` kopyaları kaldırıldı), `degree_level` (tez düzeyi; `thesis_degree_level` kaldırıldı), `project_type`, `funding_programme`, `role` (gizli rol alanları), `ip_office`, `semester`.

### 4.2 Katalog listeleri

| Liste | Öğe (core + bölge) | Kullanan tipler |
|---|---|---|
| `record_group` (Kayıt grubu) | 10 | — (ekleme menüsü grup adları ve sırası; kod = `groupCode`) |
| `project_role` (Projedeki görev) | 8 | `core:grant_contract`, `core:project` |
| `study_level` (Öğrenim düzeyi (ders ve öğrenci)) | 8 + tr 1 | `core:course_taught`, `core:designed_course`, `core:designed_programme`, `core:designed_training`, `core:mentoring`, `core:non_thesis_advising`, `core:student_project`, `core:training_delivered` |
| `editorial_role` (Editörlük görevi) | 25 | `core:book_editorship`, `core:journal_editorship` |
| `conference_duty_role` (Konferanstaki görev) | 12 | `core:conference_editorship` |
| `event_duty_role` (Etkinlikteki görev) | 4 | `core:event_organisation_duty` |
| `talk_role` (Konuşma türü) | 4 | `core:invited_talk` |
| `conference_activity_role` (Konferanstaki rol) | 2 | `core:conference_activity` |
| `panel_role` (Paneldeki rol) | 6 | `core:panel` |
| `education_seminar_role` (Seminerdeki rol) | 4 | `core:education_seminar` |
| `evaluator_role` (Değerlendirmedeki görev) | 4 | `core:project_evaluation` |
| `ethics_review_role` (Etik kuruldaki görev) | 3 | `core:ethics_review` |
| `research_group_role` (Araştırma grubundaki görev) | 6 | `core:research_group_membership` |
| `academic_mobility_type` (Hareketlilik türü) | 4 + tr 2 | `core:academic_mobility` |
| `coaching_role` (Antrenörlük görevi) | 5 | `core:coaching` |
| `refereeing_level` (Hakemlik yapılan müsabaka düzeyi) | 8 | `core:sports_refereeing` |
| `presentation_type` (Sunum türü) | 3 | `core:conference_paper` |
| `letter_type` (Mektup türü) | 8 | `core:letter` |
| `editorial_material_type` (Editöryal materyal türü) | 18 | `core:editorial_material` |
| `copyright_work_type` (Eser türü) | 3 | `core:copyright_work` |
| `proceedings_format` (Bildirinin yayımlanma biçimi) | 3 | `core:conference_paper` |
| `licence` (Lisans) | 12 | `core:dataset`, `core:software` |
| `awarding_body` (Ödül / burs veren kuruluş) | 10 + tr 6, az 5 | `core:award`, `core:scholarship` |
| `media_type` (Medya türü) | 9 | `core:media_coverage` |
| `exhibition_type` (Sergi türü) | 3 | `core:exhibition` |
| `exhibition_role` (Sergideki rol) | 4 | `core:exhibition` |
| `performance_role` (Performanstaki rol) | 7 | `core:performance` |
| `performance_type` (Performans türü) | 6 | `core:performance` |
| `creative_role` (Eserdeki rol) | 8 | `core:design_restoration`, `core:film_video`, `core:visual_artwork` |
| `film_type` (Film türü) | 5 | `core:film_video` |
| `art_medium` (Teknik) | 27 | `core:visual_artwork` |
| `design_restoration_type` (Çalışma türü) | 3 | `core:design_restoration` |
| `international_activity_type` (Faaliyet türü) | 6 | `core:international_activity` |
| `social_contribution_type` (Faaliyet türü) | 6 | `core:social_contribution` |
| `industry_collaboration_type` (İş birliği türü) | 4 | `core:industry_collaboration` |
| `target_audience` (Hedef kitle) | 15 | `core:community_service` |
| `quality_role` (Kalite ve akreditasyon sürecindeki görev) | 6 | `core:quality_accreditation` |
| `clinical_training_type` (Eğitim türü) | 4 | `core:clinical_field_training` |
| `infrastructure_role` (Altyapıdaki görev) | 5 | `core:education_infrastructure`, `core:research_education_infrastructure`, `core:research_infrastructure` |
| `mentoring_role` (Mentorluk rolü) | 3 | `core:mentoring` |
| `mentoring_type` (Mentorluk türü) | 4 | `core:mentoring` |
| `curriculum_role` (Görev) | 3 | `core:designed_programme`, `core:programme_improvement` |
| `excavation_role` (Kazıdaki görev) | 9 | `core:excavation` |
| `fieldwork_type` (Saha çalışması türü) | 3 | `core:excavation` |
| `certification_type` (Belge türü) | 5 | `core:certification` |
| `thesis_status` (Tez durumu) | 3 | `core:thesis_supervision` |
| `jury_type` (Jüri türü) | 7 + tr 2 | `core:jury_membership` |
| `jury_role` (Jürideki görev) | 4 + az 1 | `core:jury_membership` |
| `membership_role` (Üyelik / görev) | 9 | `core:society_membership` |
| `membership_body_type` (Kuruluş türü) | 7 | `core:society_membership` |
| `entrepreneurship_role` (Girişimdeki görev) | 6 | `core:entrepreneurship` |
| `company_type` (Şirket türü) | 4 | `core:entrepreneurship` |
| `dissertation_council_role` (Şuradaki görev) | 0 + az 4 | `az:dissertation_council` |

Bölgeye özgü öğeler `catalog/reference/{tr,az}/` altında aynı liste koduyla durur ve yalnız o bölge kurulurken eklenir.

### 4.3 Kaldırılan listeler

`publication_type_{journal,book,chapter,conference,thesis,translation,data,other}`, `award_type_award`, `award_type_scholarship`, `geo_scope` (alt küme kopyaları → kanonik liste + `allowedCodes`); `thesis_supervision_role` (`supervision_role` ile aynı kod kümesi), `thesis_degree_level` (`degree_level`), `teaching_level` + `student_level` (→ `study_level`), `project_status` + `ip_status` (`record_status` alt kümeleri), `translated_work_type` (çevrilen eserin türü artık `publication_type` listesine bağlı); 0.1'in sıkıştırma için uydurduğu alt tür listeleri (`artwork_type`, `curriculum_type`, `guidance_type`, `evaluation_type`, `event_type`, `mobility_type`, `outreach_type`, `report_type`, `book_category`, `infrastructure_type`, `professional_development_type`, `training_type`, `scholarly_venue_type`, `organisation_type`, `competition_level`, `course_format` …) — tip ayrımı artık kayıt tipinin kendisidir.

## 5. Bilinçli olarak dışarıda bırakılanlar

| Öğe | Gerekçe |
|---|---|
| `academic_incentive` (+ kopyası) ve projelerde `program_code` "Program sınıfı (teşvik)" | PLAN K19: teşvik, doçentlik ve atama puanları Ultra'da hesaplanmaz. Fon sınıfı `funding_programme.meta.class`'tan türetilir. |
| `quartile` (makale, geri çekilen makale) | Çeyrek dilim MAW'dan kaynak ve yıl bilgisiyle gelir; elle giriş tekrar ve çelişki üretiyordu. |
| `examined` (patent) | İncelemeli/incelemesiz patent ayrımı 6769 sayılı Kanun'la (2017) kalktı. |
| `sources` (tüm yayınlar) | Çekirdek/sistem verisinin tekrarı: rdl-sis'in "Kaynaklar" rozetleri (WoS, Scopus, TR Dizin, OpenAlex…) eserin hangi veri tabanında bulunduğunu gösterir; Ultra'da `publication.source`, `field_provenance` ve `publication_source_record` (MAW) tarafından tutulur. Kullanıcının dizin beyanı `indexes` alanıdır. |
| `education`, `languages`, `academic_appointments`, `admin_experience`, `non_academic_experience`, `research_areas_activity` | Form tipi değil, kişi modülü verisidir (`degree`, `language_skill`, `affiliation`, `admin_appointment`, `employment_history`; uzmanlık alanları için tablo yok — §6). |

## 6. Motor ve uygulama için açık işler

1. **`allowedCodes` (liste alt kümesi) — tamam.** Motor desteği geldi (T5) ve katalog uygulandı. Daraltılan alanlar: `publication_type` (çok kodlu yayın tipleri kendi `sourceMapping.publicationTypes` kodları: makale/derleme, kitap/editörlü kitap), `scope` (bütün yayın tipleri ile etkinlik tipleri `conference_activity`, `event_organisation_duty`, `invited_talk`, `panel`, `exhibition`, `performance`, `education_seminar`, `film_video`, `certification`: ulusal/uluslararası), `record_status` (proje ve hibe sözleşmesi: ongoing/completed/cancelled/applied; fikri mülkiyet tipleri: applied/published/granted/expired/cancelled), `award_type` (ödül: `meta` bayrağı olmayanlar + V7'nin bayraksız kodları, `core:scholarship` hariç; burs: `meta.scholarship` + `core:scholarship`; teşekkür belgesi: `meta.certificate`), `degree_level` (tez ve tez danışmanlığı: master/doctorate/medical_specialty/proficiency_in_art/az:doctor_of_sciences), `study_level` (verilen ders: associate/bachelor/graduate/medical_specialty/doctorate; tasarlanan ders ve program: bachelor/graduate/doctorate; tasarlanan eğitim ve verilen eğitim/kurs: + non_degree; öğrenci projesi: bachelor/graduate/doctorate/postdoctoral), `infrastructure_role` (araştırma altyapısı: eğitmen hariç; eğitim altyapısı: araştırmacı hariç), `curriculum_role` (tasarlanan program: coordinator/committee_member). **Daraltılmayanlar:** `supervision_role` — tez danışmanlığında dışarıda kalacak tek kod `core:thesis_committee_member`, ama izinli küme bölge koduna (`az:scientific_consultant`) bağlı; bölge listeleri yalnız o bölgenin kurulumunda var olduğundan çekirdek formda `allowedCodes` olarak yazılamaz (yayım kapısı `unknown_allowed_code` verir). Tezsiz danışmanlıkta zaten bütün liste geçerli. Bölgeye duyarlı `allowedCodes` gelene kadar web tez danışmanlığında `thesis_committee_member`'ı göstermeyebilir.
2. **`fixedValue` / `default` — tamam.** Tek kodlu yayın tipleri `publication_type`'ı, bütün fikri mülkiyet tipleri `ip_type`'ı `fixedValue` ile sabitler (diğer fikri mülkiyet: `core:other`; diğer yayın: `core:other`). Sunucu boş değeri sabitle doldurur, farklı değeri `fixed_value_mismatch` ile reddeder; böylece tek kodlu tipler hiçbir zaman `core:other`'a düşmez. Web sabit alanı gizler. Kurulum yalnız ekleme yaptığı için daha önce kurulmuş tiplere bu değişiklik kendiliğinden gelmez; mevcut kurulumlarda yönetici taslağı katalogdan güncellemelidir (sabit değer yayımlanmış bir çekirdek alana eklenemez, bkz. 6.1).

### 6.1 Motor JSON biçimi (`allowedCodes`, `default`, `fixedValue`)

- `allowedCodes`: kod dizisi, yalnız `ref` alanlarda; `null` = listenin tamamı. Kodlar listede olmalı, tekrar etmemeli, boş olmamalı (yayım kapısı: `allowed_codes_not_ref`, `allowed_codes_empty`, `unknown_allowed_code`, `duplicate_allowed_code`). Liste dışı ya da kapsam dışı kod veride `code_not_allowed` hatası verir (tekli ve çoklu `ref`).
- `default`: alan için geçerli herhangi bir değer; görünür alan boş bırakılırsa sunucu doldurur. Kullanıcı değiştirebilir.
- `fixedValue`: alan için geçerli herhangi bir değer; alan her zaman bu değeri taşır. UI'da gizlenir, sunucu boşsa doldurur, farklı değeri `fixed_value_mismatch` ile reddeder (sayılar değerce, çoklu kodlar küme olarak karşılaştırılır). `default` ile birlikte kullanılamaz (`default_and_fixed`); `repeater`, `contributors`, `file` alanlarında desteklenmez (`form_value_not_supported`). Dolu `default`/`fixedValue` `required`'ı karşılar; gizli + zorunlu alan bu durumda `hidden_required` vermez. Yayımlanmış bir alana sabit değer eklemek ya da değiştirmek `fixed_value_without_map` ile engellenir (ek alanlarda `map`/`drop` dönüşümü çözer; çekirdek alanlar yalnız tipin ilk sürümünde sabitlenebilir).
- Tekrarlayıcı satırlarında da aynı kurallar geçer; `visibleIf`/`requiredIf` doldurulmuş değerleri alan sırasıyla görür.

```json
{"key": "publication_type", "type": "ref", "core": "publication_type", "list": "publication_type",
 "required": true, "fixedValue": "core:book_chapter"}
{"key": "publication_type", "type": "ref", "core": "publication_type", "list": "publication_type",
 "required": true, "allowedCodes": ["core:article", "core:review"], "default": "core:article"}
```

Şemayı döndüren bütün uçlar (`GET /api/v1/forms/{code}`, yönetici taslak/sürüm uçları) üç özelliği taşır (yoksa `null`). Referans seçenekleri için ayrı bir uç yoktur: web listeyi `allowedCodes` ile süzer, `default`'u ön seçer, `fixedValue` olan alanı gizler.
3. **Geri çekme bayrağı — tamam.** `PublicationService` form alanı `retracted`'ı (`extra`) `publication.is_retracted`'a yazar; MAW'ın bildirdiği geri çekme MAW kaldırana kadar korunur (MAW eşitlemesi de elle işaretlenen bayrağı korur). Analitik kuralı değişmedi: `is_retracted` veya `RETRACTION_OF` ilişkisi. Test: `ReportCentreGapsTest.manualRetractionMarksTheWorkRetracted`.
4. **Eser seçici alan tipi.** rdl-sis'in `publication_select` alanları (düzeltilen eser, yayımlanmış sürüm) `publication_relation` olarak tutulur; CV'deki ilişki düzenleyicisi var, formda değil. Form içinde ilişki kurmak için `publication_ref` alan tipi önerilir.
5. **`legacyAliases` ve grup adları web'de.** Bkz. §2.2 ve rapor. Grup adları artık API'den gelir: `GET /api/v1/forms/groups` → `[{code, name:{tr,en,az}, sortOrder}]` (`record_group` listesi, `meta.sortOrder` sırası; yönetici etiketleri düzenleyebilir) ve `GET /api/v1/forms/types` her tip için `groupName` ile `groupSortOrder` taşır (grup listede yoksa `null`). Web grup adlarını sabit kodlamaz.
6. **Analitik rol etiketleri — tamam.** `analytics.Labeler` `role` boyutunu kaydın tipinin rol alanının listesinden (`role`/`advisor_role` çekirdek alanının `list`'i: `editorial_role`, `panel_role`, `supervision_role` …) etiketler; satırda tip yoksa önce genel `role` listesine, sonra yayımlanmış formların rol listelerine bakar.
7. **COAR meta'sı — tamam.** V10 on beş koda `meta.coar` yazmıştı; `V19__coar_publication_types.sql` eksik kalanları (corrigendum `c_1843`, encyclopedia_entry `c_3248`, translation `c_1843`) ekler ve var olan değere dokunmaz. Katalog kodları kendi `meta.coar`'ını taşır. Not: V10/V19 kısa biçim (`c_6501`), katalog listesi tam URI (`http://purl.org/coar/resource_type/c_1843`) yazıyor; OAI-PMH çıktısı önek ekliyor, iki biçimi de kabul edecek şekilde (önek varsa atılarak) okunmalı ya da katalog kısa biçime çekilmeli.
8. **MAW `patent` — tamam (kural).** MAW `patent` türü yayın modülüne alınmaz (`core:other_publication`'a düşmez): eşleyici eseri `patent_ip_domain` gerekçesiyle "kuralla dışlanan" olarak kaydeder (`maw_excluded_work`), MAW mutabakatı farkı açıklar. Patentler fikri mülkiyet modülünde (`core:patent`) araştırmacı tarafından girilir; MAW'dan fikri mülkiyet adayı üretimi ayrı bir iştir. MAW'ın sonradan ekleyeceği bilinmeyen türler de tahminle `core:other`'a yazılmaz, `unmapped_maw_type` gerekçesiyle dışlanıp raporlanır (`maw-contract.md` §4).
9. **Kurulum hatası kalıcı iz bırakmaz** (0.1'deki not kapandı): `CatalogInstaller` yayımlanamamış, yönetici dokunmamış taslağı sonraki kurulumda düzeltilmiş katalogla yeniden dener.

## 7. Tamamlama durumu (2026-11-05)

| # | İş | Durum |
|---|---|---|
| T1 | Kurulumda otomatik katalog (setup/complete bölge profiline göre) | **Tamam:** `POST /setup/complete` kurulum işleminden sonra (ayrı işlem) bölge kataloğunu kurar; yalnız ekleme, idempotent; sonuç `catalogue: {region, installed, skipped, failed, error}` olarak döner ve `setup.catalogue_install` audit'ine yazılır; hata kurulumu engellemez. Yönetici "kataloğu güncelle" (`POST /admin/forms/catalog/install`) aynen çalışır. Test: `SetupCatalogueAndRateLimitTest` |
| T2 | Alan düzeyinde kapsam denetimi | **Tamam:** `catalog/coverage/rdlsis-field-coverage.json` (93 kategori, 732 alan) + `CatalogInstallTest` (eşlenmemiş alan yok, yalnız izinli dışlama gerekçeleri, her `type:` hedefi formda var) |
| T3 | Dışarıda bırakılan alanların geri eklenmesi | **Tamam:** §3.1; dışlama yalnız teşvik, elle çeyrek dilim, `examined` ve çekirdek/sistem tekrarı (`sources`) |
| T4 | Uzmanlık alanları kişi modülüne | **Tamam:** `person_research_area` (alan ve alt alan dil başına metin, anahtar kelimeler, isteğe bağlı `research_field` kodu — OECD FORD 2007: 6 ana alan + 42 alan, tr/en/az); yönetici (`/admin/people/{id}/research-areas`) ve öz-hizmet (`/people/{id}/research-areas`) uçları; public profilde `researchAreas` (bölüm görünürlüğü `researchAreasPublic`). Diğer `peopleGap` alanları da eklendi: derece (fakülte, bölüm, başlangıç yılı, tez durumu, danışman), dil sınav dönemi, üyelik kadro türü + uzmanlık, iş deneyimi (birim, görev kategorisi, kurum türü, açıklama, üniversitede mi); kurum dışı yönetim deneyimi `employment_history`'ye yazılır (`admin_appointment` kurum içi görev + türetilen rol olarak kalır). `pub.researchAreas` analitiği uygulanmadı |
| T5 | Motor: `allowedCodes`, `default`, `fixedValue` | **Tamam:** motor (§6.1 JSON biçimi) ve katalog daraltmaları (§6/1–2); `CatalogInstallTest` her yayın tipinin `publication_type`'ını, her fikri mülkiyet tipinin `ip_type`'ını ve durum/kapsam daraltmalarını denetler. Açık: bölgeye duyarlı `allowedCodes` (`supervision_role`) |
| T6 | Tekrar testleri | **Tamam** (`CatalogInstallTest`): her `publication_type` kodu tam bir tipte ve tek yedek tip; tr ve en adları tekil; iki liste aynı kod kümesini taşımaz; ek alan çekirdek alanı (anahtar veya eşanlamlı) tekrar etmez; kişi verisi form tipi değildir |
| T7 | Göç aracı eşlemesi | **Tamam:** `category-map.json` ve `value-crosswalk.json` katalogla birlikte üretildi (her kategori kendi tipine; her rdl-sis seçenek etiketi koda); `goc.md` §3.6–3.7 |
