# rdl-sis Denetim Raporu — Tekrarlanmayacak Hatalar

> Tarih: 2026-11-05 · Kapsam: `Projeler/rdl-sis` (salt-okunur inceleme, hiçbir dosya değiştirilmedi)
> Yöntem: backend, frontend, form motoru + i18n, entegrasyon/ops ve MAW + SEO için beş paralel kod denetimi.
> Her madde rdl-sis'te kanıtla gözlendi; sağdaki sütun RDL Ultra'daki karşılığıdır.

## 0. Boyut

| Bileşen | Ölçek |
|---|---|
| Backend (Spring Boot 3.5 / Java 21) | 429 Java dosyası, ~68 bin satır, 62 controller, 374 endpoint, 29 JPA entity, 7 ES indeksi |
| Frontend (Next.js 16 / React 19) | 315 TS/TSX dosyası, ~67 bin satır, 253 bileşenin 216'sı `"use client"`, 225 lint sorunu |
| Form motoru | 34 JSON dosyası, 104 tanım / 93 tekil kategori, 795 alan |
| Uydu bileşenler | wos-scopus-bot + Chrome eklentisi (`background.js` 5.089 satır), operator-panel, 2 deploy manager, 3 içe aktarım klasörü, 40 plan dokümanı |
| Test | Backend'de 142 birim testi; servis, güvenlik ve entegrasyon testi yok. Frontend'de hiç test yok. CI hiç çalışmıyor. |

## 1. Veri modeli

| # | rdl-sis hatası | Kanıt | Ultra kararı |
|---|---|---|---|
| D1 | Yayın, proje, ödül gibi her şey tipsiz `FormEntry.data` JSON'unda | `FormEntryRepository` `data->>'doi'` regex; yazar sayısı `split(",")` ile (BUG-065) | Tipli çekirdek tablolar + yalnızca kuruma özel alanlar için doğrulanmış `extra jsonb` |
| D2 | Yayın iki yerde: `StagedPublication` ve `FormEntry pub_*`; aralarında FK yok, DOI/başlık ile eşleşiyor | `SmartPublicationService:641-719`, `PublicationRefreshService` (751 satır) yalnızca senkron için var | Tek `publication` tablosu; harici kayıtlar `publication_source_record` olarak bağlanıyor |
| D3 | Proje üç kategoriye bölünmüş (`projects`, `grants_contracts`, `pub_research_project`) | Skorlama birini, istatistik diğerini okuyor | Tek `project` tablosu + `funding` alt tablosu |
| D4 | Birim üyeliği iki kaynakta: `User.unit` FK ve `ResearcherProfile.faculty` string | Yetki kapsamı string karşılaştırmayla belirleniyor, birim adı değişince kırılıyor | Tek FK: `person_affiliation(unit_id)`; kapsam birim ağacı ID'si ile |
| D5 | Kaynak başına sabit metrik kolonları (`wos*`, `scopus*`, `scholar*`, `rdl*` ×4, 6 adet `citationCount*`) | `ResearcherProfile` ~70 kolon | `metric_observation(entity, source, metric, value, observed_at)` zaman serisi |
| D6 | TEXT kolonda JSON ve CSV (`indexTypes`, `sources`, `authors`, yearly stats) | Bunları onarmak için 432 satırlık `YearlyStatsSanitizer` gerekmiş | Normal form; gerektiğinde `jsonb` + şema |
| D7 | FK stili tutarsız (`@ManyToOne` ile çıplak `UUID userId` karışık), UUID/Long karışık | — | Her yerde UUIDv7 PK; ilişkiler FK |
| D8 | `@Version` hiç yok; `@Async` zenginleştiriciler aynı satırı eziyor (BUG-043) | — | Tüm agregalarda optimistic locking |
| D9 | Dev ortamı `ddl-auto: update`, prod ortamı Flyway `validate`; prod açılışı kırılıyor (BUG-003) | V4 ve V15 migration yorumları bunu itiraf ediyor | Flyway her profilde; Testcontainers ile şema testi |
| D10 | Çok dilli veri üç uyumsuz mekanizmayla tutuluyor (`_en` kolon soneki, form içi `label_xx`, `{tr,en,az}` map); az çoğu yerde yok | Birimde `nameAz` yok; referans listelerinin 31/32'sinde az yok | Tek `LocalizedText {tr,en,az}` tipi + tek çözücü (Java ve TS) |

## 2. Form motoru

| # | Hata | Ultra kararı |
|---|---|---|
| F1 | 11 kategori bayt bayt kopya; hangisinin geçerli olacağı dosya sırasına bağlı | Form tanımı DB'de, sürümlü; build-time doğrulama |
| F2 | Admin form düzenleyemiyor; değişiklik JSON düzenleyip yeniden deploy etmeyi gerektiriyor; seeder her açılışta üzerine yazıyor | Görsel form oluşturucu, taslak → yayın akışı, sürüm geçmişi, geri alma |
| F3 | Sunucu tarafında doğrulama yok: içe aktarımlar ve harvester her JSON'u yazabiliyor | Tüm yazma yolları (UI, import, MAW) aynı doğrulayıcıdan geçer |
| F4 | Şema sürümü yok; anahtar adı değişince veri görünmez oluyor | `schema_version` + kayıtlı dönüştürücüler (migration) |
| F5 | Aynı anahtar farklı formlarda farklı tipte (`role` 22 farklı tipte) | Alan kütüphanesi: ortak alan tanımı bir kez yapılıp yeniden kullanılır |
| F6 | Seçim değeri olarak etiket nesnesi saklanıyor; kimlik İngilizce etiket, etiket değişince veri yetim kalıyor | Değer olarak kod saklanır, etiket okuma anında çevrilir |
| F7 | 32 referans listesi classpath dosyasında; her biri için ayrı endpoint, ayrı fetcher, ayrı kopyala-yapıştır bileşen (~20 kopya) | `ref_list` / `ref_item` tabloları, tek `/ref/{list}` endpoint, tek `<RefSelect>` |
| F8 | "Jenerik" motor aslında jenerik değil: 38 elle yazılmış kart bileşeni, kategori listesi 13 yerde sabit kodlu | Kayıt tipi kayıt defteri (registry): kart, özet şablonu ve kategori grubu metadatadan gelir |
| F9 | `docs/FORM_ENGINE.md` var olmayan API'leri anlatıyor | Doküman koddan üretilir veya test edilir |

## 3. Backend mimarisi

| # | Hata | Ultra kararı |
|---|---|---|
| B1 | God sınıflar: `StatisticsService` 7.277 satır ve ~100 metot, `SmartPublicationService` 2.278 satır ve 16 bağımlılık | Spring Modulith modülleri; modül başına sorgu servisleri; ArchUnit ile sınır kontrolü |
| B2 | Entity'ler doğrudan API'den dönüyor (`User`, `AcademicUnit`, `ResearcherProfile`, `SystemSettings`); şifre hash'i sızmış | DTO zorunlu; ArchUnit kuralı: controller entity döndüremez |
| B3 | Yanıt sözleşmesi tutarsız: 172 adet `Map<String,Object>`, hatalar HTTP 200 + `success:false` olarak dönüyor | RFC 9457 Problem Details; doğru HTTP kodları; OpenAPI'den üretilen tipler |
| B4 | 55 `@RequestBody`'nin yalnızca 17'sinde `@Valid` var | Her girişte Bean Validation; ham `Map` yasak |
| B5 | 33 adet `findAll()` ve N+1: bellekte sayfalama, sayım için liste yükleme | Keyset sayfalama; testte Hibernate istatistikleriyle sorgu sayısı sınırı |
| B6 | `@Transactional` içinde yakalanan hatalar transaction'ı rollback-only yapıyor; 58 yerde hata yutuluyor | Hata yutma yasak (lint); domain hataları tipli |
| B7 | ES indeksi silinip baştan kuruluyor; bu sırada kesinti oluyor (BUG-068) | Okuma modeli outbox'tan beslenir; yeniden kurulum alias swap ile |
| B8 | Kişi verisi 3 ES indeksine, yayın verisi 3 indekse kopyalanıyor; her birinin senkron kodu ayrı | Tek arama portu; ilk aşamada PostgreSQL FTS (bkz. PLAN §4) |
| B9 | Ölü kod: tombstone dosyalar, 410 dönen controller'lar, prod'da `TestController`, mock veri dönen public endpoint | CI'da kullanılmayan kod analizi; mock veri yasak |
| B10 | Birden fazla replikada bellek içi cache ve watchdog bozuluyor (BUG-067) | Paylaşılan cache + ShedLock/advisory lock |
| B11 | Sabit kodlanmış IP adresi, ngrok CORS, `change-me-in-production` gibi varsayılan anahtarlar | Varsayılan sır yok; eksik sırda uygulama açılmaz (fail-fast) |

## 4. Güvenlik

| # | Hata | Ultra kararı |
|---|---|---|
| S1 | Yetkilendirme varsayılan olarak kapalı değil (opt-in): 40 `@PreAuthorize`, 4 farklı stilde; var olmayan `hasRole('ADMIN')` kullanılıyor | Varsayılan red (deny-by-default) + izin (permission) tabanlı RBAC; politika katmanı tek yerde |
| S2 | Birim kapsamı string eşleşmesiyle kontrol ediliyor; IDOR açıkları var (BUG-038/039/054) | Birim ağacı ID'si ile kapsam; her sorguda zorunlu kapsam filtresi; yetki testleri |
| S3 | JWT, JS'in okuyabildiği cookie'de; yetki kontrolü yalnız istemcide yapılıyor | HttpOnly + Secure + SameSite cookie, sunucu oturumu (BFF); sunucu tarafı guard |
| S4 | `?token=` parametresi her endpoint'te kabul ediliyor; refresh token düz metin saklanıyor ve rotasyon yok | Token URL'de taşınmaz; hash'lenmiş, rotasyonlu oturum |
| S5 | `ROLE_BOT` paylaşılan anahtarla tüm korumasız uçlara erişebiliyor | Makine kimlikleri kapsamlı (scoped) anahtarla ve yalnız kendi uçlarına erişir |
| S6 | Kurulum uçları açık, anonim yükleme var, XSS zinciri oluşuyor (BUG-034); SMTP şifresi public uçtan sızıyor (BUG-001) | Kurulum tek seferlik token ile; dosya tipi allowlist + `nosniff`; sırlar şifreli saklanır |
| S7 | Tek tıkla "tüm kullanıcıları sil" butonu; `@Profile("dev")` metotta tanımlı olduğu için etkisiz | Yıkıcı işlemler: soft delete, çift onay, audit ve geri alma |
| S8 | Kök klasörde `.env` yedekleri, `.pem`, `ngrok.yml`, kişisel veri (roster, fotoğraf, CV) | Sırlar yalnız secret store'da; kişisel veri asla repoya girmez; gitleaks + pre-commit |

## 5. Frontend

| # | Hata | Ultra kararı |
|---|---|---|
| U1 | `DynamicFormRenderer` 3.493 satır, 103 `useState`, ~20 kopya combobox | Küçük, test edilebilir alan bileşenleri + alan tipi registry'si |
| U2 | API çağrısı için 4 paralel yol; `BASE` sabiti 12 kez tanımlı; ham `fetch` çağrıları refresh akışını atlıyor | OpenAPI'den üretilen tek istemci; ESLint ile ham `fetch` yasak |
| U3 | TanStack Query kurulu ama tek yerde kullanılıyor; 175 `useEffect` fetch; abort yok | Sunucu bileşenleri + TanStack Query; abort ve hata durumu standart |
| U4 | Public sayfalar tamamen client-side; profil verisi iki kez çekiliyor | Public sayfalar RSC/SSR + ISR |
| U5 | 753 satır sabit Türkçe metin; 135 adet `locale==="tr" ? … : …` (Azerbaycanca kullanıcı İngilizce görüyor) | Tüm metinler mesaj anahtarı; CI'da eksik anahtar ve sabit metin kontrolü |
| U6 | Tasarım sistemi yok: 1.209 keyfi font boyutu, 1.182 sabit renk; dark mode çalışmıyor; tüm UI serif | Token tabanlı tasarım sistemi; tip ölçeği; dark mode baştan |
| U7 | Mobilde panel menüsü yok; erişilebilirlik zayıf (yalnızca 50 `aria-label`) | Mobil öncelikli panel; WCAG 2.2 AA; axe testleri |
| U8 | Kurum markası `NEXT_PUBLIC_*` ile build-time'da gömülü; her kurum için ayrı build | Marka çalışma anında tenant-config API'sinden gelir; tek imaj |
| U9 | operator-panel ayrı bir uygulama: farklı tasarım sistemi, farklı auth | Ayrı panel yok; operasyon ekranları admin alanında, rol tabanlı |

## 6. SEO

| # | Hata | Ultra kararı |
|---|---|---|
| E1 | Public gövdeler client-only; JS çalıştırmayan crawler boş sayfa görüyor | SSR + ISR |
| E2 | Yayın, proje ve birim detay sayfası yok | Her varlık için kalıcı, slug'lı URL |
| E3 | Google Scholar `citation_*` meta yok; ScholarlyArticle JSON-LD yok | Highwire Press meta + schema.org (ScholarlyArticle, Person, CollegeOrUniversity, ResearchProject, Dataset, BreadcrumbList, WebSite) |
| E4 | Birim linkleri 404 veriyor; `az` sayfaları hreflang'de yok ama indekslenebilir (duplicate content) | Tüm diller hreflang'de + x-default; link testi |
| E5 | Sitemap tek dosyada, `lastModified` yok, 5.000 kayıt sınırı var | Varlık başına sitemap index + lastmod |
| E6 | 15 `<img>`'ye karşılık 1 `next/image`; recharts public sayfalarda; mesaj paketinin tamamı her sayfada gönderiliyor | Core Web Vitals bütçesi, `next/image`, namespace bazlı mesaj yükleme |

## 7. Entegrasyon ve operasyon (dağınıklığın kökü)

| # | Hata | Ultra kararı |
|---|---|---|
| O1 | Kök klasör git değil; 5 ayrı repo var; kritik kod (deploy manager) versiyonsuz; CI hiç çalışmıyor | Tek monorepo, tek CI, branch koruması |
| O2 | 3–4 paralel yayın alım hattı (broker + eklenti + operatör, doğrudan kaynaklar, MAW, CV/YÖKSİS) | Tek alım (ingestion) modülü, connector arayüzü; yayın kaynağı **yalnız MAW** |
| O3 | İki compose sistemi, iki deploy manager, broker için hem Windows servisi hem Docker | Tek compose kaynağı + profiller; tek kurulum aracı |
| O4 | 40 plan dokümanı; çoğu eski veya kodla çelişkili; satış materyali teknik dokümanların içinde | `ARCHITECTURE.md` + ADR'ler; plan durumu issue'larda tutulur |
| O5 | Kökte tek seferlik scriptler, commit edilmiş loglar, 158 MB `target/` | Kurallı `.gitignore`; `tools/` altında README'li araçlar |
| O6 | Ürün adı 4 farklı açılımla geçiyor | Tek ad + tek sözlük |

## 8. MAW entegrasyonunda düzeltilecek noktalar

- rdl-sis, MAW modunda da 4 kimliği zorunlu tutuyor; MAW için tek kimlik yeterli.
- Circuit breaker yanlış metoda (batch) bağlanmış; asıl yol korumasız.
- Her senkronda tüm yayınlar çekiliyor; `since` parametresi kullanılmıyor.
- Doğru sözleşme: `docs/spec/maw-contract.md`.

## 9. Korunacak iyi parçalar

- `service/imports/*` connector deseni (`CvConnector`: preview → apply, `ImportJob`/`ImportJobItem`, `ExternalLink` ile kaynak izi). Testli olduğu için model alınacak.
- `SyncAssessor` kuralları (otomatik uygula / kısmi / insan onayı) ve günlük üst sınır.
- `ScoringScheme`: yıl bazlı, JSON kurallı teşvik / doçentlik / atama-yükseltme şemaları.
- `IdentifierCrypto`: TC kimlik no gibi verilerin şifrelenmesi ve HMAC'lenmesi.
- `lib/seo.ts`: XSS-güvenli JSON-LD serileştirme ve `sameAs` üretimi.
- Rol modeli (Rektör, Rektör Yrd., Dekan, Bölüm Başkanı, Sistem Yöneticisi, Araştırmacı, Misafir) ve rol → birim tipi politikası.
