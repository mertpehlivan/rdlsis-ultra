# Güvenlik incelemesi — 2026-11-05 (salt-okur, tüm sistem)

Kritik bulgu yok. Altyapı bulguları (yedek şifreleme ve düz metin artıkları, Caddy forwarded başlıkları, compose sertleştirmesi, `INTERNAL_API_URL`, `.dockerignore`) host ajanı işine; web bulguları (CSP, `safeReturnTo`, güvensiz `href`) web sağlamlaştırma işine verildi. Aşağıdakiler **API düzeltme turu** içindir. `A` = `apps/api/src/main/java/net/rdlultra/`.

## Yüksek
- **H1. Sahiplenilmemiş yazar yuvası ele geçirme.**
  - Yer: `A scholarly/internal/PublicationService.claim` ve `A activities/internal/CvRecordService.claim` yalnız `canActFor(ownPerson)` kontrol ediyor.
  - Sızıntı: yinelenen DOI 409 yanıtında `existingId` dönüyor; PRIVATE eser için de dönüyor.
  - Sonuç: saldırgan yuvayı sahiplenip kaydı düzenleyebiliyor, silebiliyor, görünürlüğünü değiştirebiliyor.
  - Düzeltme:
    - Sahiplenme isim varyantı veya ORCID eşleşmesi ister; yoksa kayıttaki onaylı katkıcının ya da yöneticinin onayına düşer.
    - Okuyamadığı kayıt için id dönmez.
    - PRIVATE kayıtta sahiplenme yapılmaz.
    - Her sahiplenme audit'e yazılır.

## Orta
- **M1.** `GET /people/{personId}/publications/{id}` (`PublicationController:87-91`) katkıcı ve görünürlük kontrolü yapmadan her eseri döndürüyor. Düzeltme: `requireContributor` uygulanır.
- **M2. `hasPermission(null, …)` herhangi bir kapsamda verilmiş yetkiyi kurum geneli yetki gibi sayıyor.**
  - `RoleAdminController.assign`: kapsam sınırlı atayıcı, null kapsamlı herhangi bir rolü (kendisi dahil) atayabiliyor. Düzeltme:
    - Atayıcı hedef kapsamda `roles.manage` yetkisine sahip olmalı.
    - Atanan rolün izinleri, atayıcının o kapsamdaki izinlerinin alt kümesi olmalı.
  - `audit.view`, `identity.users.manage`, `communication.manage`, `records.manage`, `ingestion.manage` küresel uçlarda kurum geneli kontrol ya da kapsam süzgeci gerekiyor.
- **M3.** `endAffiliation` / `endAppointment` çocuk kaydı yol parametresindeki kişiye bağlamıyor (`PeopleService:245-256, 465`). Düzeltme: kişi kimliğiyle süzülür.
- **M4. Oturumlar şu olaylarda düşürülmüyor:** hesabın devre dışı bırakılması, şifre sıfırlama veya değişimi, MFA sıfırlama, KVKK silme. Ayrıca `permits()` hesap durumuna bakmıyor. Düzeltme:
  - Valkey'de kullanıcıya göre indeksli oturumlar silinir, ya da `sessionsValidFrom` filtresi eklenir.
  - Her istekte hesabın ACTIVE olduğu kontrol edilir.
- **M5. MFA yalnız şifreyle kaydedilebiliyor.** Ayrıcalıklı ve henüz MFA'sız bir hesabın şifresini ele geçiren kişi kendi doğrulayıcısını bağlıyor. Düzeltme:
  - MFA kaydı için şifre yeniden istenir.
  - Kullanıcının e-postasına gönderilen tek kullanımlık kayıt bağlantısı ya da yönetici tarafından verilen token gerekir.
  - Kayıt ve sıfırlama sonrası kullanıcıya bildirim gider.
- **M6. KVKK silme eksik.** `PersonErased` olayını dinleyen bir şey yok. Kalanlar:
  - `user_account` aktif kalıyor;
  - `url_redirect` eski isim slug'ını tutuyor;
  - kişi konusuz audit girdileri (ör. `user.create` e-postası) düz metin;
  - silme gerekçesi düz metin.
- **M7. Gizlilik varsayılanları.**
  - `Person.publicProfile` varsayılan `true`. Karar gerekiyor: açık rıza (opt-in) ya da kurum ayarı.
  - Public profil iş geçmişini ve dil sınavı puanlarını gösteriyor; bölüm bazında görünürlük gerekiyor.
  - `PeopleLookupController` tüm aktif kişileri, rolü olmayan hesaplara da listeliyor.

## Düşük
- **L1.** `/auth/password/forgot`, `/auth/invitation/accept`, `/setup/verify-token` ve `/setup/complete` uçlarında hız sınırı yok. Ayrıca her "şifremi unuttum" isteği önceki geçerli token'ı geçersiz kılıyor.
- **L2.** TOTP tekrar kullanımı mümkün: son kabul edilen adım kaydedilmiyor.
- **L3.** Kullanıcı sayımı zamanlama farkıyla yapılabiliyor; kullanıcı yoksa da sahte bcrypt karşılaştırması yapılmalı.
- **L4.** `LoginThrottle` artırma ve süre ayarlamayı atomik yapmıyor (`incr` ve `expire` ayrı).
- **L5.** CSV formül koruması TAB ve CR ile başlayan değerleri kapsamıyor.
- **L6.** MAW'dan gelen `oa_url` için http(s) şeması doğrulanmıyor (`PublicationIngestService:100`).
- **L8.** Prod profilinde OpenAPI JSON herkese açık; `springdoc.api-docs` kapatılmalı.
- **L9.** Varsayılan profil `dev` ve güvensiz açılıyor. Profil yoksa fail-fast olmalı ya da güvenli varsayılan kullanılmalı.
- **L10.** Kurulum: token loglanıyor, `complete` için yarış kilidi yok, kaba kuvvet denemesi sınırsız.
- **L11.** `stats.level.named`, `stats.export.named` ve `stats.class.s1` için MFA gerekip gerekmeyeceği kararı verilmeli.
- **L12.** Audit okuma işleminin kendisi audit'e yazılmıyor.
- **L13.** OAI-PMH, önceden PRIVATE olan silinmiş eserlerin başlıklarını ifşa ediyor; `coar` URI'si XML kaçışından geçmiyor.

## Doğrulanmamış (kontrol edilecek)
- Spring 7 `ForwardedHeaderFilter`'ın `Forwarded: for=` başlığına güvenip güvenmediği (Caddy tarafı ayrıca düzeltiliyor).
- Mail konu başlığında CR/LF enjeksiyonu.
- S0/S1 birim düzeyi toplamlarda küçük n ifşası ve farklı filtrelerle fark alma.
- Public aramada `%`/`_` ile ucuz DoS.
- E-posta büyük/küçük harf tutarlılığı (throttle küçük harfe çeviriyor, `findByEmail` çevirmiyor olabilir).
- İletişim formunun oltalama aracı olarak kullanılma riski.
- Yönetici kampanya HTML'i.
- Valkey oturum serileştirme biçimi.

## Veri bütünlüğü (aynı turda düzeltilecek)
- **U1. Çift birim.** rdl-sis'te aynı üst birim altında aynı adlı kopya birimler oluşmuştu; göç aracı bunları birleştiriyor (goc.md §3.4). Ultra'nın mevcut korumaları:
  - tek kök birim zorunlu;
  - YÖKSİS kimliği benzersiz;
  - kişiler birime yalnız kimlikle (FK) bağlanıyor, serbest metinden birim üretilmiyor;
  - birleştirme aracı var.
- **Açık:** aynı üst birim altında aynı adlı ikinci birim hâlâ oluşturulabiliyor, slug `-2` ekiyle geçiyor (`OrganizationService.create/update/move`). Düzeltme:
  - `org_unit.name_key` eklenir: varsayılan dildeki adın Türkçe katlanmış hali.
  - `(parent_id, name_key)` üzerinde, aktif birimler için kısmi benzersiz indeks kurulur (`deleted_at is null and valid_to is null`).
  - Servis `409 duplicate_unit` döner, yanıtta mevcut birimin kimliği bulunur. Kural oluşturma, ad değiştirme ve taşımada uygulanır; eşzamanlı istekler de DB kısıtıyla yakalanır.
  - Mevcut kopyalar migration öncesi tespit edilip raporlanır.
  - Panelde "bu adla bir birim zaten var → ona git / birleştir" önerisi gösterilir.

## Durum — API düzeltme turu (2026-12-04)

Göçler: `V20__security_hardening.sql`, `V21__people_cv_gaps_research_areas.sql` (M7 bölüm görünürlüğü dışındaki kişi alanları), `V22__report_job_queued.sql`. Testler: `SecurityReviewFlowTest`, `SetupCatalogueAndRateLimitTest`, `ConfigTreeSecretsTest`, `TotpServiceTest`, `MailSafetyTest`, `OaiCoarTest`, `UrlTemplateTest`, `IngestUrlTest`, `CsvGuardTest`, `JoinRequestsMatchTest`.

| # | Durum | Nasıl | Test |
|---|---|---|---|
| H1 | Düzeltildi | Sahiplenme yalnız isim varyantı (katlanmış) veya ORCID eşleşirse anında; aksi halde `record_join_request` (PENDING) + onaylı katkıcılara `JOIN_REQUEST` bildirimi; onay: onaylı katkıcı (ya da onun adına yetkili) veya talep edenin adına yetkili yönetici. PRIVATE kayıtta sahiplenme 404. 409 `duplicate_publication`/`duplicate_record` okunamayan kayıtta id vermez (`readable:false`, `joinable:true`, `scheme`/`value`); "katılma isteği" tanımlayıcıyla. Tüm sahiplenme/istek/onay audit'te. | `SecurityReviewFlowTest.claimsNeedANameOrOrcidMatchOtherwiseAContributorApproves`, `JoinRequestsMatchTest` |
| M1 | Düzeltildi | `GET /people/{p}/publications/{id}` yalnız kişinin bağlı olduğu eser (aksi 404). | aynı test |
| M2 | Düzeltildi | `hasPermission('institution', …)` = kurum geneli verilmiş yetki. Atama: hedef kapsamda `access.roles.manage` + rol izinleri ⊆ atayanın o kapsamdaki izinleri (kurum geneli rol yöneticisi muaf: rol tanımlarını zaten düzenler). Uç kararları aşağıda. | `scopedRoleManagersCannotEscalate` |
| M3 | Düzeltildi | `endAffiliation`/`endAppointment` çocuk kaydı yoldaki kişiye bağlı; diğer `{id}/{childId}` uçları (unvan, derece, kimlik, istihdam, dil, araştırma alanı, birlikte kayıtlar) zaten kişiyle süzülüyordu. | `childIdsAreBoundToThePersonInThePath` |
| M4 | Düzeltildi | `user_account.sessions_valid_from`; her istekte `SessionValidityFilter` hesabın ACTIVE ve oturumun bu andan sonra doğrulanmış olduğunu kontrol eder (aksi halde oturum düşer, istek anonim devam eder → `permits()`/`me` anonim görür). Devre dışı bırakma, şifre sıfırlama, şifre değişimi (çağıran oturum hariç), MFA sıfırlama, KVKK silme. | `sessionsEndOnPasswordChangeDisableAndMfaReset` |
| M5 | Düzeltildi | MFA kaydı şifre ister; MFA zorunlu (ayrıcalıklı) hesaplar ayrıca tek kullanımlık kayıt token'ı ister: e-posta (`POST /auth/mfa/enrolment-token`), yönetici (`POST /admin/users/{id}/mfa-enrolment-token`) ya da kurulum sonucu (ilk yönetici). Etkinleştirme ve sıfırlama sonrası kullanıcıya e-posta. | `privilegedMfaEnrolmentNeedsAnEnrolmentToken`, `SetupAndAuthFlowTest`, `SetupCatalogueAndRateLimitTest` |
| M6 | Düzeltildi | Silmede hesap devre dışı + anonim + oturumlar düşer (people → `UserDirectory.eraseForPerson`, identity people'a bağımlı olamaz); eski profil yoluna giden yönlendirmeler (zincir dahil) silinir (olay yalnız yol hash'i taşır); e-posta içeren audit girdileri kişi anahtarlı ya da yalnız hash; silme gerekçesi yalnız SHA-256. | `erasureDisablesTheAccountAndPurgesRedirects` |
| M7 | Düzeltildi | Karar: yeni kişide `publicProfile` kurum ayarı `publicProfileDefault`'tan (kurulum varsayılanı **false**, açık rıza); göç mevcut kişileri değiştirmez. Bölüm görünürlüğü: `employmentPublic`, `languagesPublic` (varsayılan kapalı), `researchAreasPublic` (açık), iletişim mevcut `contactPublic`. Lookup: kurum geneli kişi yöneticisi hepsini; diğerleri public profil + aynı güncel birimdekiler + kendi yönetim kapsamı. | `privacyDefaultsAndRestrictedLookup`, `PeopleCvExtensionsTest` |
| L1 | Düzeltildi | Unutulan şifre (IP + e-posta başına 3/saat), token uçları (IP), kurulum (IP) bütçeleri; yeni token öncekini geçersiz kılmaz (kullanılınca hepsi kapanır). | `SetupCatalogueAndRateLimitTest` |
| L2 | Düzeltildi | Son kabul edilen TOTP adımı saklanır; aynı/eski adım reddedilir. | `TotpServiceTest`, `totpCodesCannotBeReplayed` |
| L3 | Düzeltildi | Hesap yoksa da bcrypt karşılaştırması (başlangıçta üretilen sahte hash). | (zamanlama; kod incelemesi) |
| L4 | Düzeltildi | `RateLimiter`: INCR + PEXPIRE tek Lua çağrısı. | `publicSearchHasACheapBudgetWithAnExpiringCounter` |
| L5 | Düzeltildi | CSV koruması TAB/CR ile başlayan hücreleri de kapsar. | `CsvGuardTest` |
| L6 | Düzeltildi | MAW URL'si yalnız mutlak http(s). | `IngestUrlTest` |
| L8 | Düzeltildi | prod: `springdoc.api-docs.enabled=false`. | `ConfigTreeSecretsTest` |
| L9 | Düzeltildi | Varsayılan profil kaldırıldı; profilsiz başlatma `ProfileGuard` ile durur (yerelde `SPRING_PROFILES_ACTIVE=dev`). | `ConfigTreeSecretsTest.startingWithoutAProfileFailsFast` |
| L10 | Düzeltildi | Üretilen kurulum token'ı loga yazılmaz: 0600 dosya (`app.security.setup-token-file`, varsayılan `<tmp>/rdlultra-setup-token`) + logda dosya yolu ve ilk 4 karakter; `complete` satır kilidi (`SELECT … FOR UPDATE`); IP başına deneme bütçesi. | `setupTokenGuessingIsThrottled` |
| L11 | Düzeltildi | Karar: `stats.level.named`, `stats.export.named`, `stats.class.s1` ayrıcalıklı (MFA'lı oturum). MFA'sız oturum toplam düzeyde (T) kalır. | `AnalyticsGoldenTest`, `DashboardMatrixTest` |
| L12 | Düzeltildi | Audit okuma `audit.read` olarak (filtrelerle) yazılır. | `auditReadsAreAuditedAndOaiAnnouncesOnlyFormerlyPublicDeletions` |
| L13 | Düzeltildi | `publication.oai_exposed` (tetikleyici: bir kez PUBLIC olan); silinmiş/gizlenmiş başlık yalnız bunlar için; COAR kodu normalize + XML kaçışı. | aynı test, `OaiCoarTest`, `PublicSiteFlowTest` |
| U1 | Düzeltildi | `org_unit.name_key` (varsayılan dil, katlanmış); servis `409 duplicate_unit` + `existingId` (oluşturma/ad değiştirme/taşıma/birleştirmede alt birim); kısmi benzersiz indeks `ux_org_unit_parent_name` başlangıçta, yalnız mevcut kopya yoksa kurulur — kopyalar loglanır ve `rdlultra_org_duplicate_units` göstergesinde görünür (göç başarısız olmaz). | `duplicateUnitsAreRejected` |

**Doğrulanmamış maddeler**
- Forwarded başlığı: gerçek bulgu — `framework` stratejisi her başlığa güveniyordu. prod artık `native` (Tomcat RemoteIpValve): `X-Forwarded-For/Proto` yalnız iç ağ (özel/loopback) eşinden kabul, en sağdaki güvenilmeyen adres alınır; RFC 7239 `Forwarded` okunmaz.
- Mail konu CR/LF: konu tek satıra indirilir (kontrol karakterleri boşluk). `MailSafetyTest`.
- S0/S1 küçük n: karar — `staff.*` S0 kadro sayıları (birim, unvan, kadro) zaten kamuya açık kurumsal veri (YÖK yayımlar), bastırılmaz; S2 (cinsiyet, yaş) k-bastırma + tamamlayıcı bastırma (mevcut), yalnız `stats.class.s2` (MFA) ve audit'li. Eser sayıları kamuya açık veridir. Farklı filtrelerle fark alma riski S2 için ayrıcalık + audit ile sınırlandı (kalan risk kabul).
- Public arama `%`/`_`: LIKE kaçışı (public araştırmacı/eser araması, lookup) + IP başına dakikalık bütçe.
- E-posta büyük/küçük harf: `user_account` `lower(email)` benzersiz indeksi V1'de vardı; arama `lower()`; kişi e-postası küçük harfe çevriliyor. Ek değişiklik gerekmedi.
- İletişim formu oltalama: önceki turda (support) rate-limit + doğrulama; bu turda değişiklik yok.
- Kampanya HTML'i: jsoup allow-list (script/style/iframe/olay öznitelikleri yok; link yalnız http(s)/mailto; img yalnız https). Kimlik URL şablonları yalnız mutlak http(s). `MailSafetyTest`, `UrlTemplateTest`.
- Valkey oturum serileştirme: JDK yerine JSON (Spring Security Jackson modülleri + izin listesi doğrulayıcı); istek önbelleği kapalı.

**M2 uç kararları** (`hasPermission('institution', …)` = kurum geneli; `null` = herhangi kapsam, uç kendi süzer)
- `audit.view` (audit arama, kullanıcı lookup): kurum geneli — audit girdileri birim anahtarlı değil.
- `identity.users.manage` (`/admin/users/**`): kurum geneli — hesaplar birime bağlı değil. Kişiye hesap daveti (`/admin/people/{id}/invite`): kişinin güncel biriminde `identity.users.manage` + `people.manage` kapsamı.
- `access.roles.manage`: rol tanımı oluşturma/değiştirme kurum geneli; izin/rol listesi herhangi kapsam; atama/bitirme hedef kapsamda + alt küme kuralı; atama listesi yalnız yönetilen kapsamlar. Görev (appointment) ekleme: birimde roles.manage + türetilen rol için aynı kural; bitirme: görev biriminde.
- `communication.manage`, `support.manage`, `publicsite.manage`, `platform.settings.manage`, `reference.manage`, `forms.manage`, `ingestion.manage`, `stats.period.freeze`: kurum geneli (kurum çapı veri/ayar; birim süzgeci anlamlı değil). `records.manage` bu turda uçta kullanılmıyor.
- `org.units.manage`: kök birim oluşturma kurum geneli; diğer uçlar birim kapsamlı (değişmedi). `people.manage` listesi: herhangi kapsam + kapsam süzgeci (değişmedi).
