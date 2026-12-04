# RDL Ultra — Uçtan Uca Entegrasyon Akışları

> Sürüm 0.2 · 2026-11-05
> Bu doküman, modüllerin birbirini **nasıl tetiklediğini** tanımlar. Amaç: Bir veri değiştiğinde ondan etkilenen her yer (istatistik, arama, public sayfa, SEO, MAW, bildirim, audit) eksiksiz ve tutarlı biçimde güncellenir.

## 1. Tutarlılık modeli

- **Yazma tarafı tek transaction.** Domain değişikliği ve olay kaydı (Spring Modulith event publication registry) aynı transaction'da yazılır. Olay kaybolmaz.
- **Teslimat en az bir kez.** Modulith yalnız "tamamlanmamış olayı yeniden gönderme" garantisi verir. Sıra, geri çekilme ve DLQ garantisi vermez. Bu yüzden:
  - **Tüketiciler durum tabanlıdır.** Olay yalnız "X değişti" bilgisini taşır. Tüketici agregayı ID ile yeniden okur ve `version` ≤ son işlenen sürüm ise atlar. Böylece sıra dışı ve tekrar teslim zararsızdır.
  - Yan etkili tüketiciler (e-posta, MAW çağrısı) `event_id` ile idempotency tablosu tutar.
- **Olay birleştirme.** Toplu işlemler eser başına olay üretmez. Örnek: senkron sonunda `ResearcherWorksSynced(researcherId, changedIds[])`; toplu içe aktarımda `PeopleImported(jobId)`. Bu, registry tablosunun haftalık tam senkronda şişmesini önler.
- **Hata.** Kendi yazdığımız yeniden deneme katmanı: üstel geri çekilme, 10 deneme, sonra ölü mektup tablosu. Admin ekranından inceleme ve yeniden oynatma yapılır.
- **Registry temizliği.** Tamamlanan olaylar silinir (completion-mode: delete). Denetim için arşiv tablosuna 30 gün kopyalanır.
- **Gözlem.** Olay gecikmesi ve birikmiş kuyruk metrikleri sağlık panelindedir. Eşik aşılırsa alarm üretilir.
- **Gece doğrulaması.** Projeksiyonlar (istatistik, arama, sitemap) kaynaktan yeniden hesaplanıp karşılaştırılır. Fark bulunursa onarılır ve raporlanır.

## 2. Olay kataloğu

| Olay | Üreten modül | Tüketiciler |
|---|---|---|
| `InstitutionConfigChanged` | platform | web (marka önbelleği, ISR tam yenileme), communication (e-posta şablon değişkenleri) |
| `OrgUnitChanged` / `OrgUnitMerged` | organization | access (kapsam önbelleği), analytics (lineage, projeksiyon), search, publicsite (birim sayfası, sitemap) |
| `PersonCreated` / `PersonUpdated` | people | ingestion (MAW kayıt ve kimlik senkronu), search, analytics, publicsite (profil ISR, sitemap) |
| `AffiliationChanged` / `TitleChanged` | people | analytics (`f_person_period`, eser atamaları), access |
| `IdentifierChanged` | people | ingestion (MAW `/ext/updates register_only`), publicsite (JSON-LD `sameAs`) |
| `PersonDeactivated` | people | ingestion (zamanlanmış hasattan çıkar), analytics, publicsite (profil görünürlüğü kurala göre) |
| `PersonErased` (KVKK) | people | ingestion (MAW `DELETE /ext/researchers/{id}`), search (sil), publicsite (410 Gone, sitemap'ten çıkar), analytics (anonimleştir), storage (fotoğraf ve dosyaları sil), audit (silme kaydı; kişisel veri içermez) |
| `HarvestCompleted` | ingestion | ingestion (değerlendirici), communication (bildirim) |
| `CandidateAssessed` | ingestion | ingestion (otomatik uygulama veya gelen kutusu), communication |
| `ResearcherWorksSynced` | ingestion | scholarly'den sonra A3'teki tüm tüketiciler (toplu; eser başına olay yok) |
| `PublicationApproved` / `PublicationUpdated` / `PublicationRemoved` | scholarly | analytics, search, publicsite (eser sayfası, yazar profilleri, birim sayfaları ISR; sitemap; OAI-PMH), metrics (Newton yeniden hesap işareti), communication (ortak yazara "sizinle ortak eser eklendi, onaylıyor musunuz?") |
| `PublicationMerged` | scholarly | aynı tüketiciler + eski URL için 301 yönlendirme kaydı |
| `MetricObserved` | metrics | analytics, publicsite (profil metrik kartı) |
| `RecordCreated` / `RecordUpdated` / `RecordDeleted` (proje, faaliyet vb.) | projects / activities | analytics, search, publicsite, metrics |
| `SharedRecordLinkProposed` | projects / activities | communication (diğer katılımcıya onay isteği) |
| `FormDefinitionPublished` | records | records (dönüştürücü işi), web (form önbelleği), analytics (etkilenen kayıtlar) |
| `RecordsMigrated` | records | analytics, search |
| `ReferenceListChanged` | reference | web (önbellek), search (etiket yeniden indeksleme), analytics (boyut etiketleri) |
| `TranslationChanged` | platform / i18n | web (mesaj önbelleği, ISR) |
| `PeriodFrozen` / `PeriodUnfrozen` | analytics | reporting, audit |

## 3. Akışlar

### A1 · İlk kurulum

1. Tek seferlik kurulum token'ı ile sihirbaz açılır. Token konsola veya ortam değişkenine yazılır; açık kurulum ucu yoktur.
2. Kurum bilgileri girilir: ad (tr/en/az), ROR, ülke, bölge profili (TR/AZ), varsayılan dil, logo, renkler.
3. İlk yönetici hesabı oluşturulur ve MFA zorunlu kurulur.
4. Varsayılan katalog paketleri yüklenir: formlar, referans listeleri, rol şablonları.
5. SMTP, depolama ve MAW bağlantısı test edilerek kaydedilir. MAW için `GET /ext/health` çağrılır.
6. Kurulum kilitlenir. Sonraki tüm değişiklikler yönetim panelinden yapılır.

**Kabul:** boş bir sunucuda kurulum 15 dakikadan kısa sürer; kurulum ucu ikinci kez açılamaz.

### A2 · Organizasyon ve kişilerin içe aktarılması

1. Birim ağacı üç yoldan biriyle kurulur: YÖKSİS'ten (TR), dosyadan (CSV/XLSX şablonu) veya elle.
2. Kişiler YÖKSİS, YÖK Akademik (XLSX), CSV (TR ve EN şablon, Scopus yazar CSV'si) ya da elle eklenir. Her içe aktarım **önizleme → çakışma çözümü → uygula** adımlarından geçer (`ImportJob`).
   - YÖKSİS: SOAP ve proxy aktarım modları; roster sayfalama; artımlı `listSince`; gece zamanlayıcısı; TC kimlik no ile eşleştirme (şifreli + HMAC).
   - **E-postası olmayan kişiler** "bekleyen kişi" olarak oluşur. Admin e-posta atayınca davet edilebilir hale gelir.
   - **Toplu fotoğraf yükleme:** zip + dosya adı ↔ kişi eşleme (isim, YÖK ID veya CSV eşleme tablosu); eşleşmeyenler listelenir.
3. Her kişi için görev (`affiliation`) ve unvan geçmişi oluşur.
4. Kimliği olan kişiler toplu olarak MAW'a kaydedilir (`POST /ext/updates/batch`, `register_only=true`, `external_ref=rdl:<uuid>`). MAW uyarıları (IDENTIFIER_CONFLICT, NAME_MISMATCH) admin kuyruğuna düşer.
5. Davet e-postaları gönderilir (şablon tr/en/az; kişinin tercih dili).

**Kabul:** 2.000 kişilik içe aktarım 5 dakikadan kısa sürer; her satırın sonucu raporlanır.

### A3 · Yayın hasadı (MAW) → onay → her yere yansıma

```
Araştırmacı "Güncelle" ya da zamanlanmış görev
  → ingestion: POST /ext/updates (priority user|scheduled)
      ├─ 202 queued      → harvest_request QUEUED
      ├─ already_running → mevcut isteğe bağlan
      ├─ fresh           → "veriler güncel (son: …)" mesajı
      └─ 4xx             → eyleme dönük hata (kimlik eksik, çakışma…)
  → ortak poller (45 sn, ShedLock, tek replika): GET /ext/requests?ids=… (≤100'lük partiler; kullanıcı başına poll YOK)
      → ilerleme Redis pub/sub ile tüm replikalara, oradan kullanıcıya SSE ile: kaynak, yüzde, kuyruk sırası, ajan durumu
      → tüm MAW çağrıları Redis token kovasından geçer (~100/dk, öncelik şeritleri)
  → done|partial: GET /profile + GET /publications?since=watermark (sayfalı; watermark = önceki isteğin MAW requested_at − 10 dk)
      → schema_version != 1 → işlem durur, alarm (fail-closed)
      → ret hafızası: rejected_match'teki eserler gelen kutusuna düşmez
      → admin/kullanıcı düzeltmesi olan alanlar ezilmez (köken önceliği); MAW farklı söylüyorsa "düzeltme kayması" raporuna yazılır
      → metric_observation yaz (M1–M5 kuralları)
      → aday eserler: DOI/EID/UT/MAW id ile mevcut eserle eşleştir
          ├─ eşleşen → güncelle (atıf, çeyreklik, indeks…)
          └─ yeni    → aday
  → değerlendirici (assessor-1): AUTO_APPLY | PARTIAL | NEEDS_HUMAN
      ├─ otomatik → PublicationApproved (günlük üst sınır)
      └─ gelen kutusu → araştırmacı onaylar, reddeder ("benim değil" / kopya / hatalı) ya da düzenler
  → PublicationApproved
      → analytics projeksiyonu (< 60 sn)
      → search indeksi
      → publicsite: eser sayfası + yazar profilleri + birim sayfası ISR yenileme; sitemap; OAI-PMH
      → kurum içi ortak yazar eşleşmesi → diğer araştırmacıya "ortak eser" onay isteği
      → RDL Newton "yeniden hesap gerekli" işareti
  → watermark ilerletilir
Haftalık tam çekim (hasat değil; güne yayılmış, düşük öncelik şeridi): since olmadan
  → kaybolan maw_publication_id: DOI/UT/EID'i kalan bir eserle eşleşiyorsa "birleşti" (301 + taşıma), değilse "kaynakta kaldırıldı"
Hasat temposu (MAW'ın kaynaklara gitmesi): kurum ayarı, öneri hafta içi günde 50 kişi; kullanıcı isteği her zaman öncelikli
```

Ek kurallar:

- **Değerlendirici sınırı:** günde en fazla N araştırmacı otomatik uygulanır (öneri 300). Aşan istekler ertesi güne kalır ve sırada bekler; gelen kutusuna düşmez.
- **İlk senkron:** göç edilmiş kişilerde taban çizgisi göçte tohumlandığı için "ilk senkron → insan onayı" kuralı tetiklenmez.
- **Toplu geri alma:** her otomatik uygulama bir parti ID'si taşır. Admin partiyi geri alabilir (eklenen eserler kaldırılır, güncellenen alanlar önceki sürüme döner).
- **Gölge modu:** `MAW_ASSESSOR_MODE=shadow` iken kararlar uygulanmaz; fark raporu (CSV + ekran) üretilir.

Hata senaryoları:

| Durum | Davranış |
|---|---|
| MAW 429 | `Retry-After` beklenir |
| MAW 5xx | Circuit breaker devreye girer; araştırmacıya "kaynak geçici olarak kullanılamıyor" gösterilir |
| İş hatası `action=profile_identifiers` | Araştırmacı kimlik ekranına yönlendirilir |
| İş hatası `action=agent_signin` | Admin'e bildirim gider |
| İşleme hatası | Üstel geri çekilme; 6 denemeden sonra FAILED_APPLY + admin bildirimi |

**Kabul:**
- Sözleşme testleri gerçek MAW fixture'larıyla yeşil.
- Uçtan uca testte: **MAW isteği `done` olduktan sonra** 60 saniye içinde pano, arama ve public sayfa güncel. Hasat süresi MAW'a bağlıdır ve ölçüme girmez.
- Reddedilen eser sonraki senkronda geri gelmiyor; düzeltilmiş alan ezilmiyor; toplu geri alma çalışıyor.
- Aynı istek iki kez işlendiğinde ikinci kez kayıt üretilmez (idempotency testi).

### A4 · Elle kayıt ekleme (yayın, proje, faaliyet)

1. Form, kayıt tipinin yayındaki sürümünden render edilir.
2. Yayınlarda DOI girilince Crossref veya OpenAlex'ten ön doldurma yapılır (MAW kapsamı dışındaysa).
3. İstemci doğrulaması (zod) ve sunucu doğrulaması (JSON Schema + Bean Validation) aynı şemadan üretilir.
4. Kopya kontrolü: mevcut eser veya kayıtla eşleşme önerisi ("Bu eser zaten X adına kayıtlı; ortak yazar olarak eklensin mi?").
5. Kayıt edilir; `RecordCreated` veya `PublicationApproved` olayı A3'teki tüketicilere gider.
6. Ortak kayıtta diğer katılımcılara onay isteği gider (`SharedRecordLinkProposed`).

**Kabul:** aynı DOI ile ikinci eser oluşturulamaz; ortak proje bir kez sayılır (altın veri seti testi).

### A5 · Vekâleten düzenleme (admin)

1. Admin bir kişinin profilinde "adına düzenle" seçer. Gerekçe zorunludur ve süre sınırlıdır (ör. 30 dk).
2. Ekranda belirgin bir "X adına düzenliyorsunuz" bandı görünür.
3. Tüm yazma işlemleri audit kaydına `actor=admin, on_behalf_of=kişi, reason` olarak düşer.
4. Kişiye isteğe bağlı bildirim gider.

**Kabul:** vekâleten yapılan her değişiklik audit ekranında filtrelenebilir ve geri alınabilir.

### A6 · Form şeması değişikliği

1. Admin taslak oluşturur ve değiştirir. Uyumluluk analizi sınıflandırır: uyumlu (yeni isteğe bağlı alan, etiket değişikliği) / dönüştürme gerekli (anahtar adı, tip veya seçenek değişikliği) / engellenen (çekirdek alan silme).
2. Dönüştürme gerekiyorsa kural tanımlanır. Kuru çalıştırma etkilenen kayıt sayısını ve örnekleri gösterir.
3. Yayınlanır (`FormDefinitionPublished`). Otomatik anlık görüntü alınır.
4. Dönüştürücü işi kayıtları yeni sürüme taşır (`RecordsMigrated`). Hata alan kayıtlar listelenir.
5. Analytics ve search etkilenen kayıtları yeniden işler.
6. Geri alma: önceki sürüme dönüş ve ters dönüştürme (kayıpsız ise) ya da anlık görüntüden geri yükleme.

**Kabul:** 50 bin kayıtlık dönüşüm 5 dakikadan kısa sürer ve yarıda kesilirse kaldığı yerden devam eder.

### A7 · Form paketi taşıma (kurumdan kuruma)

1. Kaynak kurumda dışa aktarılır: `.rdlpack` (manifest + sağlama toplamı + bağımlı referans listeleri + çeviriler).
2. Hedef kurumda içe aktarılır. Analiz üç gruba ayırır: yeni / aynı / farklı (alan bazında fark) / bağımlılık eksik.
3. Admin her çakışma için karar verir: koru / üzerine yaz / yeni sürüm olarak al.
4. Paket taslak olarak gelir; admin yayınlar.

**Kabul:** TR katalog paketi boş bir kuruma bire bir aktarıldığında dışa aktarılan paketle sağlama toplamı aynıdır (gidiş-dönüş testi).

### A8 · Birim yeniden yapılanma

1. Admin birimleri birleştirir, böler veya taşır. Tarih zorunludur.
2. `unit_lineage` kaydı oluşur. Görevler yeni birime taşınır; tarihsel görevler korunur.
3. Kapsam önbellekleri (access) ve projeksiyonlar güncellenir.
4. Eski birim URL'si yeni birime 301 ile yönlendirilir.

**Kabul:** dönem dondurulmuş raporlar değişmez; canlı raporlar seçilen yapı görünümüne göre doğru toplanır.

### A9 · Kişinin ayrılması ve KVKK silme

| Durum | Davranış |
|---|---|
| Ayrılış | Görev bitiş tarihi girilir. Eserler kurumun tarihsel istatistiğinde kalır (K1/K2). Public profil kurum ayarına göre "eski personel" olarak kalır ya da gizlenir. MAW zamanlanmış hasadından çıkarılır. |
| KVKK silme talebi | Onay akışı → `PersonErased`. Kişisel veri silinir veya anonimleştirilir. MAW `DELETE` çağrılır. Public URL 410 döner. Eserlerde yazar adı kaynaktaki haliyle (yayımlanmış bibliyografik veri) kalır, kişi bağlantısı kopar. |

**Kabul:** silme sonrası kişinin kişisel verisi hiçbir tabloda, indekste veya yedek dışı depoda kalmaz (otomatik tarama testi).

### A10 · Dönem dondurma ve resmî rapor

1. Admin dönemi seçer (ör. 2025). Veri kalitesi kontrol listesi gösterilir: bekleyen gelen kutusu, eşleşmemiş adresler, kopya şüpheleri.
2. Dondurulur; olgu anlık görüntüsü alınır.
3. Resmî raporlar (YÖK ÜİDR, YÖKAK KİDR, yıl sonu faaliyet) bu anlık görüntüden üretilir.
4. Dondurma sonrası düzeltmeler "fark raporu" ile görünür. Dondurmanın kaldırılması gerekçe ve audit ister.

### A11 · Yedekleme ve geri yükleme

- **Otomatik:**
  - PostgreSQL için günlük tam yedek ve WAL arşivi (PITR)
  - nesne deposu için günlük sürümleme
  - form, referans ve ayar paketi için her yayınlamada anlık görüntü
- **Yönetim paneli:**
  - yedek listesi ve indirme
  - seçici geri yükleme (yalnız form ve referans paketi)
  - tam geri yükleme (bakım modunda)
- **Haftalık geri yükleme tatbikatı:** otomatik iş, yedeği geçici bir ortama açar ve sağlık testlerini koşar.

**Kabul:** RPO ≤ 15 dk, RTO ≤ 2 saat; tatbikat raporu panelde görünür.

### A12 · Çeviri ve içerik değişikliği

- Admin bir arayüz metnini ezdiğinde (`translation_override`) veya sözlük terimini değiştirdiğinde `TranslationChanged` olayı oluşur. Web mesaj önbelleği yenilenir; public sayfalar ISR ile yenilenir.
- Sözlük terimi değişikliği, o terimi kullanan mesaj anahtarlarını "yeniden gözden geçir" durumuna düşürür.

### A13 · Tez arşivi (K18)

1. Kurum ayarında harici tez sistemi bağlantısı tanımlanır (rdl-sis `THESIS_API_BASE` ve `THESIS_UNIVERSITY_SLUG` karşılığı).
2. `theses` connector'ı tezleri periyodik olarak çeker. Danışman eşleşmesi kurum içi kişiye önerilir ve tez danışmanlığı kaydıyla bağlanır.
3. Public `/tezler` sayfası ve tez detayı sunucuda render edilir; JSON-LD tipi `Thesis`.
4. Harici sistem erişilemezse son başarılı veri gösterilir ve "veri tarihi" etiketi eklenir.

**Kabul:** tez sayısı ana sayfa sayacında doğru; danışmanlık istatistikleriyle çift sayım yok.

### A14 · Tam metin yükleme ve erişim

1. Araştırmacı veya admin eser için dosya yükler: sürüm (gönderilen / kabul edilen / yayımlanan), lisans (CC kodu), ambargo bitişi, erişim düzeyi.
2. Sistem Sherpa politika notunu gösterir (yayıncı izinleri; bağlantı ile).
3. Erişim kuralı:
   - açık ve ambargosu bitmiş → public indirme, `citation_pdf_url`, OAI-PMH tam metin bağlantısı
   - kurum içi → giriş zorunlu
   - kapalı → yalnız sahip ve admin
4. Ambargo bitiş tarihinde zamanlanmış iş erişimi açar ve ISR/OAI günceller.

**Kabul:** kapalı dosyanın imzalı URL'si yetkisiz kullanıcıya üretilmez; ambargo otomatik açılır.

### A15 · Anonim destek ve iletişim formu

1. Ziyaretçi destek talebi veya iletişim mesajı gönderir. Koruma: rate limit, honeypot, zaman tabanlı form token'ı.
2. Destek talebinde e-posta doğrulama bağlantısı gider. Talep takibi bu tek kullanımlık, süreli bağlantıyla yapılır.
3. Sistem dış adreslere kullanıcı içeriği iletmez; açık röle oluşmaz.
4. Admin destek ekranında yanıtlar; yanıt bildirimi e-postayla gider.

**Kabul:** dakikada 100 sahte gönderim testinde sistem hiçbir e-posta röle etmiyor; meşru talep uçtan uca takip edilebiliyor.

### A16 · rdl-sis URL geçişi

1. Göç aracı rdl-sis public URL'lerini çıkarır (`/{locale}/researcher/{slug}`, `/units`, `/publications`…).
2. Her biri yeni karşılığına `url_redirect` tablosunda eşlenir. Karşılığı olmayanlar en yakın liste sayfasına yönlenir.
3. Middleware 301 döner. Yeni sitemap Search Console'a bildirilir.

**Kabul:** rdl-sis sitemap'indeki URL'lerin %100'ü 200 ya da 301 döner; 404 yoktur.

## 4. Modüller arası sözleşme testleri

- Spring Modulith `Scenario` testleri: her olay için "olay yayınlandı → beklenen tüketici yan etkisi" doğrulanır.
- Playwright uçtan uca senaryolar (A1, A3, A4, A6, A9, A10, A14, A15, A16) her PR'da değil, her gece ve sürüm öncesi koşar.
- Her akışın "Kabul" maddesi bir otomatik test ile eşlenir. Eşleşmeyen kabul maddesi sürüm engelidir.
