# MAW Metrik Semantiği ve Ultra İşleme Kuralları

> Kaynak: `C:\Users\mertp\Desktop\Masa\MegaAcademicWorker` kod incelemesi (2026-11-05).
> Kodda en çok başvurulan dosyalar: `backend/app/services/{ext_views,metrics,merge,quartiles,ingest}.py`, `backend/app/connectors/*`.
> Ultra'daki istatistiklerin doğruluğu bu kurallara bağlıdır. MAW değişirse bu dosya ve sözleşme testleri birlikte güncellenir.

## 1. Araştırmacı metrikleri (`source_profiles`)

| Kaynak | h-index | Toplam atıf | Yayın sayısı | Yıllık atıf | `computed` |
|---|---|---|---|---|---|
| WOS | WoS raporundan | WoS Core times cited | Profil rakamı. MAW'da saklanan WOS kaydı sayısı değil (otherRecords ve Publons kayıtları da var) | `citationsPerYear` | false (i10 aslında yerelde hesaplanır) |
| SCOPUS | MAW hesaplar (Scopus Search `citedby-count`) | Σ | `totalResults` | yok | **true** |
| SCHOLAR | Profilden; 5 yıllık değerler de var | `citedby` | profildeki yayın sayısı | `cites_per_year` | false |
| OPENALEX | **Tek** yazar kaydından (en çok eseri olan). Eserler ise tüm kayıtlardan geliyor. | `cited_by_count` | `works_count` | son ~10 yıl | false |
| TRDIZIN | MAW hesaplar (TR Dizin iç atıfları) | Σ | çekilen eser sayısı | yok | **true** |
| ORCID | yok | yok | work grup sayısı | yok | false |

**Ultra kuralları**

- **M1.** Her metrik gösteriminde kaynak ve tarih zorunludur. `snapshot_at`, MAW'ın veriyi aldığı zamandır. WoS için gerçek tarih `extra.exported_at`'tir; Ultra bunu "veri tarihi" olarak tercih eder.
- **M2.** `computed=true` olan metrikler "MAW tarafından hesaplanmıştır" notuyla gösterilir. Scopus'un kendi h-index'i (`extra.api_h_index`) varsa o da yanında gösterilir.
- **M3.** TRDIZIN profilinde `extra.needs_review=true` ve `works_count=0` ise bu anlık görüntü **yok sayılır**. Önceki geçerli değer korunur. MAW önceki değeri ezdiği için bu kontrol Ultra tarafındadır.
- **M4.** Her `source_profiles` girdisi `metric_observation` tablosuna zaman serisi olarak yazılır. Böylece rdl-sis'teki "geçmiş kayboldu" sorunu olmaz.
- **M5.** Kaynaklar arası metrikler hiçbir yerde toplanmaz ve ortalaması alınmaz.

## 2. Yayın düzeyi

| Alan | Semantik | Ultra kuralı |
|---|---|---|
| `sources[].citations` | Kaynak bazlı. WOS = Core, `citations_alt` = All Databases. | Kurumsal "WoS atıf" = Core. All DB ayrı gösterge. |
| WOS `citations=0` | Core anahtarı yoksa 0 dönüyor, null değil. | `citation_indexes` boşsa ve `external_id` `WOS:` ile başlamıyorsa WoS atıfı **bilinmiyor (null)** kabul edilir. |
| `sources[]` | Global DOI eşleşmesi yüzünden **başka araştırmacılar için çekilmiş kayıtlar da** listede. Aynı kaynaktan birden fazla girdi olabiliyor. | Kaynak başına atıf = o kaynaktaki girdilerin **en büyüğü** (MAX). Toplama yapılmaz. |
| `citations_by_year` | Yayın düzeyi. Aynı kaynakta birden fazla kayıt varsa son gelen kazanıyor. Scholar serisi bayat olabilir. OpenAlex ~10 yıl ve sıfırsız. | Yıllık seri yalnız WOS ve OPENALEX için kullanılır. Scholar yıllık serisi istatistiğe girmez. Serinin toplamı toplam atıftan büyükse veri kalitesi uyarısı üretilir. |
| `year` | Kanonik yıl, öncelik WOS > SCOPUS > OPENALEX > TRDIZIN > ORCID > SCHOLAR. Daha öncelikli kaynak sonradan gelirse değişebilir. | **Sayım yılı = `year`.** Yıl değişimi olay üretir; okuma modelleri ve dondurulmamış dönemler yeniden hesaplanır. |
| `early_access_year` | Gerçek WoS tarih biçiminde ("OCT 2024") parse edilemiyor, pratikte hep null. | Kullanılmaz. MAW düzeltene kadar "erken erişim yılı" seçeneği kapalı. |
| `fwci`, `citation_percentile` | Yalnız OpenAlex'ten. Percentile **0–1 arası kesir**. | Gösterimde %'ye çevrilir ve "OpenAlex" etiketi zorunludur. |
| `oa_status` | Karışık sözlük: OpenAlex (gold/green/hybrid/bronze/closed/diamond), WoS virgüllü ve tekrarlı, Scopus "open", TR Dizin open/closed. | Ultra normalize eder: `gold, diamond, hybrid, bronze, green, closed, open_unspecified, unknown`. WoS dizisi parçalanır ve en "açık" değer seçilir. |
| `is_retracted` | Pratikte yalnız OpenAlex işaretliyor. | Geri çekilen yayın sayımlardan çıkar ve ayrı listelenir. |
| `active` | `/publications` varsayılanı `include_inactive=true`. | Ultra her zaman `active` alanını saklar. Sayımlar yalnız `active=true` ve Ultra'da **onaylı** kayıtları kapsar. |

## 3. Çeyreklikler

| Anahtar | Yıl kuralı | Dikkat |
|---|---|---|
| SJR | `min(yayın yılı, DB'deki en yeni SJR yılı)`; 3 yıl geriye bakar; `is_proxy_year` | Yayın yılında çeyreklik "-" (null) ise geriye düşmüyor. |
| JCR | Yalnız WoS kaydından; harvest anındaki **en son** JCR yılı | `value` alanı **JCI'dir, JIF değil**. Bir sonraki WoS hasadına kadar bayat kalır. |
| SCOPUS_CITESCORE | Aynı yıl yoksa **herhangi bir yılın en yenisi** kullanılıyor, yani gelecek yıl da olabilir | Percentile'dan Q türetiliyor (≥75 Q1, ≥50 Q2, ≥25 Q3, diğerleri Q4). |
| TRDIZIN | 2 yıllık IF; quartile her zaman null | Yalnız değer olarak kullanılır. |

**Ultra kuralları**

- **Q1.** Kurum ayarı olarak "birincil çeyreklik kaynağı" seçilir: SJR (varsayılan; tüm Scopus dergileri) veya JCR. Raporlarda seçilen kaynak açıkça yazılır.
- **Q2.** `is_proxy_year=true` olan çeyreklikler "vekil yıl (X)" etiketiyle gösterilir. Resmî raporlarda vekil yıl kullanımı kurum ayarıyla açılır ya da kapatılır.
- **Q3.** CiteScore vekili yayın yılından **sonraki** bir yıldan geliyorsa resmî raporda kullanılmaz.
- **Q4.** JCR değeri arayüzde "JCI" olarak adlandırılır, asla "Etki Faktörü" denmez. JIF, MAW sağlayana kadar yoktur.
- **Q5.** Çeyreklik dağılımlarında payda **yalnız dergi makaleleridir** (article, review). MAW overview tüm türleri payda alıyor; Ultra bu değeri kullanmaz, kendisi hesaplar.
- **Q6.** Çeyreklik yeniden hesaplamaları (ör. yeni SJR içe aktarımı) `since` ile **gelmez**. Ultra, bunları yakalamak için haftalık tam senkron yapar (bkz. §6).

## 4. İndeks kapsamı

- WoS Core sayımı: `citation_indexes` boş değilse **veya** `external_id` `WOS:` ile başlıyorsa yayın sayılır. Tüm WOS kaynak blokları sayılmaz (otherRecords ve Publons kayıtları da orada).
- Kod eşleme: SCI-EXPANDED → SCI-E, A&HCI → AHCI, ISTP → CPCI-S, ISSHP → CPCI-SSH, BSCI → BKCI-S, BHCI → BKCI-SSH. Bilinmeyen kodlar ham olarak saklanır ve uyarı üretir.
- Kademe: SCI-E > SSCI > AHCI > ESCI > CPCI-S > CPCI-SSH > BKCI-S > BKCI-SSH. Bir yayının "en iyi indeksi" bu sıraya göre seçilir; çoklu indeks listesi de saklanır.
- `wos_categories` alanı WoS dışı kaynaklarda **başka şey** taşıyor (OpenAlex topic'leri, TR Dizin konuları). Ultra bu alanı yalnız `source == WOS` ise WoS kategorisi olarak okur.

## 5. Yazarlık

- Yazar sırası ve ilk/son/sorumlu yazar: MAW kaynak bazlı yazarlık verisini dışarı vermez; sahip bloğunu kendisi birleştirir (ext kuralı: WOS > SCOPUS > OPENALEX > TRDIZIN > ORCID > SCHOLAR). **Ultra, MAW'ın ext sahip bloğunu kabul eder ve tek doğruluk kaynağı sayar.** Overview'daki "herhangi bir kaynak" (OR) sayıları kullanılmaz. Kaynak bazlı sahip blokları MAW'dan istenmiştir (§8). Geldiğinde Ultra kendi kuralını uygular.
- `authors[]` tek kaynaktan gelir (ilk dolu kaynak: WOS > OPENALEX > SCOPUS…). Birleştirilmiş liste değildir. `affiliation` serbest metindir. Scopus yazarlarında adres yoktur.
- `authors[]` 100'den fazla yazarlı WoS kayıtlarında kırpılmış olabilir. Yazar sayısı için `author_count` kullanılır, listenin uzunluğu değil.
- Kurum içi ortak yazarlık: Ultra, `authors[]` içindeki ORCID ve isim varyantlarını kendi `person` kayıtlarıyla eşleştirir. Eşleşme önerisi araştırmacı onayına sunulur. Otomatik kesin eşleşme yalnız **doğrulanmış** (ORCID OAuth) ORCID ile yapılır.
- `coauthors[]` kaynak bazlıdır ve tekilleştirilmemiştir. Yalnız bilgi amaçlı gösterilir, sayıma girmez.

## 6. Tekilleştirme ve senkron

- Kanonik yayın, DOI eşleşmesiyle **kurumlar arası global**. Kurum düzeyi tekil sayım `publication_id` (Ultra'da `maw_publication_id` → Ultra `publication.id`) üzerinden yapılır. Aynı yayın iki Ultra araştırmacısına bağlıysa kurumda **bir kez** sayılır.
- MAW birleştirme yaptığında `a` silinir, `b` kalır. Ultra'daki eşleme güncellenmelidir: merge-candidates işlemi Ultra üzerinden yapıldığında yanıttaki `kept_publication_id` ile yerel kayıt taşınır. MAW'da başka yoldan yapılan birleştirmeler `since` ile görünmez; tam senkron yakalar.
- `since` şunları **kaçırır**: pasifleştirmeler, çeyreklik yeniden hesaplamaları, silinen veya birleştirilen yayınlar (tombstone yok).

  Ultra'nın senkron stratejisi:
  1. İstek bitince `since=watermark` ile artımlı çekim.
  2. **Haftalık tam çekim** (araştırmacı başına, yük dağıtılarak). MAW'da artık bulunmayan `maw_publication_id`'ler "kaynakta kaldırıldı" olarak işaretlenir (silinmez; araştırmacıya ve yöneticiye gösterilir).
  3. Sayfalama `updated_at desc` + offset ile yapıldığı için sayfa kayması olabilir. Ultra, `publication_id` kümesiyle tekilleştirir ve toplam sayıyı doğrular.
- Özet (`summary.totals.new_publications`) kaynaklar arası çift sayıyor. Ultra bildirimlerde bu sayıyı kullanmaz; yeni kanonik yayın sayısını kendi farkından hesaplar.

## 7. SDG

- OpenAlex skorlu, WoS skorsuz (anahtar kelime eşlemesi hatalı olabilir). MAW eşik uygulamıyor.
- **Ultra kuralı:** OpenAlex SDG için kurum ayarlı eşik uygulanır (varsayılan 0.4). WoS SDG ayrı kaynak etiketiyle tutulur. SDG istatistiklerinde kaynak seçimi zorunludur.
- `sdg_openalex_profile` tekilleştirilmemiş ve pasif kayıtları da içeriyor. Kullanılmaz.

## 8. MAW projesine iletilecek düzeltme önerileri

MAW kullanıcının kendi projesidir. Bu maddeler orada düzeltilirse Ultra'daki geçici kurallar kaldırılır.

1. `early_access_year` parse hatası ("OCT 2024" biçimi).
2. `since`: pasifleştirme, çeyreklik değişimi ve silme/birleştirme için tombstone veya `changed_at`.
3. Aynı kaynakta çoklu kayıtta yıllık seri "son gelen kazanır" davranışı.
4. TRDIZIN `needs_review` anlık görüntüsünün geçerli değeri ezmesi.
5. Yazar pozisyonu birleştirme kuralının üç yerde farklı olması.
6. `oa_status` normalizasyonu.
7. WoS `citations=0` yerine null dönmesi.
8. `wos_categories` alanının WoS dışı kaynaklarda doldurulması.
9. CiteScore vekil yılının gelecek yıldan gelebilmesi.
10. JCR için JIF eksikliği (`value` JCI taşıyor).
11. OpenAlex h-index'in tek yazar kaydından, eserlerin ise tüm kayıtlardan gelmesi.
12. Özetteki new/removed sayılarının kaynaklar arası çift sayması.

**Sözleşme genişletme talepleri** (Ultra'nın tam kapasitesi için; bağımsız inceleme bulguları):

13. Yazar başına yapısal kurum bilgisi: `institutions[{name, ror, country}]`, kaynak bazında (E2 kümesi ve uluslararası iş birliği için).
14. Scopus belge düzeyi adreslerin (`extra.affiliations`) `_source_block`'ta verilmesi.
15. WoS ülkelerinin `countries` alanında verilmesi (bugün yalnız OpenAlex).
16. TR Dizin çok dilli başlıkların (`extra.titles`) verilmesi.
17. `openalex` ve `trdizin_author` kimlik girdisi.
18. Kimlik silme/düzeltme ucu (bugün kimlikler yalnız eklenebiliyor).
19. Atıf yapan eser listesi: atıf yapan eserin yılı, indeksi ve öz-atıf bayrağı. Öz-atıf hariç ve pencereli atıf göstergeleri için (ör. ÜİDR B.3.2).
20. Kaynak bazlı sahip/yazarlık blokları.
21. API hız sınırının çoklu süreçte paylaşılan bir limiter'a taşınması.
