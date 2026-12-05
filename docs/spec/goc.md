# rdl-sis → RDL Ultra Göç Spesifikasyonu (F7)

> Sürüm 0.1 · 2026-11-05 · Araç: [`tools/migrate-rdlsis`](../../tools/migrate-rdlsis/README.md)
> Kaynaklar: rdl-sis Flyway V1–V20 + entity'ler (salt-okunur inceleme), Ultra V1–V12, `catalog/`, [katalog.md](katalog.md) §3, [maw-contract.md](maw-contract.md), [analiz/rdlsis-denetim.md](../analiz/rdlsis-denetim.md).
> Durum: araç çalışıyor ve Testcontainers testleriyle doğrulandı (sabit fixture). **Gerçek rdl-sis verisiyle henüz çalıştırılmadı** (§8).

## 1. Komutlar ve garanti ettikleri

| Komut | Ne yapar | Garanti |
|---|---|---|
| `extract --anonymise` | rdl-sis'ten takma adlı (pseudonymised) SQL veri dosyası | Kişisel değerler HMAC ile deterministik değiştirilir; satır sayısı, id'ler, ilişkiler, eser başlıkları, tarihler, metrikler korunur. Tuz (`ANON_SALT`) zorunludur. |
| `plan` | Tüm göçü hedefte tek transaction'da çalıştırır, sonunda **geri alır** | `migrate` ile aynı kod ve aynı DB kısıtları; hiçbir şey kalıcı değildir. Rapor yazılır. |
| `migrate` | Göç | İdempotent (checksum), devam ettirilebilir (500 yazmada bir commit), Ultra'da sonradan düzenlenmiş satırı ezmez. |
| `report` | Fark açıklama raporunu mevcut hedef durumundan yeniden üretir | Her fark gerekçelere bölünür; `UNEXPLAINED` satırı araç hatasıdır. |
| `check-source` (O9, panel) | Kaynak bağlantı testi: salt-okunurluk, yazma reddi (SQLSTATE 25006), rol yetkileri, rdl-sis şema sürümü (V1–V20), sayımlar, isteğe bağlı SMTP ayarları | Hiçbir şey yazmaz; parola yalnız stdin'den gelir, sonuç `result.json`'dadır. |
| `snapshot` (O9, panel) | rdl-sis'i tek REPEATABLE READ okumada şifreli anlık görüntüye (`snapshot.bin`) yazar; bağlantıdan ya da yüklenen pg_dump'tan (`--from-dump`) | Plan ve göç yalnız bu dosyayı okur; plan(snapshot) = plan(canlı) testle kanıtlı. |

Kaynak bağlantısı: JDBC `readOnly` + `readOnlyMode=always` + `SET default_transaction_read_only = on`; kullanılmadan önce `transaction_read_only = on` doğrulanır (test: yazma denemesi PostgreSQL'de reddedilir). Tek bir REPEATABLE READ snapshot'ında okunur.

Hedefte aracın kendi şeması: `migrate_rdlsis.run`, `.migration_map (entity, old_id → new_id, checksum, first_run, last_run)`, `.issue`, `.code_map`. Ultra'nın Flyway şemasına dokunulmaz; göç bitince şema silinebilir.

**Ön koşul (preflight):** Ultra Flyway'i çalışmış ve varsayılan katalog kurulmuş olmalı (yayımlanmış `form_definition`). Araç kataloğu kendisi kurmaz (Ultra'nın `CatalogInstaller` doğrulamasını atlamamak için).

## 2. Sıra

1. Referans kod eşleme (araç içi tablolar + hedefteki `ref_item`)
2. `academic_units` → `org_unit` (+ `unit_lineage`)
3. `users` + `researcher_profiles` + `pending_users` → `person`, `user_account`; ardından `affiliation`, `admin_appointment` + türetilmiş `role_assignment`, `person_identifier`, `degree`, `metric_observation`
4. Yayınlar: `form_entries pub_*` + `staged_publications` (APPROVED) → `publication` (+ identifier, contributor, relation, source_metric, citation_year, quartile, index)
5. Diğer kategoriler → `cv_record` + `record_participant`
6. `rejected_publications` + REJECTED staged → `rejected_match`
7. MAW ilk senkron taban çizgisi → `maw_sync_state`
8. Eski URL'ler → `url_redirect (reason = LEGACY_RDLSIS)`
9. Fark açıklama raporu

## 3. Eşleme tabloları

### 3.1 Birimler — `academic_units` → `org_unit`

| rdl-sis | Ultra | Not |
|---|---|---|
| `id` | `id` | **Aynen korunur.** |
| `name_tr`, `name_en` (+ varsa `name_az`) | `name` `{tr,en,az}` | az ad rdl-sis'te yok → INFO `MISSING_TRANSLATION_AZ` |
| `type` | `unit_type` | RECTORATE→`core:rectorate`, FACULTY→`core:faculty`, INSTITUTE→`core:graduate_school`, COLLEGE→`core:school`, VOCATIONAL_SCHOOL→`core:vocational_school`, DEPARTMENT→`core:department` (**üst birimi de DEPARTMENT ise `core:division`** — rdl-sis'te ABD tipi yoktu), PROGRAM→`core:programme`, RESEARCH_CENTER→`core:research_centre`, COORDINATORSHIP→`core:coordinatorship`, ADMINISTRATIVE_UNIT→`core:administrative_unit` |
| `parent_id` | `parent_id` | Kanonik üst birime (birleşme sonrası) |
| — | `path` (ltree) | Kökten itibaren birim id'leri (tiresiz hex), Ultra `OrgUnit.label()` ile aynı |
| — | `slug` | Ultra kuralı (`Slugs.slugify(name.tr)`, çakışmada `-2`, `-3`) |
| — | `public_id` | Yeni, 10 karakter |
| `external_identifier (UNIT, YOKSIS_UNIT)` | `yoksis_id` | Çakışma yoksa |

**Birim birleştirme:** aynı (kanonik) üst birim altında, aynı tipte, Türkçe katlanmış adı aynı olan kardeşler rdl-sis kopyasıdır. En çok kişi bağlı olan kanoniktir; diğerleri `valid_to = göç tarihi − 1` ile kapatılır, `unit_lineage(kind=MERGE)` yazılır, kişileri ve alt birimleri kanonik birime taşınır — Ultra'nın kendi `merge` davranışının aynısı.

### 3.2 Kişiler — `users` + `researcher_profiles` → `person`

| rdl-sis | Ultra | Not |
|---|---|---|
| `users.id` | `person.id` | **Aynen korunur.** |
| — | `maw_external_ref` | **`"rdl:" + users.id`** — rdl-sis'in MAW'a gönderdiği değerle bayt bayt aynı (`ExternalHarvestService.externalRef(UUID) = "rdl:" + userId`, Java `UUID.toString()` küçük harf, tireli). |
| `external_harvest_requests.external_researcher_id` (son) | `maw_researcher_id` | |
| `first_name`, `last_name` | `given_name`, `family_name` | Biri boşsa son kelime soyad (WARNING `NAME_SPLIT_HEURISTIC`) |
| `email` | `email` | küçük harf |
| `is_active=false` | `status = LEFT` | hesap `DISABLED` |
| `gender` (serbest metin) | `gender` (`female/male/other`) | eşleme tablosu; bilinmeyen değer UNMAPPABLE |
| `birth_date` | `birth_year` | Ultra yalnız yıl tutar (DROPPED `BIRTH_DATE_REDUCED_TO_YEAR`) |
| `biography`, `biography_en` | `biography {tr,en}` | |
| `research_areas`, `research_areas_en` | `research_interests {tr,en}` | |
| `alternative_names` | `name_variants` (+ Ultra'nın ürettiği varyantlar) | `;`/satır sonu ayırıcı (ORCID içe aktarımının yazdığı biçim) |
| `profile_visibility` (bölüm bazlı JSON) | `public_profile` | Hepsi kapalıysa false. Bölüm bazlı gizlilik Ultra'da yok → WARNING |
| `last_user_edited_at` | `last_user_edit_at` | |
| `slug` | — | Ultra slug'ı yeniden üretilir; eski slug 301 tablosuna girer |
| `phone`, `office_phone`, `address`, `website` | — | **UNMAPPABLE `NO_ULTRA_CONTACT_FIELD`** (şema talebi Ş4) |
| `photo_url` | — | UNMAPPABLE `PHOTO_FILE_NOT_COPIED` (dosya kopyası ayrı iş, §8) |
| `academic_duties*`, `administrative_duties*`, `education_info*` | — | Serbest metin, yapılandırılmamış → UNMAPPABLE (ham değer raporda) |
| `uak_temel_alan` | — | DROPPED (K19) |
| `*_yearly_stats`, `wos_subject_categories`, `crossref_citations`, `mendeley_readers`, `metrics_ext` | — | DROPPED (MAW'dan yeniden gelir) |
| `pending_users` | `person` (e-postasız, hesapsız) | id: `nameUuid("pending_user", id)`; `maw_external_ref = "rdl:" + yeni id` (rdl-sis bunları MAW'a hiç kaydetmedi). Profildeki `yoksis_id` ile aynı `yok_id` → zaten kullanıcı, atlanır. |

Kişi oluşturulan kullanıcılar: araştırmacı profili olanlar ve ROLE_RESEARCHER / DEAN / DEPT_HEAD / RECTOR / VICE_RECTOR. Profilsiz sistem yöneticisi ve misafir yalnız hesap olur.

### 3.3 Hesaplar — `users` → `user_account`

| rdl-sis | Ultra | Not |
|---|---|---|
| `id` | `id` | korunur; `person_id = id` (kişi varsa) |
| `email` | `email` (küçük harf, benzersiz) | büyük/küçük harf çakışması → UNMAPPABLE |
| `password_hash` | `password_hash` | **Karar:** rdl-sis `BCryptPasswordEncoder`, Ultra `DelegatingPasswordEncoder` kullanır → `{bcrypt}` önekiyle uyumludur. Hash yalnız kullanıcı gerçekten parola belirlediyse taşınır (`password_set_at` dolu, ya da davet hiç gönderilmemiş — yönetici atadı). Davet gönderilip tamamlanmamışsa saklanan hash rastgele yer tutucudur → `INVITED`, hash yok. bcrypt değilse → `INVITED` + WARNING. `--passwords invite` herkesi davetli yapar. |
| `is_active` | `status` | ACTIVE / INVITED / DISABLED |
| `password_set_at` | `password_changed_at` | |
| `role` | `role_assignment` | ROLE_SYSTEM_ADMIN → `SISTEM_YONETICISI` (MANUAL). Liderlik rolleri → §3.4. |

Davet e-postası araç tarafından **gönderilmez**; `INVITED` kullanıcılar için Ultra yönetim panelindeki toplu davet kullanılır (rapor sayısı verir).

### 3.4 Unvan / kadro / derece / idari görev (Ultra modeli: dört ayrı boyut)

| Kaynak | Ultra | Kural |
|---|---|---|
| `staff_title` (İng.), yoksa `title` | `affiliation.staff_position` | Professor/Prof. Dr.→`core:professor`, Associate/Doç. Dr.→`core:associate_professor`, Assistant/Dr. Öğr. Üyesi→`tr:assistant_professor`, Lecturer/Öğr. Gör.→`core:lecturer`, Okutman/Instructor→`core:lecturer` (WARNING `APPROXIMATE_STAFF_POSITION`), Arş. Gör.→`core:research_assistant`, **Uzman/Specialist → crosswalk'ta kod yok** (UNMAPPABLE `STAFF_POSITION_NO_ULTRA_CODE`; kod eşleme açığı olarak raporlanır — panelde §9 kod eşlemesiyle V13 `tr:specialist` ya da bir `inst:` kodu seçilir, CLI'de `--mapping`/`--code-map`) |
| `users.unit_id`, yoksa profil `faculty/department/division` | `affiliation.unit_id` | Ad eşleşmesi yalnız tek ve belirsizliksizse (üst birim zinciriyle daraltılır); WARNING `UNIT_MATCHED_BY_NAME`. Eşleşmeyen → UNMAPPABLE `UNIT_UNRESOLVED` (PLAN: admin onayına). |
| — | `affiliation.start_date` | **rdl-sis başlangıç tarihi tutmuyordu**: profil `created_at` (kayıt tarihi) kullanılır, INFO `AFFILIATION_START_IS_RECORD_DATE` (şema talebi Ş2). |
| `title` = Prof. Dr. / Doç. Dr. | `academic_title_award` | **Yazılamaz:** `conferred_on NOT NULL`, rdl-sis tarih tutmadı → UNMAPPABLE `TITLE_CONFERRED_DATE_UNKNOWN` (şema talebi Ş1). |
| `education` formu | `degree` | düzey eşleme tablosu; kurum zorunlu; yıl = `end_date` |
| unvan "Dr." / `doctorate_date` | `degree (core:doctorate)` | `education` kaydında doktora yoksa kurum bilinmez → UNMAPPABLE `DEGREE_INSTITUTION_UNKNOWN` |
| `role` ∈ RECTOR, VICE_RECTOR, DEAN, DEPT_HEAD + birim | `admin_appointment` + `role_assignment(source=APPOINTMENT)` | Görev birim tipine göre: DEAN→fakültede `core:dean`, enstitü/YO/MYO'da `core:director`; DEPT_HEAD→`core:head_of_department` / `core:head_of_division` / `core:centre_director`. Rol ve kapsam `ref_item.meta.role/unitTypes`'tan (Ultra `grantFromAppointment` ile aynı). Uyuşmazlık → UNMAPPABLE `ROLE_UNIT_MISMATCH`. |
| `admin_experience` formu | `admin_appointment` (+ süren görevse rol) | görev adı + birim eşleşirse; başka kurum / eşleşmeyen → UNMAPPABLE |
| `academic_appointments` formu | geçmiş `affiliation` (is_primary=false) | kendi kurumundaki, birimi çözülen kayıtlar; diğerleri UNMAPPABLE (şema talebi Ş3: istihdam geçmişi) |

### 3.5 Kimlikler — profil kolonları + `external_identifier` → `person_identifier`

| rdl-sis | Ultra `scheme` | Doğrulama |
|---|---|---|
| `orcid`, `external_identifier(ORCID)` | `orcid` | URL soyulur, büyük harf, ISO 7064 MOD 11-2 |
| `scopus_id` | `scopus` | rakamlar, `ref_item.meta.pattern` |
| `publons_id` | `wos_researcher_id` | desen `^[A-Z]{1,3}-\d{4}-\d{4}$`; sayısal Publons id → UNMAPPABLE |
| `google_scholar_id` | `google_scholar` | URL'den `user=` çıkarılır |
| `yoksis_id`, `YOKSIS_RESEARCHER/AUTHOR` | `yoksis` | |
| `NATIONAL_ID` (şifreli) | — | **Taşınmaz** (Ultra kendi şifreleme/HMAC'ini uygular; rdl-sis anahtarıyla şifreli değer kopyalanmaz) |
| diğer şemalar | — | UNMAPPABLE |

Profil kolonları `verification=SELF`, connector içe aktarımları `ADMIN`. Aynı değer iki kişide → ilk sahip kalır, ikincisi CONFLICT `IDENTIFIER_TAKEN` (Ultra tekil indeksi).

### 3.6 Yayınlar — `form_entries pub_*` + `staged_publications` → `publication`

rdl-sis bir eseri **araştırmacı başına** ve **iki tabloda** tutuyordu (denetim D1/D2). Göçte:

1. **İddia (claim):** her `pub_*` form kaydı ve her APPROVED staged satır. Staged satır form kaydıyla eşleştirilir: `metrics_ext.linkedFormEntryId` → aynı kişi + DOI → aynı kişi + katlanmış başlık + yıl.
2. **Tekilleştirme:** DOI (normalize: `https://doi.org/` ve `doi:` soyulur, küçük harf), WoS UT (`WOS:` + 15 karakter), Scopus EID (`2-s2.0-…`), PMID, MAW publication id, OpenAlex `W…` üzerinden union-find. **Yalnız başlık benzerliği birleştirmez**; WARNING `POSSIBLE_DUPLICATE_NOT_MERGED`.
3. **Tek eser, çok katkıcı:** en uzun yazar listesi alınır; her iddia sahibi (userId → ORCID → isim varyantı) bağlanır ve `confirmed=true`; `publication_authors` CONFIRMED/PENDING bağları da eklenir (PENDING → onaysız). Bulunamayan sahip listeye eklenir (WARNING).
4. **Birincil kayıt:** en dolu, araştırmacının düzenlediği form kaydı; boş alanlar staged değerleriyle doldurulur.
5. **Köken (P4):** `field_provenance[f] = MANUAL` (araştırmacının değeri harmanlanan değerden farklıysa veya hasat yoksa), aksi halde `MAW` (MAW publication id varsa) / `RDLSIS` (eski hasat). `publication.source` = `MANUAL` / `MAW` / `RDLSIS`. Ultra'nın MAW senkronu yalnız `MANUAL/ADMIN` alanları korur → eski hasat değerleri ilk MAW çekiminde tazelenir.
6. **Metrikler:** kaynak başına `publication_source_metric` (WOS/SCOPUS/SCHOLAR/OPENALEX[`citation_count_rdl`]/CROSSREF) — birleşen kopyaların **en büyüğü**, asla toplam (M5); `citationsByYear` → `publication_citation_year`; çeyreklik yalnız kaynağı bilinen değerden (`metrics_ext.sjr*/jcr*/citeScore*` veya `q_value`+`quartile_source`), kaynağı bilinmeyen `q_value` DROPPED; `index_types` → `publication_index`.
7. **PENDING staged** satırlar göç etmez (gelen kutusu adayı; MAW ilk senkronda yeniden önerir). REJECTED → §3.8.

Alan eşlemesi kategori bazındadır ve **katalogla birlikte üretilir**: her rdl-sis kategorisi kendi kayıt tipine gider (katalog 0.2, [katalog.md §3](katalog.md)); `src/main/resources/mapping/category-map.json` her kategori için eski → yeni alan eşlemesinin tamamını taşır (katalogdaki `yoksisMapping.fields` yeni → eski yalnız birincil kategoriyi gösterir), `value-crosswalk.json` rdl-sis seçimlerinin her seçenek etiketini (tr/en) koda eşler. Kaynak: `catalog/coverage/rdlsis-field-coverage.json` (93 kategori × 732 alan; her alanın hedefi tip alanı, `publication_relation`, kişi modülü kolonu veya izinli dışlama). Değerler Ultra alan tipine dönüştürülür ve **Ultra `DataValidator`'ın birebir portu** ile doğrulanır; çekirdek alanlar kolonlara, diğerleri `extra`'ya (Ultra `FormService.validate` ile aynı ayrım) yazılır. Geçersiz değer `extra`'ya **yazılmaz**: alan çıkarılır, ham değer UNMAPPABLE `INVALID_<kod>` olarak raporlanır. Ultra'nın zorunlu kıldığı ama rdl-sis'te olmayan alanlar INCOMPLETE `REQUIRED_FIELD_MISSING` (kayıt göç eder, tamamlama görevi). Böylece `extra` her zaman form şemasına uyar.

| rdl-sis alanı | Ultra |
|---|---|
| `title` (metin veya `{tr,en}`) | `title` `{lang, tr, en}`; `lang` = kurum dili (`--locale`) |
| `authors` (nesne dizisi / string dizi / virgüllü metin) | `publication_contributor`; virgüllü metin rdl-sis'in kendi `AuthorSearchInput`'u gibi bölünür (WARNING) |
| `journal`/`publisher`/`conference_name`/`book_title`/`encyclopedia_name`/`repository`… | `venue_name` (tipe göre; kitap bölümü ve ansiklopedi maddesinde yayınevi ayrı alan `publisher`) |
| `doi` | `publication_identifier(doi)` |
| `language` (ad veya kod) | ISO 639-1 (JDK CLDR adları + eş anlamlılar) |
| `index` | `extra.indexes` (kullanıcı beyanı → `publication_index` MANUAL); rdl-sis dizin listesinin 48 seçeneğinin hepsi `index` listesinde kodlu |
| `conference_type` | `scope` (`scope` listesi) |
| `presentation_type` | `extra.presentation_type` (`presentation_type`: sözlü / davetli / poster) |
| `type` (mektup, editöryal materyal, çeviri) | `extra.letter_type` / `extra.editorial_material_type` / `extra.original_work_type` (`publication_type` listesi) |
| `chapter_no`, `bulletin_no`, `section_number`, `report_no`, `co_editors`, `editor`, `edition`, `institution`, `company_name`, `course_name`, `instructor`, `corrigendum`, `retraction` | aynı adlı veya karşılığı olan `extra` alanı (`chapter_number`, `bulletin_number`, `section_number`, `report_number`, `co_editors`, `editors`/`book_editors`, `edition`, `institution_name`, `company_name`, `course_name`, `instructor`, `corrigendum_text`, `retraction_note`) |
| `references` | `extra.references` (kaynakça, düz metin) |
| `month`+`year` (tez) | `publication_date` `YYYY-MM` |
| `original_publication` (düzeltme), `related_article` (ön baskı) | `publication_relation` CORRECTION_OF / VERSION_OF (hedef bir form kaydıysa) |
| `quartile` (elle çeyrek dilim), `sources` (kaynak kökeni rozetleri), `citation_count_*`, `impact_factor`, `mendeley_readers`, `ebsco_readers`, `yoksis_incentive_score` | DROPPED (katalog §5; metrikler ve köken MAW/sistem verisidir) |

Kategori → tip: [katalog.md §3](katalog.md) tablosunun tamamı. Kategoriler artık bölünmez; yalnız iki **yönlendirme** kategorisi eski bir alanın değerine göre tip seçer (INFO `ROUTED`): `pub_intellectual_property` (`registration_type` → patent / faydalı model / endüstriyel tasarım / eser tescili / diğer fikri mülkiyet) ve `open_access` (`type` → makale / veri seti / yazılım / ders materyali / diğer yayın, `open_access = core:open_unspecified`). `pub_retracted_article` makaleye `retracted = true` ile, `pub_research_project` projeye (`project_type = core:research`) gider. Test (`MigrationTest`): 93 kategorinin hepsinin bir kararı var, her `fields` hedefi formda mevcut, sabit kodlar ve değer eşlemesinin bütün hedefleri kurulmuş Ultra'da mevcut; fixture'daki kayıt kategorilerinde `UNMAPPED_FIELD` yok.

### 3.7 Diğer kayıtlar — `form_entries` → `cv_record`

Çekirdek kolonlar Ultra `CoreMapping.apply`'ın portuyla doldurulur (`title`, `period_*`, `role_code`, `scope_code`, `status_code`, `institution`, `country_code`, tipe özel kolonlar). `record_participant`: PROJECT/IP/AWARD için katılımcı listesi (sahip dahil), diğer tiplerde tek sahip.

- **Ortak kayıt:** aynı hibe numaralı projeler ve aynı tescil numaralı fikri mülkiyet kayıtları tek `cv_record`, çok katılımcı (Ultra `rejectDuplicate` kuralı). `projects` → `core:project`, `grants_contracts` → `core:grant_contract`, `pub_research_project` → `core:project`: üçü de PROJECT çekirdeğinde, aynı `cv_record` saklamasında (D3 saklama düzeyinde çözülür); ortak hibe numarası tipler arası da birleştirir.
- **Para:** yalnız rdl-sis'in `CurrencyAmountInput` bileşeninin yazdığı yapılandırılmış biçim (`"<tutar> <ISO 4217>"`, ör. `75000 USD`) `amount`+`currency` olur. `"1.500.000 TL"`, `"1,5 milyon"` gibi serbest metin **asla ayrıştırılmaz**: UNMAPPABLE `MONEY_NOT_STRUCTURED`, ham metin raporda.
- Kişi modülü kategorileri (`education`, `academic_appointments`, `admin_experience`) §3.4; `languages`, `non_academic_experience` → UNMAPPABLE (Ultra'da tablolar V13 ile geldi — `language_skill`, `employment_history` — ama `PeoplePhase` henüz yazmıyor; açık iş), `research_areas_activity` → UNMAPPABLE (uzmanlık alanı tablosu yok, katalog T4); `academic_incentive` → DROPPED (K19).
- `is_visible=false` → `visibility = PRIVATE`.

### 3.8 Ret hafızası — `rejected_publications` + REJECTED staged → `rejected_match`

| rdl-sis | Ultra |
|---|---|
| `doi_norm` / `doi` | `doi` (yeniden normalize) |
| `source=WOS` + `source_id` | `wos_ut` |
| `source=SCOPUS` + `source_id` | `scopus_eid` |
| `source=MAW` + sayısal `source_id`, `metrics_ext.mawPublicationId` | `maw_publication_id` |
| `reason` (null → OTHER) | `reason` |
| `note` + `title` | `note` (başlık nota eklenir) |

Yalnız başlık anahtarı olan retler kaydedilir ama Ultra eşleştiremez → WARNING `TITLE_ONLY_REJECTION_NOT_ENFORCEABLE` (şema talebi Ş6).

### 3.9 MAW ilk senkron taban çizgisi — `maw_sync_state`

Son uygulanmış (`applied_at` dolu) harvest isteği olan **veya** onaylı eseri göç eden her kişi için `baseline_seeded = true` (Ultra değerlendiricisi bu kişileri "first_sync" saymaz, gelen kutusu taşmaz).

- `watermark` = harvest anlık görüntüsündeki MAW `request.requested_at − 10 dk` (PLAN §11, MAW saati); yoksa rdl-sis `created_at − 24 saat` (`--baseline-skew-hours`; INFO `WATERMARK_FROM_RDLSIS_CLOCK`). Onaylı eseri olup harvest'i olmayan kişide watermark boş → ilk çekim tam çekimdir.
- `last_full_pull_at` = `applied_at` (rdl-sis her seferinde tam çekiyordu); `last_overview` = anlık görüntüdeki `overview`.
- Mevcut satır varsa (Ultra önce çalıştıysa) değerleri ezilmez (`coalesce`).

### 3.10 Eski URL'ler — `url_redirect (reason = LEGACY_RDLSIS)`

**Karar A1 (lider, 2026-11-05):** Ultra public URL'leri her dilde İngilizce segment + yalnız dil öneki kullanır: `/{locale}/researchers/{slug}`, `/{locale}/publications/{publicId}-{titleSlug}`, `/{locale}/units/{slug}`, `/{locale}/pages/{slug}`. `url_redirect` **her iki tarafta da dil öneksiz** yol saklar; portal istek yolundan dil segmentini atar, tabloda arar ve `/{locale}{to_path}`'e yönlendirir.

rdl-sis her sayfayı `/{tr|en|az}/…` altında sunuyordu (`frontend/app/[locale]/…`); bu yüzden her eski yol **bir kez**, dil öneksiz yazılır (üç dil için tek satır):

| rdl-sis (dil öneki atılmış) | Ultra (dil öneksiz) |
|---|---|
| `/researcher/{eski slug}` | `/researchers/{Ultra slug}` |
| `/unit/{birim uuid}` (rdl-sis'te kırık link, ama indekslenmiş olabilir) | `/units/{kanonik birim slug}` (birleşen kopyalar kanoniğe) |
| `/about` | `/pages/about` |
| `/researchers`, `/publications`, `/projects`, `/units`, `/theses`, `/support`, `/search` | aynı yol → yazılmaz |

rdl-sis'te yayın ve proje detay sayfası yoktu, bu yüzden yayın yönlendirmesi üretilmez. Kaynak ve hedef aynıysa satır yazılmaz. Başka nedenli (MANUAL vb.) mevcut yönlendirme ezilmez (CONFLICT). Eşleme `src/main/resources/mapping/redirects.json`'dadır, `--mapping` ile değiştirilebilir. Test: fixture'da 15 satır, hiçbirinde `/tr|/en|/az` öneki yok.

### 3.11 Metrik geçmişi

`researcher_metric_snapshots` + profil sayaçları (`wos_*`, `scopus_*`, `scholar_*`, `rdl_*` → kaynak `OPENALEX`) → `metric_observation(source, metric ∈ h_index/citations_total/works_count/i10, observed_at = *_last_updated)`. Aynı (kişi, kaynak, metrik, zaman) tekrar yazılmaz.

## 4. İdempotentlik ve sürdürme

- Her varlık `migration_map`'e eski id ve **göç edilen yükün** (kaynak değil) SHA-256 checksum'ıyla yazılır. Eşleme kuralı değişirse checksum değişir ve kayıt güncellenir.
- Değişmemiş → atlanır (`unchanged`). Değişmiş → güncellenir, **ancak** Ultra satırı göçten sonra düzenlendiyse (`version > 0`) dokunulmaz: CONFLICT `EDITED_IN_ULTRA`.
- Harita kaydı kaybolmuş ama satır hedefte varsa (aynı UUID) satır sahiplenilir, kopya oluşturulmaz.
- Yeni id'ler: kişi/birim/kullanıcı için rdl-sis UUID'si; tekil cv kaydı için form kaydı UUID'si; türetilmiş satırlar için deterministik ad-tabanlı UUID; birleşmiş eserler için UUIDv7.
- Test kanıtı: ikinci çalıştırma 0 yazma yapar, tablo sayıları aynı kalır; Ultra'da düzenlenen ad korunur; haritası silinen birim yeniden oluşturulmaz.

## 5. Fark açıklama raporu

Çıktı: `report.md`, `metrics.csv` (metrik, boyut, rdl-sis, Ultra, fark, gerekçe, sayı), `coverage.csv` (93 kategori × sonuç), `issues.csv` (her sorun: faz, önem, varlık, eski id, alan, kod, ham değer — **kişisel veri içerir**).

| Metrik | rdl-sis tanımı | Ultra tanımı | Gerekçe kategorileri |
|---|---|---|---|
| `people.*`, `units.active` | satır sayıları | göç edilen satırlar | ACCOUNT_ONLY, PENDING_ALREADY_A_USER, DUPLICATES_MERGED, UNMAPPABLE |
| `publications.by_unit_year` | birim (`users.unit_id`) × yıl başına `pub_*` form kaydı (ortak eser araştırmacı başına sayılır) | birincil birimi o birim olan ≥1 bağlı katkıcısı olan farklı eser | DUPLICATES_MERGED, SCOPE_FIX (`pub_research_project`, `pub_intellectual_property` yayın değil), OUT_OF_SCOPE/UNMAPPABLE, MOVED_TO_OTHER_CELL (yıl/birim düzeltmesi), ADDED_IN_ULTRA (yalnız hasattan gelen eser, ortak yazar bağı) |
| `publications.total` | `pub_*` form kayıtları | farklı eserler | NOT_MIGRATED_AS_PUBLICATION, DUPLICATES_MERGED, ADDED_FROM_APPROVED_STAGED |
| `citations.person.<KAYNAK>` | profil sayaçları toplamı | kişi başına en güncel gözlem toplamı | PERSON_NOT_MIGRATED |
| `citations.publication.<KAYNAK>` | APPROVED staged atıf toplamı (PENDING hariç = STATUS_FILTER) | eser başına kaynak atıfı toplamı | DOUBLE_COUNTING_FIXED, UNMAPPABLE |
| `projects`, `intellectual_property` | ilgili kategorilerdeki form kayıtları | `cv_record(core_kind)` | SHARED_RECORD_MERGED, UNMAPPABLE, ROUTED_TO_OTHER_TYPE, ROUTED_IN |
| `identifiers.profile` | dolu profil kimlik kolonları | profil kaynaklı `person_identifier` | format/checksum/çakışma |

Ayrıştırma iz sürmeye dayanır (her iddianın haritadaki sonucu), bu yüzden kesindir; testte tüm satırlarda `UNEXPLAINED = 0`. **Sınır:** rdl-sis değerleri rdl-sis'in saydığı *biçimde* hesaplanır (araştırmacı başına toplam); 7.277 satırlık `StatisticsService`'in her ekranı yeniden üretilmedi. Kurum onayı (F7 kabulü) için gerçek veride rdl-sis ekran değerleriyle yan yana kontrol gerekir.

## 6. Kararlar

| # | Karar | Gerekçe |
|---|---|---|
| G1 | Kişi id = `users.id`, `maw_external_ref = "rdl:" + users.id` | MAW'daki kayıtlar değişmeden bağlanır (maw-contract §2). |
| G2 | bcrypt hash'i `{bcrypt}` önekiyle taşı (yalnız parola gerçekten belirlenmişse) | Ultra `DelegatingPasswordEncoder` doğrudan kabul eder; kullanıcıya zorunlu sıfırlama yükü yok. Ultra `PasswordPolicy` ilk değişiklikte uygulanır. |
| G3 | Başlık benzerliğiyle birleştirme yok | Yanlış birleştirme geri alınması zor veri kaybıdır; kimliksiz benzerler raporlanır. |
| G4 | Para yalnız yapılandırılmış biçimden | Görev tanımı; serbest metin raporlanır. |
| G5 | Geçersiz değer `extra`'ya yazılmaz | `extra` her zaman şemaya uyar (P2). |
| G6 | Zorunlu-ama-yok alanlı kayıtlar göç eder (INCOMPLETE) | rdl-sis formları bu alanları istemiyordu; kaydı düşürmek veri kaybı olurdu. Düzenlemede Ultra doğrulaması tamamlatır. |
| G7 | PENDING staged göç etmez | Ultra gelen kutusu MAW'dan beslenir; taban çizgisi ile birlikte MAW yeniden önerir. |
| G8 | `plan` = gerçek göç + rollback | Kuru çalıştırma ile gerçek göç arasında kod farkı olmaz. |
| G9 | Katalog kurulumu aracın işi değil | Ultra `CatalogInstaller` doğrulamasını atlamamak için preflight engeller. |
| G10 | Ultra kuralları portlanır (fold/slug, kimlik checksum'ları, `DataValidator`, `CoreMapping`, `NameVariants`) | `apps/api`'ye derleme bağımlılığı olmadan aynı sonucu üretmek için; kodda "port" olarak işaretli, Ultra değişirse senkron tutulmalı. |
| G11 | Türetilmiş tablolar (analitik `f_*`) yazılmaz | Projeksiyonlardır; göç sonrası Ultra'da tam yeniden hesap çalıştırılmalı. |

## 7. Ultra şema değişikliği talepleri

Araç bunlar olmadan çalışır; talepler kabul edilirse ilgili UNMAPPABLE satırlar göç edilebilir hale gelir. **Hiçbiri bu iş kapsamında uygulanmadı.**

| # | Talep | Etki (bugün) |
|---|---|---|
| Ş1 | `academic_title_award.conferred_on` NULL olabilsin (veya `date_precision`/`date_unknown`) | Prof./Doç. unvanları göç edemiyor (`TITLE_CONFERRED_DATE_UNKNOWN`). Kadro (`staff_position`) taşınıyor, ama unvan geçmişi boş kalıyor. |
| Ş2 | `affiliation.start_date` için "bilinmiyor" işareti (nullable veya `start_date_source`) | Kayıt tarihi başlangıç diye yazılıyor (INFO ile işaretli); kıdem/dönem istatistiklerinde yanıltıcı olabilir. |
| Ş3 | Kurum dışı istihdam/akademik görev geçmişi tablosu | **Tablo var** (V13 `employment_history`); araç `PeoplePhase`'te henüz yazmıyor: `academic_appointments` (başka kurum), `non_academic_experience` göç edemiyor. |
| Ş4 | Kişi iletişim alanları (ofis telefonu, adres, kişisel web) | `phone`, `office_phone`, `address`, `website` göç edemiyor. |
| Ş5 | Dil yeterliği tablosu | **Tablo var** (V13 `language_skill`); araç henüz yazmıyor: `languages` kategorisi göç edemiyor. |
| Ş6 | `rejected_match.title_key` (veya OpenAlex id) | Yalnız başlıkla tutulan retler uygulanamıyor. |
| Ş7 | `degree.institution_name` NULL olabilsin | Unvandan bilinen doktora, kurumu yoksa yazılamıyor. |
| Ş8 | `affiliation.staff_position` NULL olabilsin veya `tr:specialist` (Uzman) / `tr:instructor` (Okutman) kodları | **`tr:specialist` V13'te var**, ama crosswalk Uzman'ı hâlâ koda bağlamıyor: panelde (§9) kod eşleme açığı olarak çıkar ve yöneticinin kararıyla (`tr:specialist`) birim üyeliği yazılır. Okutman öğretim görevlisine yaklaştırılıyor. |
| Ş9 | `publication_identifier` için kurala bağlı ikinci DOI desteği veya açık "diğer DOI" alanı | Bir grupta iki farklı DOI olduğunda biri raporlanıp bırakılıyor. |

## 8. Bilinen boşluklar ve açık sorular

- **Gerçek veri:** Araç yalnız sabit fixture ve onun anonimleştirilmiş kopyasıyla test edildi. Pilot kurum verisiyle `plan` çalıştırılıp `issues.csv` gözden geçirilmeden `migrate` yapılmamalı. Ölçek (10k kişi / 200k eser) ölçülmedi; tam taramalar indekslendi, yazımlar satır başınadır.
- **Dosyalar:** profil fotoğrafları ve yayın PDF'leri (`publication_pdfs`, MinIO) kopyalanmıyor — ayrı nesne deposu kopyalama işi gerekir (A14 tam metin modeli). Raporda `PHOTO_FILE_NOT_COPIED` olarak listeleniyor; PDF'ler henüz listelenmiyor.
- **Değer eşlemesi:** seçim değerleri (rol, durum, tür…) önce `value-crosswalk.json`, sonra hedefteki etiketlerle (tr/en/az, Türkçe katlama) eşlenir; eşleşmeyen değer UNMAPPABLE olur. Gerçek veride bu listenin kurumla birlikte genişletilmesi beklenir (`--mapping`).
- **Staged satırların artık alanları** (`keywords_plus`, `metrics_ext` içindeki `funding`, `countries`, `wosCategories` vb.) tek tek raporlanmıyor; MAW ilk senkronda yeniden getirir.
- **ORCID/CV connector'ları** (PLAN F7 satırının ikinci yarısı) bu araçta yok; ayrı iş.
- **A1:** kapandı (lider kararı) — dil öneksiz yönlendirme, §3.10.
- **A2:** rdl-sis `profile_visibility` bölüm gizliliği Ultra'da kayıt düzeyinde nasıl temsil edilecek? Şimdilik herkese açık + WARNING.
- **A3:** `pending_users` kişileri MAW'a `rdl:<yeni uuid>` ile kaydedilecek; rdl-sis'te MAW kaydı olmadığı doğrulandı (kod), ama canlı MAW'da elle açılmış kayıt varsa çakışabilir — ilk senkron öncesi `GET /ext/researchers?external_ref=` ile kontrol önerilir.
- **A4:** `okutman → core:lecturer` yaklaştırması kurumca onaylanmalı (Ş8).
- Göç sonrası Ultra'da: analitik projeksiyonların tam yeniden hesabı, arama indeksinin yenilenmesi, `INVITED` kullanıcılara toplu davet.

## 9. Panelden göç (O9 · Sistem → İçe aktarma)

Araç, kurulu bir RDL Ultra'da sunucuya bağlanmadan panelden çalıştırılır ([kurulum-yonetimi.md](kurulum-yonetimi.md) §11 O9, [agent-protocol.md](agent-protocol.md) `import.*`). Yetki `platform.ops.manage` (MFA doğrulanmış oturum); her adım denetim kaydına `ops.import.*` olarak yazılır. Aynı anda yalnız bir açık oturum olabilir.

**Akış:** kaynak → test → anlık görüntü → plan (+ kod eşleme) → dört göz onayı → göç → rapor → (gerekirse) geri alma → oturumu kapatma.

| Adım | Ne olur | Güvence |
|---|---|---|
| Kaynak | PostgreSQL bağlantısı (sunucu, port, veritabanı, kullanıcı, parola, TLS `disable/prefer/require/verify-full` + isteğe bağlı CA) **ya da** yüklenen pg_dump (custom/tar/plain; parçalı akış, SHA-256 tamamlanırken doğrulanır). Seçenekler: dil, parola politikası (`keep` = G2, `invite`), bakım modu, SMTP içe aktarımı. | Parola ve oturum anahtarı (32 bayt, oturuma özgü) KEK ile `ops-import-source` amacıyla mühürlenip `ops_import_session.secret_sealed`'a yazılır (O6 KEK yeniden mühürleme listesinde). ops_job parametrelerine, denetim kaydına, yanıtlara ve günlüklere girmez; ajana yalnız imzalı gönderimin `secrets` alanında gider. |
| Test | `import.source` (mode `test`): `check-source`. Salt-okunurluk, yazma denemesinin reddi, süper kullanıcı/yazma yetkisi uyarıları, şema sürümü (`supported` / `older` / `newer` / `not_rdlsis`), SMTP ayarlarının varlığı. | Kaynak kapsayıcısı yalnız dışa çıkış ağına (yüklemede ağsız) bağlanır, Ultra veritabanını görmez. SMTP parolası oturum anahtarıyla mühürlü döner (`passwordSealed`) ve yanıtlardan çıkarılır. |
| Anlık görüntü | `import.source` (mode `snapshot`): kaynağı bir kez okur, `/opt/rdlultra/import/<oturum>/snapshot.bin`'e yazar (1 MiB parçalı AES-256-GCM, sıkıştırılmış JSON, tipli değerler). | Başarılı anlık görüntüden sonra zamanlayıcı rdl-sis parolasını siler (`ops.import.source_password_wiped`). Bundan sonraki adımlar kaynağa hiç bağlanmaz. |
| Ayarlar | rdl-sis SMTP ayarları ve (rdl-sis MAW'ı yalnız ortam değişkeninde tuttuğu için) yöneticinin yazdığı MAW adresi/anahtarı uygulama ayarlarına `import` kaynağıyla yazılır. | Sürümlü, gizli değer içermeyen denetim kaydı. |
| Plan | `import.plan`: anlık görüntüden tam göç, tek transaction, sonunda geri alınır (G8). Varlık başına sayımlar, önem derecesine göre sorunlar, kod eşleme açıkları, fark raporu. | Göç kapsayıcısı yalnız iç ağa bağlanır ve yalnız anlık görüntüyü okur. |
| Kod eşleme | Crosswalk'ta ya da etiketlerde karşılığı olmayan seçim değerleri (`REF_VALUE_UNMATCHED:<liste>`, `STAFF_POSITION_NO_ULTRA_CODE`) panelde etkin `ref_item` kodlarından birine bağlanır ya da bilinçli olarak atlanır. Kararlar `ops_import_code_map`'te tutulur, her araç çalışmasına `codeMap` olarak gider; göçte `migrate_rdlsis.code_map`'e (`decided`) yazılır. | Karar değişince plan bayatlar; onay için yeniden plan gerekir. Açık onay varken kod eşleme değiştirilemez (409). |
| Onay | `POST /admin/ops/approvals {type: import.migrate, params: {session}}`: MFA, yazılı onay (`İÇE AKTAR` / `IMPORT` / `İDXAL ET` + kurum kısa adı), ikinci bir yöneticinin onayı (K30). Engeller: anlık görüntü/plan yok veya başarısız, plan bayat, ön denetim engeli, `UNEXPLAINED > 0`, kararsız kod açığı, açık onay, süren göç, kapalı oturum. | Onaylanan şey oturumun anlık görüntüsü + seçenekleri + kod eşlemesidir; ops_job yalnız `{session}` kaydeder, ajan parametreleri gönderim anında oturumdan üretilir. |
| Göç | `import.migrate` (ajan adımları): göç öncesi yedek (O4 `backup.run` ile aynı yol) → bakım modu açık → araç fazları (`preflight`, `units`, `people`, `publications`, `records`, `rejections`, `baseline`, `redirects`, `report`) → bakım modu kapalı. | Ajan yeniden başlarsa iş `interrupted` olur; zamanlayıcı aynı onayla `resumeOf` devamını gönderir (en çok 3 kez); elle devam da var (MFA). Araç idempotent olduğu için (§4) devam güvenlidir; Ultra'da düzenlenmiş satırlar ezilmez. |
| Rapor | Sayımlar, sorun listesi (Ultra kaydına bağlantılarla: kişi, birim, yayın, kayıt + sahibi), fark raporu (CSV indirme), eski URL yönlendirmeleri (`LEGACY_RDLSIS`), MAW taban çizgisi, hesaplar (davetli / etkin / devre dışı / parolası taşınan; G2). | `issues.csv` kişisel veri içerir; yalnız `platform.ops.manage`. |
| Geri alma | "Bu göçü geri al": göç öncesi yedekle `backup.restore` (dört göz, O4), hedef zaman = yedeğin bitişi (`targetTime`; verilmezse WAL sonuna kadar oynatılır ve göç geri gelir). Geri yüklemeden sonra oturum `ROLLED_BACK` olur. | Geri alınan oturum yeniden göç edemez; yeni oturum gerekir. |
| Kapatma | Oturum kapanınca mühürlü sırlar silinir (oturum anahtarı gidince anlık görüntü okunamaz) ve `import.cleanup` oturum dizinini temizler. | Kaynak parolası çalıştırma sonrasında günlükte, denetim kaydında ve veritabanında bulunmaz (test: `OpsImportTest`, lab). |

**Durumlar** (iş kayıtlarından türetilir): `DRAFT` → `SNAPSHOT_READY` → `PLANNED` → `APPROVAL_PENDING` → `MIGRATING` → `MIGRATED` / `MIGRATE_FAILED` → (`ROLLED_BACK`) → `CLOSED`.
