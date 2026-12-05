# RDL Ultra — Ana Plan

> Sürüm: 0.3 · Tarih: 2026-11-05 · Durum: **onaylandı, geliştirme başladı**
> v0.2 değişiklikleri: bağımsız mimari/CRIS incelemesinin bulguları işlendi (§21).
> Doküman haritası: §19.

## 1. Amaç

RDL Ultra, üniversitelerin akademik kadrosunu, araştırma çıktılarını ve kurumsal performansını yöneten bir araştırma bilgi sistemidir (CRIS). rdl-sis'in işlevsel kapsamını eksiksiz korur; kod, veri modeli ve mimari sıfırdan kurulur.

Başarı ölçütleri:

1. **Akademik ciddiyet.** Veri modeli uluslararası CRIS normlarına (CERIF, OpenAIRE) ve bibliyometri ilkelerine (Leiden Manifestosu, DORA) uyar. Üç dildeki terminoloji onaylı sözlükten gelir.
2. **Yönetilebilirlik.** Yöneticiler sistemdeki her veriyi arayüzden düzenleyebilir. Her değişiklik audit kaydı üretir ve telafi edici sürümle geri alınabilir.
3. **Taşınabilirlik.** Form tanımları, referans listeleri ve kurum yapılandırması sürümlü paketler olarak dışa/içe aktarılır ve yedeklenir.
4. **Keşfedilebilirlik.** Public sayfalar sunucuda render edilir. Google Scholar, schema.org ve OpenAIRE meta verileri eksiksizdir.
5. **MAW ile %100 uyum.** Entegrasyon `spec/maw-contract.md`'ye birebir uyar ve sözleşme testleriyle korunur.
6. **Doğru istatistik.** Her gösterge tek tanımlıdır, kaynağı ve hesaplama yöntemiyle gösterilir, bağımsız bir doğruluk kahinine (oracle) karşı test edilir.
7. **Düzen.** Tek repo, tek CI, tek kurulum ve güncelleme yolu. Kökte başıboş dosya yoktur.
8. **Performans.** Public LCP < 2 s; panel etkileşimi < 200 ms; API p95 < 300 ms. Hedef ölçek: kurum başına **10.000 kişi, 200.000 eser**.

## 2. Mimari ilkeler (pazarlıksız)

| # | İlke | Uygulama |
|---|---|---|
| P1 | **Modüler monolit** | Spring Modulith ile modül sınırları test edilir. Modüller yalnız açık API ve olaylarla konuşur. |
| P2 | **Tipli çekirdek, esnek kenar** | Puanlanan, sayılan, tekilleştirilen ve dışa aktarılan her şey tipli tablodadır. Kuruma özel alanlar `extra jsonb`'de tutulur ve JSON Schema ile doğrulanır. |
| P3 | **Tek doğruluk kaynağı** | Her bilgi tek yerde tutulur. Arama ve istatistik türetilmiş okuma modelleridir. |
| P4 | **Alan düzeyinde köken (provenance)** | Her değer nereden geldiğini bilir (MAW / kullanıcı / admin düzeltmesi / türetilmiş). Öncelik: `admin düzeltmesi > kullanıcı girişi > MAW > türetilmiş`. Senkron, elle düzeltilmiş alanı ezmez. |
| P5 | **Varsayılan red** | Her endpoint açık izin ister. Kapsam (birim ağacı) merkezi politika katmanında uygulanır. |
| P6 | **Sözleşme öncelikli API** | OpenAPI 3.1 → üretilen TS istemcisi. Hatalar RFC 9457 Problem Details. |
| P7 | **Her şey denetlenir** | Her yazma işlemi audit kaydı üretir. Geri alma, telafi edici yeni sürümdür. Geri alınamayan işlemler (e-posta, MAW silme) açıkça listelenir ve ek onay ister. |
| P8 | **Dil birinci sınıf** | tr, en ve az desteklenir. **Zorunlu diller kurum ayarıdır** (ör. AZ kurumu: az + en zorunlu, tr isteğe bağlı). Eksik zorunlu çeviri yayını engeller. |
| P9 | **Konfigürasyon çalışma anında** | Marka ve ayarlar DB'dedir. Tüm kurumlar tek imajı kullanır. |
| P10 | **Test kapısı** | Mimari, yetki, sözleşme (MAW), uçtan uca ve erişilebilirlik testleri CI'da zorunludur. |
| P11 | **Doküman koddan doğar** | Kararlar ADR'lerde tutulur. API ve form dokümanları üretilir. |
| P12 | **Kişisel veri silinebilir** | Audit ve geçmişteki kişisel veriler kişi başına anahtarla şifrelenir. KVKK silmede anahtar yok edilir (crypto-shredding). |

## 3. Teknoloji yığını

| Katman | Seçim | Gerekçe ve not |
|---|---|---|
| Backend | **Java 25 LTS, Spring Boot 4.x, Spring Modulith, Spring Security 7** | Ekibin bildiği yığın. Modulith sınırları test eder. |
| Veri erişimi | JPA (Hibernate 7) yazma tarafı + jOOQ / native SQL okuma ve analitik tarafı | |
| Veritabanı | **PostgreSQL 17+** (`ltree`, `pg_trgm`, ICU collation), Flyway | Sıralama: dile göre ICU collation (`tr-TR`, `az-Latn-AZ`, `en`); dile özel indeksler. |
| Arama | **PostgreSQL FTS + trigram**, arama portu soyut tutulur | Kurallar: tek immutable `fold()` fonksiyonu (İ/I/ı/i→i, ə→e, ş→s, ç→c, ğ→g, ö→o, ü→u; Kiril→Latin), indeks ve sorgu tarafında aynı. Satır diline göre TS config (english / turkish / russian / simple). İsimler köklenmez (simple + folded + trigram). **F3 sonunda 200k eserle performans kapısı.** Geçemezse OpenSearch adaptörü. |
| Olaylar | Spring Modulith event publication registry + **kendi yeniden deneme / DLQ katmanı** | Tamamlanan kayıtlar silinir veya arşivlenir. Projeksiyonlar durum tabanlıdır (§5.1). |
| Cache ve kilit | Valkey/Redis: cache, oturum, rate limit, **MAW token kovası**, SSE fan-out (pub/sub), Next.js paylaşımlı ISR cache. Ayrıca ShedLock. | |
| Dosya | S3 uyumlu depolama (SeaweedFS / MinIO / Garage), imzalı URL | |
| Frontend | **Next.js 16 (App Router, RSC), React 19, TS strict, Tailwind v4, Radix + kendi tasarım sistemi, TanStack Query, react-hook-form + zod, next-intl** | Çoklu replika için Redis cache handler ve yayın (broadcast) revalidation |
| API istemcisi | OpenAPI → **orval** (TS istemci + zod) | |
| Atıf | CSL-JSON + citeproc (APA 7, Chicago, IEEE, MLA, Vancouver, Harvard); BibTeX/RIS dışa aktarma | |
| Rapor | PDF: Typst veya openhtmltopdf · XLSX: Apache POI (SXSSF) | |
| Gözlemlenebilirlik | OpenTelemetry, Micrometer, yapılandırılmış log | |
| Test | JUnit 5, Testcontainers, ArchUnit, Modulith Scenario, Playwright, axe-core, Vitest, k6 | |
| Paketleme | Docker, tek `compose.yaml` + profiller, GitHub Actions, sürümlü yayınlar | |

## 4. Repo yapısı (monorepo)

```
rdlsis-ultra/
├── apps/
│   ├── api/                 # Spring Boot modüler monolit
│   └── web/                 # Next.js: public portal + araştırmacı paneli + yönetim paneli
├── packages/
│   ├── api-client/          # OpenAPI'den üretilir (commit edilmez)
│   ├── design-system/       # Token'lar, bileşenler, ikonlar
│   └── i18n/                # Mesajlar (tr/en/az), akademik sözlük, doğrulayıcı
├── catalog/                 # Kurulumla gelen paketler (namespace: core:)
│   ├── forms/  reference/  regions/
├── infra/
│   ├── compose/  docker/  proxy/
│   └── upgrade/             # Sürüm yükseltme: ön-yedek, migration kuru çalıştırma, sağlık kapısı
├── tools/
│   └── migrate-rdlsis/      # rdl-sis → Ultra göç aracı (kaynak salt-okunur)
├── docs/
│   ├── PLAN.md  adr/  spec/  analiz/  glossary/
└── .github/workflows/
```

Kurallar:

- Kökte yalnız README ve yapılandırma dosyaları bulunur.
- Log, build çıktısı, `.env`, `.pem`, kişisel veri ve ekran görüntüsü commit edilmez. gitleaks ve pre-commit bunu engeller.
- Kurum verileri repoya girmez.

## 5. Backend modülleri

| Modül | Sorumluluk |
|---|---|
| `platform` | Kurum yapılandırması, marka, özellik bayrakları, public capabilities sözleşmesi, şifreli sırlar, kurulum, sürüm/yükseltme durumu |
| `identity` | Kullanıcı, oturum, parola, MFA, SSO eklentisi, API anahtarları |
| `access` | Rol, izin atomları, kapsam, politika, vekâleten düzenleme; **yönetici yetkisinin idari görev kaydından otomatik türetilmesi** (süreli, vekâletli); veri sınıfı (S0–S3) zorlaması ([spec/istatistik-roller-panolar.md](spec/istatistik-roller-panolar.md)) |
| `organization` | Birim ağacı, birim tipleri, `unit_lineage` (birleşme/bölünme) |
| `people` | Kişi, isim varyantları ve transliterasyon, kimlikler (ORCID OAuth doğrulamalı), görev geçmişi, **akademik unvan / kadro-görev / bilimsel derece ayrı**, e-postasız bekleyen kişiler, fotoğraflar, slug |
| `reference` | Referans listeleri (namespace'li kodlar `core:` / `inst:<ror>:`), bölge katmanları, kesişim (crosswalk) tabloları |
| `records` | Kayıt tipi registry'si, sürümlü form tanımları, doğrulama, `extra` alanlar, `.rdlpack` paketleri |
| `scholarly` | Eser, katkıcı, mecra, kimlikler, **eserler arası ilişkiler**, **tam metin dosyaları** (sürüm, lisans, ambargo, erişim), atıf biçimleme, alan düzeyi köken ve düzeltmeler |
| `projects` → `activities` | Proje, fon (ROR + Funder ID), bütçe, ortaklar. **Uygulamada `activities` modülüne katıldı:** proje, fikri mülkiyet, danışmanlık, ders, ödül ve faaliyet tek `cv_record` tablosunda (çekirdek tür + tipli kolonlar), katılımcılar `record_participant` ile. Eser–proje bağı F6 sonrası. |
| `activities` | Eğitim, ders, tez danışmanlığı, ödül, patent, editörlük, hakemlik, uzun kuyruk faaliyetler |
| `ingestion` | Connector çerçevesi: **MAW** (yayın verisinin tek otomatik kaynağı), ORCID, YÖKSİS, YÖK Akademik, CV dosyası, CSV. Manuel giriş için arama connector'ları (Crossref, DataCite, PubMed, arXiv, TR Dizin). Ayrıca aday kayıtlar, değerlendirici, gelen kutusu, ret hafızası, toplu geri alma, gölge (shadow) raporu, **MAW hız bütçesi**. |
| `theses` | Tez arşivi entegrasyonu (rdl-sis `THESIS_API_BASE` karşılığı; karar K18) |
| `metrics` | Metrik gözlemleri (zaman serisi), RDL Newton bileşik göstergesi, performans karşılaştırması |
| `analytics` | Olgu tabloları, metrik sözlüğü, sorgu motoru, dönem dondurma, mutabakat (`spec/istatistik.md`) |
| `reporting` | Rapor tanımları, PDF/XLSX, zamanlanmış raporlar |
| `publicsite` | Public okuma API'si, SEO, sitemap, OAI-PMH, CMS (ana sayfa, hakkında, SSS, iletişim), eski URL 301 tablosu |
| `search` | Arama portu + PostgreSQL adaptörü |
| `communication` | E-posta şablonları, toplu e-posta, **uygulama içi bildirim merkezi** (gelen kutusu, okundu bilgisi, tercihler), SSE |
| `support` | Destek talepleri (giriş yapmış ve anonim, takip bağlantılı), iletişim formu (rate limit + spam koruması) |
| `audit` | Audit kaydı (kişisel veri alanları kişi anahtarıyla şifreli), sürüm geçmişi, geri alma, yedekleme işleri |

### 5.1 Olay ve projeksiyon kuralları

- Domain değişikliği ile olay aynı transaction'da yazılır.
- **Projeksiyonlar durum tabanlıdır.** Olay yalnız "X değişti" der. Tüketici agregayı ID ile yeniden okur ve `version` eskiyse işlemi atlar. Böylece olay sırası ve tekrar teslim zararsızdır.
- Toplu değişiklikler birleştirilir. Örnek: senkron sonunda tek `ResearcherWorksSynced(researcherId, changedIds[])` olayı üretilir; eser başına olay üretilmez.
- Yeniden deneme ve DLQ: üstel geri çekilme, 10 deneme, ölü mektup ekranı ve yeniden oynatma. Bu katman Modulith üzerine kendimiz yazılır.

## 6. Veri modeli (çekirdek)

**Ortak alanlar:**

- `id uuid v7`, `public_id` (kısa, kalıcı; URL'de kullanılır)
- `created_at/by`, `updated_at/by`, `version`, `deleted_at`
- `visibility`
- alan düzeyi köken: `field_provenance jsonb` + `field_override` tablosu

| Agrega | Ana alanlar |
|---|---|
| `institution` | Ad (LocalizedText), kısa ad, ROR, ülke, logo, renkler, alan adı, zorunlu diller, fallback zinciri, bölge profili (TR/AZ), ad varyantları ve adres eşleme sözlüğü (E2 kümesi için) |
| `org_unit` | Ad (LocalizedText), tip (ref; Rektörlük, Fakülte, Enstitü, YO, MYO, Bölüm, Anabilim Dalı, Program, Araştırma Merkezi, Koordinatörlük, İdari Birim), üst birim, `path ltree`, kod, geçerlilik tarihleri, YÖKSİS birim ID |
| `person` | Ad, soyad, baba adı (AZ; atıf adına karışmaz), isim varyantları (otomatik transliterasyon + elle), e-posta (isteğe bağlı: bekleyen kişi), foto, slug (dil bağımsız, çakışma kuralı: ad-soyad, sonra ad-soyad-2), biyografi, uzmanlık alanları, `maw_external_ref` (açık kolon; rdl-sis'ten aynen kopyalanır), `maw_researcher_id` |
| `academic_title_history` | Akademik unvan (ÜAK / AAK sistem kodu), veriliş tarihi |
| `affiliation` | Kişi ↔ birim, kadro/görev (ref), başlangıç–bitiş, birincil mi, yüzde (ortak atama) |
| `admin_appointment` | İdari görev (dekan, bölüm başkanı, rektör yardımcısı…; ref), birim, başlangıç–bitiş, vekâlet mi; görev tipi → yetki rolü eşlemesiyle istatistik ve yönetim yetkisini doğurur |
| `degree` | Bilimsel derece (lisans, YL, doktora / fəlsəfə doktoru, elmlər doktoru), alan, kurum (ROR), yıl, ülke |
| `identifier` | Sahip, şema, değer, **doğrulama yöntemi** (ORCID OAuth / admin / kaynak / elle), kaynak; hassas değerler şifreli |
| `publication` | Tür (ref), alt tür, başlık + `original_language`, çeviriler (köken: yazar / kaynak / makine; makine çevirisi asla `citation_title` olmaz), özet, dil (ISO 639), yıl, tarih + hassasiyet, mecra, cilt/sayı/sayfa, **kapsam** (ulusal/uluslararası), **hakemli mi**, **bildiri biçimi** (tam metin/özet), davetli mi, basılı/elektronik, açık erişim (normalize), geri çekilmiş mi, `extra` |
| `publication_contributor` | Sıra, kaynaktaki ad, kişi FK, ORCID, CRediT rolü, sorumlu yazar mı, adres metni, eşleşen kurum mu |
| `publication_identifier` | DOI (normalize: `https://doi.org/` soyulur, küçük harf, kayıt ajansı kontrolü; kısmi tekil indeks), WoS UT, Scopus EID, PMID, OpenAlex, ISBN, `maw_publication_id` |
| `publication_relation` | Eser ↔ eser: preprint→yayımlanmış sürüm, düzeltme→orijinal, bölüm→kitap, veri seti→makale, geri çekme→orijinal. Sayımda "sürüm" ilişkili eserler tek sayılır. |
| `publication_source_record` | Kaynak, ham yük, ilk/son görülme, eşleşme kuralı |
| `full_text_file` | Eser, dosya, sürüm (gönderilen / kabul edilen / yayımlanan), lisans (CC kodu), ambargo bitişi, erişim (açık / kurum içi / kapalı), Sherpa politikası notu, kapak görseli |
| `rejected_match` | Kişi + eser kimlikleri (`maw_publication_id` + DOI/UT/EID): reddedilen eser bir sonraki senkronda geri gelmez |
| `venue` / `venue_metric` | ISSN-L, ISSN, eISSN, yayıncı, kaynak ID'leri / yıl, kaynak, çeyreklik, değer, kategori |
| `metric_observation` | Varlık, kaynak, metrik, değer, gözlem tarihi, kaynak tarihi |
| `project` | Başlık, fon kuruluşu (**ROR**, Funder ID takma ad), program, hibe no, kapsam, bütçe (`numeric(18,2)` + ISO 4217), tarihler, durum, rol, ortaklar, ilişkili eserler |
| `activity` | Kayıt tipi, olay mı süreli mi, tarih aralığı + hassasiyet, kurum, ülke, rol, `extra` |
| `record_type` / `form_definition` | Kod, grup, çekirdek eşleme, kart özeti şablonu, YÖKSİS eşlemesi / sürüm, durum, JSON Schema, UI şeması |
| `ref_list` / `ref_item` / `crosswalk` | Namespace'li kod, etiketler (tr/en/az), bölge / sistemler arası eşleme (TR unvan ↔ AZ unvan; YÖKSİS değer ↔ ref kodu) |
| `translation_override` | Mesaj anahtarı, dil, değer, durum |
| `harvest_request` | MAW istek ID, durum, ilerleme, değerlendirme, fark, watermark (= MAW `requested_at` − kayma payı) |
| `audit_event` | Aktör, vekil, eylem, varlık, fark (kişisel alanlar şifreli), gerekçe |
| `url_redirect` | Eski yol → yeni yol (rdl-sis URL'leri, değişen slug'lar, birleşen eserler/birimler) |

`LocalizedText = jsonb {tr, en, az}` + tek `resolve(locale, fallbackChain)` fonksiyonu (Java ve TS).

## 7. Form yönetimi

### 7.1 Katmanlar

```
Kayıt tipi
  ├── Çekirdek alanlar   kilitli; tipli kolonlara eşlenir (MAW, SEO ve istatistik bunlara dayanır)
  ├── Kurum alanları     serbest; extra jsonb
  └── Form tanımı        sürümlü yerleşim, zorunluluk, koşullar, yardım metinleri
```

### 7.2 Form oluşturucu

- Sürükle-bırak; alan kütüphanesi.
- Alan tipleri:
  - temel: metin, çok dilli metin, uzun metin, sayı, para, hassasiyetli tarih, tarih aralığı (devam ediyor), evet/hayır, URL, e-posta
  - kimlik: DOI, ISBN, ISSN, ORCID
  - seçim: referans seçimi, kişi seçimi (kurum içi + harici), birim seçimi
  - diğer: dosya, etiket, tekrarlayan grup, SDG
- Doğrulama kuralları, `visibleIf` / `requiredIf`.
- Kurumun zorunlu dillerinde etiketler (P8).
- Canlı önizleme: araştırmacı formu + public kart.

### 7.3 Sürümleme

- Durumlar: taslak → yayında → emekli. Her kayıt kendi `schema_version` değerini taşır.
- Uyumsuz değişiklik dönüştürme kuralı ister. Kuru çalıştırma, toplu uygulama ve kaldığı yerden devam vardır.
- Geri alma: önceki sürüm + ters dönüşüm, ya da anlık görüntüden geri yükleme.

### 7.4 Taşınabilirlik ve yedek

- **`.rdlpack`:** manifest (paket format sürümü, asgari uygulama sürümü, sağlama toplamı, kaynak kurum) + kayıt tipleri + formlar + bağımlı referans listeleri + çeviriler.
- **Sürüm uyumu:** eski format paketler yükselticilerle (upgrader) içe alınır.
- **Namespace:** kuruma özel kodlar `inst:<ror>:` önekli olduğu için kurumlar arası çakışma olmaz.
- **İçe aktarma:** çakışma analizi → alan bazında karar → taslak olarak al → yayınla.
- **Otomatik yedek:** her yayında anlık görüntü; zamanlanmış tam yedek.

### 7.5 rdl-sis kategorilerinin sadeleştirilmesi

- 23 yayın kategorisi → tek `publication` + tür.
- 3 proje kategorisi → tek `project`.
- Uzun kuyruk faaliyetler → `activity` + kayıt tipi.
- 11 kopya kategori birleşir.
- Eşleme `tools/migrate-rdlsis` içinde tutulur.

## 8. Yönetim paneli: her veri düzenlenebilir

### 8.1 Ortak çerçeve

Her agrega için aynı bileşenler sunulur:

- liste: filtre, sıralama, kolonlar, kayıtlı görünümler, dışa aktarma
- detay ve düzenleme
- toplu işlemler
- geçmiş ve geri alma
- çöp kutusu
- **alan köken göstergesi:** "MAW'dan geldi / admin düzeltti"

### 8.2 Kapsam

| Alan | Düzenlenebilir |
|---|---|
| Kurum | Ad, logo, renkler, iletişim, alan adı, zorunlu diller, bölge profili, SMTP, depolama, MAW ayarları, özellik bayrakları, kurum ad varyantları ve adres eşleme sözlüğü |
| Organizasyon | Birim ağacı (taşı, birleştir, böl, pasifleştir), tipler, kadro ve görev tanımları |
| Kişiler | Tüm profil alanları, kimlikler, unvan / kadro / derece geçmişleri, görevler, foto (tekli ve **toplu yükleme**, isim ve dosya eşleme), slug (tekli ve toplu atama), hesap durumu (aktif/pasif, toplu), parola ve MFA sıfırlama, **toplu davet**, **e-postasız bekleyen kişiler** (e-posta ata, sonra davet et) |
| Vekâleten düzenleme | Araştırmacının tüm kayıtları onun adına düzenlenebilir; audit'li ve süreli |
| Akademik kayıtlar | Eser, proje ve faaliyetler: oluştur, düzenle (**alan düzeltmesi senkronda korunur**), birleştir, eser ilişkisi kur, sahip değiştir, gizle; tam metin dosyaları ve erişim |
| Yayın operasyonları | Çeyreklik düzeltmesi, yazar eşleşme düzeltmesi, kopya adayları, bayat bekleyenler temizliği, **otomatik uygulama toplu geri alma**, gölge mod fark raporu, düzeltme kayması raporu (MAW'ın artık farklı söylediği düzeltmeler) |
| Mecralar | Dergi, konferans, yayınevi; ISSN ve metrik düzeltmesi |
| Referans listeleri | Tümü (tr/en/az), kesişim tabloları, içe/dışa aktarma |
| Formlar | Form oluşturucu |
| Roller ve izinler | Roller, izin setleri, rol → birim tipi kuralları, ek kapsam atamaları |
| Çeviriler ve sözlük | Arayüz metni düzeltmesi (override), terim sözlüğü, eksik çeviri raporu, dil editörü onay akışı |
| Public site | Ana sayfa blokları, hakkında, SSS, iletişim rehberi, duyurular, öne çıkan araştırmacılar |
| İletişim | E-posta şablonları, toplu e-posta (taslak, test gönderimi, zamanlama, iptal), bildirim türleri |
| Bileşik göstergeler | RDL Newton ağırlıkları ve eşikleri |
| İstatistik | Metrik etiketleri ve açıklamaları, varsayılan kaynaklar, mahremiyet eşiği, kur tablosu, pano yerleşimi, dönem dondurma |
| Entegrasyon | MAW sağlık durumu ve hız bütçesi, hasat takvimi, değerlendirici modu, gelen kutusu, kimlik ve birleştirme adayları; YÖKSİS ve diğer connector'lar |
| Destek | Talepler, kategoriler, hazır yanıtlar, iletişim formu mesajları |
| Sistem | Yedekler, geri yükleme, audit, işler, DLQ, sürüm ve yükseltme durumu |

## 9. Diller ve akademik dil

1. **Diller:** tr, en, az (Latin). Zorunlu diller kurum ayarıdır. İçerik dili olarak ayrıca Rusça desteklenir (AZ kurumlarında sık).
2. **Akademik terim sözlüğü** (`packages/i18n/glossary`):
   - Kanonik terimler ve karşılıkları: tanım, kullanım notu, kaynak (YÖK ve ÜAK mevzuatı, AAK ve ETN mevzuatı, CRediT, OECD FORD).
   - **Unvan, kadro ve derece sistemleri birbirine eşitlenmez.** Her sistemin kendi kodları vardır; TR ↔ AZ ↔ EN arasında *kesişim* (crosswalk) tablosu ve denklik notu tutulur. "Dr. Öğr. Üyesi = Baş müəllim" gibi birebir eşitleme yapılmaz.
   - Örnek terimler: *hakemli dergi / peer-reviewed journal / rəyçili jurnal*; *atıf / citation / istinad*.
   - CI, mesaj kataloglarında yasaklı varyantları yakalar.
3. **Üslup rehberi:** resmî, akademik dil. ICU ile tarih ve sayı biçimleri. Dile göre sıralama (ICU `tr`, `az`).
4. **İsimler:**
   - TR ve AZ transliterasyon kurallarıyla otomatik isim varyantları üretilir: ı→i, ş→s/sh, ç→c/ch, ğ→g/gh, ə→a/e, x→kh, q→g; Kiril ↔ Latin (Əliyev / Aliyev / Aliev / Алиев).
   - AZ baba adı ("oğlu / qızı") atıf adına karışmaz.
5. **Çeviri iş akışı:** taslak → gözden geçirildi → onaylandı. az ve en metinleri dil editörü onayı ister. **Dil editörü ve sözlük çalışması F0'da başlar**, çünkü unvan/kadro/derece modeli buna bağlıdır.
6. **Kontroller:** eksik zorunlu dil, kullanılmayan anahtar, sabit metin ve `locale === 'tr' ?` kalıbı CI'da hata verir.

## 10. Akademik standartlar

- **Kimlikler:**
  - DOI: normalize; Crossref veya DataCite çözümleme kontrolü.
  - ORCID: checksum + **OAuth "collect & connect"** ile doğrulanmış kimlik. Yalnız doğrulanmış ORCID otomatik eşleşmede kullanılır. İsteğe bağlı member API ile görev bilgisi ORCID'e gönderilir.
  - ROR: kurumlar ve **fon kuruluşları** (Crossref Funder ID takma ad olarak).
  - Diğer: ISSN-L, ISBN-13, ISO 3166 / 639 / 4217.
- **Sınıflamalar:** OECD FORD, WoS / ASJC kategorileri, SDG, YÖK temel alanları (TR), AAK ihtisas şifreleri (AZ).
- **Eser ilişkileri** (CERIF tarzı): preprint ↔ yayımlanmış sürüm tek eser olarak sayılır.
- **Katkıcı rolleri:** CRediT. **Atıf biçimleri:** CSL. **Dışa aktarma:** BibTeX, RIS, CSL-JSON.
- **Açık bilim ve birlikte çalışabilirlik:**
  - OAI-PMH: `oai_dc`, `oai_openaire` (OpenAIRE Literature Guidelines v4), `oai_cerif_openaire` (OpenAIRE CRIS Guidelines). DataCite biçimi yalnız kurum DOI basıyorsa sunulur. OpenAIRE validator ile doğrulanır.
  - Tam metin: sürüm, lisans, ambargo.
- **Bibliyometri ilkeleri:**
  - Leiden Manifestosu ve **DORA**: bireysel değerlendirmede dergi düzeyi metrik (çeyreklik, JCI) tek başına kullanılmaz. Karşılaştırma ekranları bu ilkeyi açıklar.
  - Kaynaklar toplanmaz. Atıf penceresi göstergeleri sunulur. FWCI için medyan ve ">1 oranı" varsayılandır.
  - Kesirli sayımın adı "tam-normalize kesirli sayım"dır (n, dış yazarları da içerir).
- **Metrik gösterimi:** kaynak + tarih + kapsama oranı.

## 11. MAW entegrasyonu

Ayrıntı: `spec/maw-contract.md`, `spec/maw-metrik-semantigi.md`.

- **Kaynak:** yayın verisinin tek otomatik kaynağı MAW'dır. Broker, eklenti ve operator-panel kapsam dışıdır. Manuel girişte arama connector'ları (Crossref vb.) yalnız ön doldurma içindir.
- **Model:** pull. Kayıt `/ext/updates` (gerekirse batch), durum toplu poll ile alınır (`GET /ext/requests?ids=` ≤ 100; kullanıcı başına poll yoktur, canlı ilerleme tek ortak poller'dan SSE ile yayılır). Ardından `/profile` ve `/publications?since=`.
- **Kimlik girdisi:** MAW yalnız `orcid`, `scopus_id`, `wos_id` ve `scholar_id` kabul eder ve **bunlardan en az biri zorunludur**. Kimlikler MAW'da yalnız eklenebilir, silinemez (düzeltme için MAW'a talep var, §8). `create_if_missing=true` açıkça gönderilir. `title` ve `department` MAW'da yalnız boşsa yazılır.
- **Join anahtarı:** `maw_external_ref` açık kolondur. rdl-sis'ten `rdl:<rdl-sis user UUID>` değeri aynen kopyalanır; yeni kişiler için `rdl:<person uuid>`.
- **Hız bütçesi:**
  - Redis token kovası ~100/dk (MAW sınırı 120/dk, tüm replikalar ortak).
  - Öncelik şeritleri: kullanıcı isteği > poll > artımlı çekim > haftalık tam çekim > mutabakat.
  - Mutabakat son çekilen `overview`'u kullanır, yeniden çağrı yapmaz.
- **Hasat temposu ile veri çekimi ayrı kavramlardır:**
  - **Hasat** (MAW'ın kaynaklara gitmesi): kurum ayarlı tempo. Öneri: hafta içi günde 50 araştırmacı → 2.000 kişide ~8 haftalık döngü. Kullanıcı isteği her zaman öncelikli.
  - **Tam çekim** (MAW'dan Ultra'ya): haftalık, güne yayılmış.
- **Watermark:** MAW `request.requested_at` − 10 dk. Ultra saati kullanılmaz.
- **Birleşme ve kaldırma:** kaybolan bir `maw_publication_id`'nin DOI/UT/EID'i kalan bir eserle eşleşiyorsa "kaldırıldı" değil "birleşti" sayılır.
- **Ret hafızası:** reddedilen eser bir daha gelen kutusuna düşmez.
- **Değerlendirici:** `assessor-1` kuralları. Göç edilen araştırmacılar için **ilk senkron taban çizgisi** göçte tohumlanır, gelen kutusu taşmaz. Otomatik uygulama sınırının birimi **araştırmacı/gün**dür (öneri 300). Toplu geri alma vardır. Gölge modu fark raporu vardır.
- **Sözleşme:** `schema_version != 1` ise işlem reddedilir ve alarm üretilir (fail-closed). Dil değerleri ISO 639'a normalize edilir.
- **Sahiplik ve pozisyon:** MAW'ın birleştirilmiş sahip bloğu kabul edilir. Kaynak bazlı veri gelene kadar Ultra kendi kuralını uygulamaz.
- **Ölçüm:** "A3 < 60 sn" ölçümü MAW isteğinin `done` olduğu andan başlar.
- **KVKK:** kişi silinirse `DELETE /ext/researchers/{id}` çağrılır.
- **MAW'a iletilecek geliştirme talepleri** (maw-metrik §8): yazar başına yapısal kurum bilgisi (ROR, ülke), Scopus belge düzeyi adresler, TR Dizin çok dilli başlıklar, `openalex` / `trdizin_author` girdisi, kimlik silme ucu, atıf yapan eser listesi (indeks, yıl, öz-atıf), kaynak bazlı sahip blokları, WoS ülkeleri.

## 12. SEO ve keşfedilebilirlik

| Konu | Uygulama |
|---|---|
| Render | RSC + ISR. Redis paylaşımlı cache ve yayın revalidation. Revalidation birleştirilir (debounce). Yalnız metrik değişiminde birim ve ana sayfa yeniden üretilmez; sayaçlar önbellekli API segmentinden gelir. |
| URL | `/{locale}/arastirmaci/{slug}`, `/{locale}/yayin/{public_id}-{orijinal-baslik-slug}`, `/{locale}/proje/{public_id}-{slug}`, `/{locale}/birim/{slug}`. Slug her dilde aynıdır; yol segmentleri yerelleşir. |
| Eski URL'ler | rdl-sis URL'leri (`/{locale}/researcher/{slug}`, `/units`…) için 301 tablosu, göçte doldurulur. Değişen slug ve birleşen kayıtlar da 301 ile yönlenir. |
| Meta | Başlık, açıklama, canonical, hreflang (kurumun sunduğu diller + x-default), OpenGraph, `summary_large_image` |
| Google Scholar | Highwire `citation_*` meta **yalnız eserin kanonik dil URL'sinde** üretilir (kurumun birincil dili), böylece Scholar kaydı bölünmez. `citation_pdf_url` yalnız açık erişimli ve ambargosu bitmiş tam metinde verilir. |
| JSON-LD | `ProfilePage` + `Person` (araştırmacı), `ScholarlyArticle` / `Book` / `Chapter` / `Thesis`, `CollegeOrUniversity` (ROR), `ResearchProject`, `Dataset`, `BreadcrumbList`, `WebSite` + `SearchAction`; XSS-güvenli serileştirme |
| Sayfalama ve filtre | Sayfalı listeler kendine canonical verir. Filtreli görünümler `noindex` olur ya da filtresiz listeye canonical verir. |
| Sitemap | Sitemap index → varlık × dil parçaları, `lastmod` ile |
| robots | Panel, API ve arama sonuçları `noindex` |
| OG | Dinamik OG görseli |
| Performans | LCP < 2 s, CLS < 0.05, INP < 200 ms; `next/image`; minimum JS; grafikler lazy yüklenir |
| Açık arşiv | OAI-PMH (§10) |

## 13. Güvenlik ve uyum

- **Kimlik doğrulama:** HttpOnly + Secure + SameSite=Lax cookie, sunucu oturumu, CSRF. Yönetici rollerinde MFA zorunlu. SSO eklenti olarak.
- **Yetkilendirme:** izin tabanlı RBAC + birim kapsamı. Kapsam repository katmanında zorunlu uygulanır. Her endpoint için yetki testi.
- **Makine erişimi:** kapsamlı, hash'li ve rotasyonlu API anahtarları.
- **Sırlar:** zarf şifreleme. Varsayılan sır yoktur, eksikse uygulama açılmaz (fail-fast).
- **KVKK / GDPR:**
  - veri envanteri ve açık rıza metinleri
  - dışa aktarma ve silme talepleri
  - crypto-shredding (audit ve geçmiş)
  - yedek ve PITR saklama süreleri: silinen kişinin verisi en fazla saklama süresi kadar yedekte kalır, bu süre politikada açıkça yazılır
  - TC kimlik no şifreli + HMAC
  - loglarda kişisel veri maskeleme
- **Dosyalar:** MIME allowlist, boyut sınırı, imzalı URL, ayrı bucket'lar, `nosniff`.
- **Rate limit ve spam:** giriş, destek, iletişim formu ve public arama. Anonim formlarda ayrıca captcha'sız koruma (honeypot + zaman tabanlı token) ve e-posta doğrulamalı takip bağlantısı. Açık e-posta röle riski yoktur.
- **Bağımlılık ve imaj taraması:** Renovate, OWASP dependency-check, gitleaks, imaj taraması.

## 14. Performans

- İstatistik projektörlerle güncellenen özet tablolardan okunur. PostgreSQL MV artımlı yenilenemediği için MV ana yol değildir. `pg_ivm` değerlendirilir.
- Önbellek sürümü **metrik ailesi başına** tutulur; bir senkron tüm önbelleği geçersiz kılmaz.
- Keyset sayfalama; sorgu sayısı testleri.
- Arka plan işleri ayrı havuzda ve ShedLock'lu. Gece tam yeniden hesaplama okuma replikasında çalışır.
- **Kapılar:**
  - arama: F3 sonunda 200k eser
  - analitik: F6a sonunda 10k kişi / 200k eser
  - MAW senkronu: F4.5'te 2.000 araştırmacı

## 15. Tasarım dili

- **Karakter:** sakin, güven veren, bilgi yoğun ama ferah; akademik yayın estetiği.
- **Tipografi:** başlıklarda serif (Source Serif 4 / Literata), arayüzde sans (Inter / IBM Plex Sans), tabular rakamlar. ə glifi doğrulanır.
- **Renk:** nötr palet, kurum rengi yalnız vurgu. AA kontrast. Dark mode baştan.
- **Bileşenler:**
  - sanal kaydırmalı veri tablosu, komut paleti (⌘K), boş durum ve iskelet ekranlar
  - yazar listesi, atıf kartı (biçim seçici), metrik rozeti (kaynak + tarih + kapsama)
  - alan köken rozeti
- **Erişilebilirlik:** WCAG 2.2 AA.
- **Mobil:** araştırmacı paneli tam; yönetim paneli tablet ve üstü, mobilde temel işlemler.

## 16. Yol haritası

Her faz çalışan, test edilmiş, demoya hazır bir artım üretir. **F0'dan itibaren anonimleştirilmiş gerçek bir rdl-sis veri seti** (göç aracının salt-okur çıkarımı) geliştirme ve test verisi olarak kullanılır.

| Faz | İçerik |
|---|---|
| **F0 · Temel** | Monorepo, CI kapıları, compose, Modulith iskeleti, Next iskeleti, OpenAPI → orval, oturum + MFA + CSRF, audit çerçevesi (crypto-shredding dahil), olay altyapısı (durum tabanlı projeksiyon, yeniden deneme/DLQ), **communication çekirdeği** (SMTP, şablonlar, e-posta outbox), tasarım token'ları ve temel bileşenler. **Paralel:** akademik sözlük ve dil editörü çalışması, ÜİDR 2025 ve KİDR gösterge kodlarının resmî kaynaktan doğrulanması, `migrate-rdlsis` salt-okur çıkarımı ve anonimleştirme. |
| **F1 · Organizasyon ve kişiler** | Kurulum sihirbazı (A1), kurum yapılandırması, birim ağacı + lineage, roller/izinler/kapsam + idari görevden yetki türetimi, kişi + unvan/kadro/derece geçmişleri, kimlikler (ORCID OAuth), bekleyen kişiler, fotoğraflar, slug, ortak yönetim çerçevesi, vekâleten düzenleme, **YÖKSİS ve YÖK Akademik kişi/birim içe aktarımı, CSV içe aktarımı (A2)**, **asgari MAW istemcisi** (sağlık + toplu `register_only`), toplu davet, tasarım sisteminin tamamı |
| **F2 · Referans veri ve form motoru** | Referans listeleri + crosswalk, kayıt tipi registry'si, form tanımı + doğrulama, form oluşturucu, sürümleme ve dönüştürücüler, `.rdlpack`, TR ve AZ katalogları |
| **F3 · Akademik kayıtlar** | Eser, mecra, katkıcı, eser ilişkileri, tam metin dosyaları, proje, faaliyetler, ortak kayıt modeli ve onayları, alan köken ve düzeltme katmanı, araştırmacı paneli, atıf biçimleme, **CV dışa aktarma** (PDF/DOCX, YÖK formatı), manuel giriş arama connector'ları, arama + **arama performans kapısı** |
| **F4 · MAW** | Hasat ve çekim hattı, hız bütçesi, değerlendirici, gelen kutusu, ret hafızası, kimlik ve birleştirme adayları, toplu geri alma, gölge raporu, haftalık tam çekim, sözleşme testleri, sağlık paneli, bildirim merkezi |
| **F4.5 · Ölçek kapısı** | MAW staging'de 2.000 araştırmacı: hız bütçesi kanıtı, birleşme/kaldırma ayrımı, değerlendirici sınırı, göçten ilk senkron taban çizgisi |
| **F5 · Public portal ve SEO** | Araştırmacı, eser, proje ve birim sayfaları; public ortak yazar ağı; tez arşivi (K18); arama; JSON-LD; Highwire; sitemap; OAI-PMH (3 profil); OG; CMS; iletişim formu; anonim destek; eski URL 301 |
| **F6a · Analitik çekirdeği** | Olgu tabloları, projektörler, metrik sözlüğü (~40 çekirdek metrik), sorgu/detay/dışa aktarma, dondurma, oracle testleri, mutabakat, analitik performans kapısı |
| **F6b · Panolar ve raporlar** | Kalan metrikler, 20 pano ve rol bazlı açılış ekranları, rapor merkezi, veri kalitesi, hedef izleme, periyodik bültenler, görünürlük matrisinden üretilen yetki testleri |
| **F6c · Bileşik göstergeler** | RDL Newton, performans karşılaştırması |
| **F7 · Göç** | `migrate-rdlsis` tam göç: kişi ve birim (UUID ve `maw_external_ref` korunur), kayıtlar, eşleme tabloları, ret hafızası, ilk senkron taban çizgisi, URL 301 tablosu, fark açıklama raporu; ORCID ve CV dosyası connector'ları |
| **F8 · Operasyon** | Destek modülünün tamamı, toplu e-posta arayüzü, yedekleme ve geri yükleme arayüzü + tatbikat, **sürüm yükseltme aracı** (K15), gözlemlenebilirlik |
| **F9 · Sertleştirme ve pilot** | Güvenlik testi, yük testi, WCAG denetimi, dil onayları, pilot kurum |

## 17. rdl-sis'ten geçiş

- `tools/migrate-rdlsis`, rdl-sis DB'sine salt-okur bağlanır. Aynı araç F0'da anonimleştirilmiş geliştirme verisini de üretir.
- **Kimlikler korunur:** kişi UUID'leri ve `maw_external_ref` (= rdl-sis `rdl:<User UUID>`) aynen taşınır. MAW'daki araştırmacı kayıtları değişmeden bağlanır.
- **Eşleme:**
  - `FormEntry pub_*` + `StagedPublication` → `publication` (tekilleştirme + çakışma raporu)
  - üç proje kategorisi → `project`
  - fakülte ve bölüm string'leri → birim FK (eşleşmeyenler admin onayına)
  - metrik kolonları → `metric_observation`
  - unvan metinleri → unvan, kadro ve derece kodları (crosswalk)
  - `RejectedPublication` → `rejected_match`
- **İlk senkron taban çizgisi:** son onaylı MAW durumu göçte tohumlanır; değerlendirici bu kişileri "ilk senkron" saymaz.
- **URL'ler:** rdl-sis public URL'leri için 301 tablosu doldurulur.
- **Fark açıklama raporu:** her metrik için rdl-sis değeri, Ultra değeri ve farkın nedeni (çift sayım, statü, kapsam…).

## 18. Kararlar

### Onaylanan öneriler (2026-11-05)

Aşağıdaki K1–K18 önerileri kullanıcının "geliştir" talimatıyla onaylanmıştır.

> **K1 uygulama notu:** Geliştirme makinesinde yalnız JDK 21 kurulu. Kod `release 21` ile derlenir; Spring Boot 4.1 Java 21'i destekler. Java 25'e geçiş yalnız `java.version` özelliğini değiştirmeyi gerektirir (ADR-0002).

| # | Karar | Öneri |
|---|---|---|
| K1 | Teknoloji yığını | Java 25 + Spring Boot 4 + Modulith / Next.js 16 |
| K2 | Kiracılık | Kurum başına ayrı kurulum, tek imaj. `tenant_id` **hiç eklenmez** (ADR ile kayıt altına alınır). Bunun bedeli K15'tir. |
| K3 | Arama | PostgreSQL FTS + fold + trigram; F3 performans kapısını geçemezse OpenSearch |
| K5 | SSO | Eklenti; ilk aşamada yerel giriş + MFA |
| K6 | Ürün adı | "RDL Ultra" |
| K8 | Varsayılan atıf kaynağı | WoS Core (kaynak seçici var; kaynaklar toplanmaz) |
| K9 | Birincil çeyreklik kaynağı | SJR (JCR seçilebilir; değeri JCI olarak adlandırılır) |
| K10 | Sayım yöntemi | Tam sayım varsayılan; tam-normalize kesirli sayım seçenek |
| K11 | Eserin birime atanması | Yayın yılındaki birim; "güncel kadro" görünümü seçenek |
| K12 | Resmî rapor kümesi | E2 (kurum adresli eserler; ad ve alias eşleşmesi + admin onayı + kapsama oranı) + dondurulmuş dönem |
| K13 | Mahremiyet eşiği | Hassas kırılımlarda n < 10 gizle (alt sınır 5) |
| K15 | Kurulumların güncellenmesi (**ayrıntı ve K28–K34: [spec/kurulum-yonetimi.md](spec/kurulum-yonetimi.md)** — panelden kurulum/güncelleme/yedek; Go host ajanı; Deploy Manager'a gerek yok) | Sürümlü yayınlar (semver), N-1 destek penceresi, `infra/upgrade` aracı (otomatik ön yedek → migration kuru çalıştırma → yükseltme → sağlık kapısı → geri dönüş), isteğe bağlı merkezî telemetri, kurum başına MAW anahtar rotasyonu |
| K17 | Zorunlu diller | Kurum ayarı; TR kurumu varsayılanı tr + en, AZ kurumu varsayılanı az + en; üçüncü dil isteğe bağlı |
| K18 | Tez arşivi | rdl-sis'teki harici tez sistemiyle (`THESIS_API_BASE`) connector olarak entegre; ileride Ultra içinde tez modülü |

### Kesinleşen kararlar

| # | Karar | Tarih |
|---|---|---|
| K4 | wos-scopus-bot (worker/broker), Chrome eklentisi ve operator-panel **kapsam dışı**. Yayın verisinin tek otomatik kaynağı MAW. | 2026-11-05 |
| K7 | `rdlsis-network` yarım kalmış bir projedir; referans alınmaz. | 2026-11-05 |
| K19 | Mevzuata dayalı puan hesaplamaları (akademik teşvik, doçentlik, atama-yükseltme, AAK unvan kriterleri) **kapsam dışı**. Ultra bu süreçler için ham veriyi eksiksiz sağlar ve dışa aktarır; puan hesaplamaz. | 2026-11-05 |
| K20–K26 | İstatistik rolleri ve görünürlük: görevden yetki türetimi; kapsam dışı karşılaştırma yalnız S0 ve birim düzeyinde; cinsiyet/yaş yalnız üst yönetim + kalite, toplu, n ≥ 10; bireysel konum yalnız kişinin kendisinde; sistem yöneticisi S2/S3 varsayılan kapalı; konu kapsamlı roller; hedef izleme ve bültenler. Ayrıntı: [spec/istatistik-roller-panolar.md](spec/istatistik-roller-panolar.md) | 2026-11-05 |
| K27 | RDL Newton bileşik göstergesi ve anonim performans karşılaştırması **kalır** (F6c). Bireysel skor/konum yalnız kişinin kendisine görünür (S3). rdl-sis'teki public "en yüksek Newton skorlu araştırmacılar" listesi kaldırılır. | 2026-11-05 |
| K35 | Kişi profilleri varsayılan olarak **public değil** (açık rıza): yeni kişinin `publicProfile` değeri kurum ayarı `publicProfileDefault`'tan (kurulum varsayılanı false); mevcut kişiler değişmez. Public profilde iş geçmişi ve dil becerileri kişi açana kadar gizli, araştırma alanları açık. Ayrıntı: [analiz/guvenlik-incelemesi-2026-11-05.md](analiz/guvenlik-incelemesi-2026-11-05.md) M7 | 2026-12-04 |
| K36 | `stats.level.named`, `stats.export.named`, `stats.class.s1` ayrıcalıklıdır (MFA'lı oturum); MFA'sız oturum istatistikte toplam düzeyde (T) kalır. Ayrıcalıklı hesapların MFA kaydı şifre + tek kullanımlık kayıt token'ı ister (e-posta, yönetici ya da kurulum). | 2026-12-04 |
| K37 | Kurum geneli yönetim uçları (`audit.view`, `identity.users.manage`, iletişim, destek, ayarlar, referans, form, ingestion, public site, dönem dondurma) yalnız kurum geneli verilmiş yetkiyle açılır; rol atama hedef kapsamda `access.roles.manage` + "kendi yetkinden fazlasını veremezsin" kuralına bağlıdır (kurum geneli rol yöneticisi hariç). | 2026-12-04 |
| K38 | MAW'dan gelen kaynak verileri (tanımlayıcılar, kaynak başına atıf, çeyrek dilimler, dizinler, FWCI, yüzdelik dilim, yazar sayısı, ülkeler) araştırmacı ya da adına yönetici tarafından düzeltilebilir veya elle girilebilir; elle girilen değer istatistikte sayılır, `field_provenance` ile işaretlenir, MAW eşitlemesi onu korur ve "kaynak değerine dön" son MAW değerini geri getirir. Akademik teşvik yönetmeliğinin atıf kategorileri (atıf yapan eserin türü × takvim yılı) ham veri olarak elle girilir; puan hesaplanmaz (K19 geçerli). | 2026-12-05 |

## 19. Doküman haritası

| Doküman | İçerik |
|---|---|
| [analiz/rdlsis-denetim.md](analiz/rdlsis-denetim.md) | rdl-sis mimari denetimi |
| [analiz/rdlsis-rapor-skorlama.md](analiz/rdlsis-rapor-skorlama.md) | rdl-sis rapor ve performans envanteri, hata kaydı (skorlama bölümleri tarihsel) |
| [spec/istatistik-roller-panolar.md](spec/istatistik-roller-panolar.md) | İstatistik rolleri, veri sınıfları, rol × pano görünürlük matrisi, 20 panonun içeriği, bildirimler, yetki kabul testleri |
| [spec/istatistik.md](spec/istatistik.md) | Sayım sözleşmesi, olgu modeli, metrik sözlüğü, gösterge ve rapor kataloğu, doğruluk güvencesi, RDL Newton ve performans karşılaştırması |
| [spec/entegrasyon-akislari.md](spec/entegrasyon-akislari.md) | Olay modeli ve uçtan uca akışlar (A1–A16) |
| [spec/esdegerlik.md](spec/esdegerlik.md) | rdl-sis → Ultra özellik eşdeğerlik listesi |
| [spec/maw-contract.md](spec/maw-contract.md) | MAW API sözleşmesi |
| [spec/maw-metrik-semantigi.md](spec/maw-metrik-semantigi.md) | MAW metrik semantiği ve işleme kuralları |
| [spec/mevzuat.md](spec/mevzuat.md) | Resmî rapor göstergeleri (YÖK ÜİDR, YÖKAK KİDR) ve unvan/görev kesişimi |

## 20. Faz kabul kriterleri

**Ortak koşullar (her faz):**

- [ ] CI yeşil: derleme, testler, ArchUnit/Modulith, lint, tip kontrolü, i18n (kurumun zorunlu dilleri), gitleaks.
- [ ] Her yeni endpoint için yetki testleri (yetkili / yetkisiz / kapsam dışı).
- [ ] Her yeni ekran: klavye, axe = 0, mobil, dark mode.
- [ ] Her yeni metin sözlükle tutarlı.
- [ ] Her yeni yazma işlemi audit'li.
- [ ] İlgili akışın kabul testleri otomatik ve yeşil.
- [ ] Eşdeğerlik listesinde ilgili satırlar "tamam".
- [ ] ADR ve kullanıcı dokümanları güncel.

**Faza özel koşullar:**

| Faz | Kabul |
|---|---|
| F0 | Oturum, MFA, CSRF, rate limit testleri; olay altyapısında tekrar ve sıra dışı teslim testleri; crypto-shredding testi; anonim rdl-sis veri seti üretiliyor; sözlük v1 onaylı; ÜİDR/KİDR gösterge kodları doğrulanmış |
| F1 | Boş kurulum < 15 dk; 2.000 kişilik YÖKSİS veya CSV içe aktarım < 5 dk; MAW toplu kayıt; kapsam izolasyonu; vekâleten düzenleme audit'li |
| F2 | rdl-sis kategorilerinin sadeleştirilmiş karşılığı form oluşturucuyla kurulabiliyor; dönüştürme 50k kayıt < 5 dk; paket gidiş-dönüş testi; sürümler arası paket yükseltme testi |
| F3 | Aynı DOI ikinci kez oluşturulamıyor; preprint + yayımlanmış sürüm tek sayılıyor; ortak proje tekil; CSL çıktıları referansla aynı; arama kapısı (200k eser, p95 < 300 ms, tr/az katlama testleri) |
| F4 | Gerçek MAW fixture'larıyla sözleşme testleri; MAW `done` → pano/arama/public < 60 sn; idempotency; ret hafızası; düzeltilmiş alan senkronda korunuyor |
| F4.5 | 2.000 araştırmacıda hız bütçesi aşılmıyor; birleşme ve kaldırma doğru ayrışıyor; göç edilmiş kişilerde gelen kutusu taşmıyor |
| F5 | Lighthouse SEO 100, mobil Performans ≥ 95; Rich Results Test: ProfilePage, Dataset, BreadcrumbList hatasız; Schema Markup Validator: ScholarlyArticle hatasız; Highwire meta yalnız kanonik URL'de; hreflang doğrulaması; OpenAIRE validator yeşil; rdl-sis URL'leri 301 |
| F6a/b/c | `spec/istatistik.md` §8 |
| F7 | Pilot kurum verisi kayıpsız göç; fark raporu kurum onaylı |
| F8 | Geri yükleme tatbikatı; RPO ≤ 15 dk, RTO ≤ 2 saat; N-1 → N yükseltme ve geri dönüş testi |
| F9 | Güvenlik testi bulguları kapalı; yük testi; WCAG; tüm zorunlu dil metinleri onaylı |

## 21. v0.2 değişiklik özeti (bağımsız inceleme bulguları)

| Bulgu | Çözüm |
|---|---|
| E2 kümesi (eski K2) MAW verisiyle ROR üzerinden kurulamaz | Ad ve alias eşleşmesi + admin onayı + kapsama oranı; MAW'a yapısal adres talebi (§11) |
| Teşvik/doçentlik atıf maddeleri MAW verisiyle hesaplanamaz | Puan hesabı kapsam dışı (K19); teşvik atıf kategorileri ham veri olarak elle girilir (K38) |
| `mevzuat.md` yoktu | F0 teslimatı; web doğrulaması sürüyor |
| Faz bağımlılıkları çelişiyordu | Communication → F0; YÖKSİS içe aktarımı ve asgari MAW istemcisi → F1; göç çıkarımı → F0; F4.5 ve F6a/b/c eklendi |
| Modulith sıra ve DLQ garantisi vermez | Durum tabanlı projeksiyon, kendi yeniden deneme/DLQ katmanı, olay birleştirme (§5.1) |
| PostgreSQL MV artımlı yenilenemez | Projektörle güncellenen özet tablolar, aile başına önbellek sürümü (§14) |
| Admin düzeltmesini senkron eziyordu | Alan düzeyi köken ve düzeltme katmanı (P4) |
| MAW sözleşmesindeki boşluklar | Kimlik girdisi kuralları, `create_if_missing`, `maw_external_ref`, ISO 639 normalizasyonu, fail-closed, sahip bloğu kabulü (§11) |
| Hız sınırı | Toplu poll, token kovası, öncelik şeritleri, hasat temposu (§11) |
| Kabul kriterleri gerçekçi değildi | Rich Results kapsamı düzeltildi, 60 sn ölçüm başlangıcı tanımlandı, oracle testleri, mahremiyet değişmezi daraltıldı |
| Eşdeğerlik açıkları | `spec/esdegerlik.md`; tez arşivi, tam metin, arama connector'ları, bekleyen kişiler, toplu foto, ret hafızası, toplu geri alma, gölge raporu, ortak yazar ağı, iletişim formu, anonim destek, bildirim merkezi, capabilities, eski URL 301 |
| Akademik doğruluk | Unvan/kadro/derece ayrımı, crosswalk, eser ilişkileri, ORCID OAuth, ROR fon kuruluşları, OAI profilleri, DORA, transliterasyon, baba adı, Rusça içerik, ICU `az` sıralama |
| Mimari riskler | Arama katlama kuralları ve performans kapısı, ISR paylaşımlı cache, Highwire yalnız kanonik URL'de, kısa public ID, crypto-shredding, geri alma sınırları, kurulum güncelleme aracı (K15), `tenant_id` kararı (K2), paket format sürümü, kod namespace'leri |
