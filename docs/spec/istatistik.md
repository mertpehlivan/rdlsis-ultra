# RDL Ultra — İstatistik ve Rapor Spesifikasyonu

> Sürüm 0.1 · 2026-11-05 · Durum: taslak, onay bekliyor
> Girdiler:
> - rdl-sis istatistik kataloğu (20 bölüm, ~150 gösterge)
> - [rdl-sis rapor envanteri](../analiz/rdlsis-rapor-skorlama.md) (skorlama bölümleri yalnız tarihsel kayıt)
> - [MAW metrik semantiği](maw-metrik-semantigi.md)
> - **[Roller, görünürlük ve pano içerikleri](istatistik-roller-panolar.md)**: kim neyi, hangi detayda görür
> - [Mevzuat](mevzuat.md) (doğrulanıyor)
>
> Hedef: **Her gösterge tek bir tanıma sahip olur. Aynı soru her ekranda, raporda, dışa aktarımda ve public sayfada aynı sayıyı verir. Her sayının nasıl hesaplandığı kullanıcıya gösterilir.**

---

## 1. rdl-sis'te neden yanlış sayı çıkıyordu (özet)

| Sorun | Örnek |
|---|---|
| Aynı kavram için birden fazla tanım | "Yayın" 5 ayrı kaynaktan sayılıyor (ES tüm statüler / onaylı Staged / FormEntry 11 kategori / FormEntry 10 kategori / `pub_*` öneki). "Proje" 6 ayrı kategori kümesiyle sayılıyor. |
| Çift sayım | Ortak yayın, her yazar için ayrı doküman. Ortak proje ve bütçe katılımcı sayısı kadar sayılıyor. Kaynaklar toplanıyor (WoS + Scopus + Scholar…). |
| Onaysız veri | PENDING ve REJECTED yayınlar çoğu göstergede sayılıyor. |
| Kapsam | İki farklı birim filtresi var: alt birimleri kapsayan ve kapsamayan. Dekan çoğu sekmede ~0 görüyor. Kart ile detay listesi uyuşmuyor. |
| Yıl anlamı | Yayın yılı, form içindeki serbest yıl, `createdAt`, "atıfın alındığı yıl" ve "yayın yılına göre atıf" uyarısız karışıyor. |
| Payda | "Akademik personel" admin, misafir ve pasif kullanıcıları da sayıyor. Kişi başı oranlar güncel kadroya bölünüyor. |
| Var olmayan kategori | Fikri mülkiyet ve bilimsel faaliyet kartları hep 0. |
| Para | Para birimleri toplanıyor; "1.500.000" kayboluyor. |
| Ders yükü | Güz ve bahar haftalık saatleri toplanıyor (2 kat). |
| Sessiz kesme | 2.000 / 10.000 kayıt sınırları; dışa aktarma 20 satıra kesiliyor. |
| Sahte veri | Uluslararası iş birliği uç noktası mock veri dönüyor. |

---

## 2. Sayım sözleşmesi (pazarlıksız kurallar)

Bu kurallar metrik motorunun içine gömülüdür. Ekranlar bunları yeniden tanımlayamaz.

### 2.1 Eser kümesi (yayın evreni)

Bir eser (`publication`) istatistiğe girmesi için:

1. Araştırmacı tarafından **onaylanmış** olmalı (veya admin tarafından eklenmiş/onaylanmış). Bekleyen ve reddedilen kayıtlar asla sayılmaz. Bunlar ayrı bir "gelen kutusu" göstergesidir.
2. Kaynakta "kaldırıldı" işaretli olmamalı. Admin "koru" demişse istisna.
3. Geri çekilmiş (retracted) olmamalı. Geri çekilmiş eserler ayrı bir göstergede listelenir.
4. Silinmemiş olmalı (soft delete hariç).

Görünürlük kuralı: kurum içi istatistikler gizli işaretli kayıtları da sayar, çünkü bu resmî raporlama gereğidir. **Public istatistikler yalnız public kayıtları sayar.**

Üç adlandırılmış küme vardır. Her metrik hangi kümeyi kullandığını beyan eder.

| Küme | Tanım | Varsayılan kullanım |
|---|---|---|
| **E1 · Kadro dönemi eserleri** | Yayın yılı, yazarın kurumdaki görev dönemine (affiliation) denk gelen eserler | Kurum ve birim panoları |
| **E2 · Kurum adresli eserler** | Eserdeki yazar adres metninde kurum geçen eserler. Eşleşme, kurumun ad varyantları ve alias sözlüğüyle yapılır (MAW `authors[].affiliation` serbest metindir; yazar başına ROR yoktur). | Resmî raporlar (YÖK, ÜİDR, sıralama verileri) |
| **E3 · Kariyer eserleri** | Kişinin tüm onaylı eserleri, dönemden bağımsız | Bireysel profil, İstatistiklerim, performans karşılaştırması |

E2 kuralları:

- Adres eşleşmesi otomatik önerilir. Belirsiz ve eşleşmeyen eserler veri kalitesi ekranında admin onayına düşer.
- Scopus-only ve Scholar-only eserlerde adres bilgisi yoktur. Bunlar "adres bilinmiyor" kovasına düşer; admin elle işaretleyebilir.
- 100+ yazarlı WoS kayıtlarında yazar listesi kırpılmış olabilir.
- **Her E2 metriği kapsama oranını gösterir** ("eserlerin %87'sinde adres bilgisi var").
- MAW yapısal kurum bilgisi (ROR, ülke) sağladığında eşleşme ROR'a geçer (MAW talebi, maw-metrik §8).

**E1 ile E2 sayıları tasarım gereği farklıdır.** Her kart hangi kümeyi kullandığını etiketle gösterir. "Neden farklı?" açıklaması bir tık uzaklıktadır.

Görev dönemi kuralları:

- Ortak atamada (iki birimde yüzde görev) eser, birincil göreve atanır. Kesirli sayımda görev yüzdesiyle bölünür.
- Hiçbir görev dönemine denk gelmeyen eserler E1'e girmez; E3'te kalır.

### 2.2 Tekilleştirme

- Eser kimliği Ultra `publication.id` değeridir. MAW `publication_id`, DOI, WoS UT, Scopus EID ve PMID buna bağlanır. Aynı eser iki araştırmacıda varsa **tek eser, iki yazarlık** olarak tutulur.
- Proje, fikri mülkiyet, ödül, tez danışmanlığı ve sergi gibi ortak çıktılar da **tek kayıt, çok katılımcı** modelindedir.
  - Bir araştırmacı ortak kaydı girdiğinde sistem eşleşme önerir (hibe/proje no, tescil no, öğrenci + tez adı, başlık + kuruluş benzerliği).
  - Diğer katılımcı onaylayınca kayıt birleşir.
  - Birleşmemiş olası kopyalar veri kalitesi ekranında listelenir.

### 2.3 Sayım yöntemi

| Yöntem | Tanım | Nerede |
|---|---|---|
| **Tam sayım (varsayılan)** | En az bir yazarı X biriminde olan eser, X için 1 sayılır. Her toplama düzeyinde (bölüm, fakülte, kurum) eser **bir kez** sayılır. | Tüm panolar |
| **Tam-normalize kesirli sayım (seçenek)** | Eserin her yazarı 1/n pay alır (n = `author_count`, dış yazarlar dahil). Birimin payı, o birimdeki yazarların paylarının toplamıdır. | Birim karşılaştırma, sıralama verisi |

Tam sayımda alt birimlerin toplamı üst birimden büyük olabilir. Ekranda bu "ⓘ Ortak eserler her birimde ayrı sayılır; üst toplam tekildir" notuyla açıklanır.

Kesirli sayımda alt birim toplamları üst birime eşittir. Bunun için her birimin altında iki örtük kova bulunur:
- "doğrudan bu birime bağlı" (kişi alt birime değil, doğrudan üst birime atanmışsa)
- "birimi atanmamış"

Bu kovalar kırılımlarda görünür.

### 2.4 Birime atama ve zaman

- Kişinin geçmişi üç ayrı boyutta tutulur:
  - `affiliation`: birim, kadro/görev, başlangıç, bitiş
  - `academic_title_history`: ÜAK/AAK akademik unvanı
  - `degree`: bilimsel derece
- **Eser, yayın yılındaki birime atanır.** Bu, kişi birim değiştirdiğinde geçmiş istatistiklerin değişmemesini sağlar.
- "Unvana göre" kırılımlar **hangi boyutu kullandığını beyan eder**: akademik unvan (varsayılan), kadro veya derece. Her zaman yayın yılındaki değer kullanılır.
- "Güncel kadro görünümü" ayrı bir seçenektir. Açıkça seçilirse eserler kişinin bugünkü birimine atanır.
- Birim yeniden yapılanmaları (birleşme, kapanma, taşınma) `unit_lineage` (öncül → ardıl) tablosuyla izlenir. Tarihsel raporlar o tarihteki yapıyı ya da bugünkü yapıyı seçerek gösterebilir. Varsayılan: bugünkü yapı, geçmiş görevler ardıl birime eşlenir.

### 2.5 Yıl

| Kavram | Kural |
|---|---|
| Yayın yılı | Eserin etkin `year` değeri: varsa admin veya kullanıcı düzeltmesi, yoksa MAW kanonik `year` (PLAN P4 köken önceliği). Erken erişim yılı kullanılmaz (MAW alanı bozuk). |
| Yılı bilinmeyen eser | Yıl filtresi olan göstergelere girmez. Her panoda "yılı bilinmeyen: N" ibaresi ve veri kalitesi bağlantısı görünür. |
| Proje | İki ayrı gösterge: "başlayan proje (başlangıç yılı)" ve "yürütülen proje (yıl içinde aktif)" |
| Üyelik ve süreli görev (editörlük, kurul) | Yıl içinde aktif olanlar |
| Olay tipli faaliyet (konferans, davetli konuşma) | Olay tarihi yılı |
| Ders | Akademik yıl (2025–2026) + dönem (güz/bahar/yaz, kodlu). Serbest metin yıl yoktur. |
| Kayıt giriş tarihi (`created_at`) | **Hiçbir istatistikte yıl olarak kullanılmaz.** Yalnız "veri girişi etkinliği" göstergesinde kullanılır. |

### 2.6 Atıf

1. **Kaynaklar asla toplanmaz ve ortalaması alınmaz.** Her atıf sayısı kaynak etiketi taşır (WoS Core, WoS All DB, Scopus, OpenAlex, TR Dizin, Scholar).
2. Kurum varsayılan atıf kaynağı bir ayardır (öneri: WoS Core). Panolarda kaynak seçici vardır.
3. Bir eserin X kaynağındaki atıfı, o kaynağa ait kayıtların en büyük değeridir (MAW `sources[]` kuralı).
4. İki ayrı kavram vardır ve ayrı göstergelerdir:
   - **Esere yapılan atıf (kohort):** küme içindeki eserlerin bugüne kadar aldığı atıf. "2020 eserleri kaç atıf aldı?"
   - **Yıl içinde alınan atıf:** yıllık seriden, Y yılında alınan atıflar. Yalnız yıllık serisi olan kaynaklar (WoS, OpenAlex).
5. Kişi profil metrikleri (MAW `source_profiles`: kaynağın kendi h-index ve toplam atıfı), **kurumda olmayan eserleri de içerir**. Bunlar yalnız bireysel bağlamda "kaynak profil değeri" olarak gösterilir, kurumsal toplama girmez.
6. Kurumsal h-index, kümedeki eserlerin seçili kaynaktaki atıflarından Ultra'da hesaplanır.
7. Mendeley okuyucu sayısı atıf değildir. Gösterilecekse "okuyucu" adıyla verilir.
8. Öz-atıf: kaynak sağlıyorsa (WoS `citations_without_self` profil düzeyinde) ayrı gösterilir. Sağlamıyorsa "öz-atıflar düşülmemiştir" notu eklenir.

### 2.7 Çeyreklik ve indeks

- **Birincil çeyreklik kaynağı** panolar için kurum ayarıdır: SJR (varsayılan) veya JCR. Her gösterge kaynağını yazar.
- Eserin çeyrekliği, yayın yılındaki **en iyi kategori çeyrekliğidir**. Vekil yıl kullanılmışsa işaretlenir. Resmî raporlarda vekil yıl kullanımı ayara bağlıdır ve geleceğe ait vekil yıl asla kullanılmaz.
- Payda: **yalnız dergi makaleleri** (article, review).
- Dağılım dört gruba ayrılır:
  - Q1–Q4
  - "kaynakta var, çeyrekliği yok"
  - "kaynakta yok"
  - "sınıflanmamış" (yazım hatasıyla 0'a düşmez)
- İndeks: WoS Core (SCI-E, SSCI, AHCI, ESCI, CPCI-S, CPCI-SSH, BKCI-S, BKCI-SSH), Scopus, TR Dizin, AAK listesi (AZ profili), PubMed. Bir eser birden çok indekste olabilir. "En iyi indeks" kademe sırasına göre belirlenir.
- "JCR değeri" JCI'dir; arayüzde Etki Faktörü denmez.

### 2.8 Kişi paydaları

- **Akademik kadro** = referans tarihinde aktif görevi olan, kadro türü akademik (referans listesinde `academic=true`), hesabı aktif kişiler. Admin, misafir ve idari personel girmez.
- Yıllık oranlarda payda = **o yılın 31 Aralık tarihindeki akademik kadro**. Ayar ile yıl ortalaması seçilebilir.
- Unvan kırılımlarında kodlu değer kullanılır (`academic_title_history`, kadro için `affiliation`, derece için `degree`; §2.4). Metin eşleştirmesi yapılmaz.
- Yaş = referans tarihinde tam yaş. Doğum tarihi yoksa "bilinmiyor" sayılır.

### 2.9 Para

- Para birimleri **asla toplanmaz**. Varsayılan gösterim para birimi başına toplamdır.
- İsteğe bağlı "TRY karşılığı" gösterimi: admin tarafından düzenlenen kur tablosu (öneri: TCMB yıllık ortalama döviz alış kuru; AZ profili için AMB kuru). Kur kaynağı ve tarihi her gösterimde yazılır.
- Tutar `numeric(18,2)` + ISO 4217 kodu olarak saklanır. Metin parse edilmez; form alanı yapısaldır.

### 2.10 Kapsam (yetki)

> Ayrıntılı rol modeli, veri sınıfları (S0–S3), görünürlük matrisi ve görevden yetki türetimi: [istatistik-roller-panolar.md](istatistik-roller-panolar.md). Bu bölüm yalnız birim kapsamının teknik kuralını verir.

- Kapsam = birim ağacı düğümü + **tüm alt birimler** (`ltree <@`). Başka filtre biçimi yoktur.
- Rektör, rektör yardımcısı ve sistem yöneticisi kurumun tamamını görür. Dekan kendi fakültesini (enstitü/YO/MYO dahil), bölüm başkanı kendi bölümünü görür. Ek kapsam ataması (ör. bir koordinatöre iki bölüm) admin tarafından verilebilir.
- Kapsam, sorgu motoru tarafından **zorunlu** uygulanır. İstemciden gelen filtre kapsamı yalnız daraltabilir, genişletemez.

### 2.11 Detay (drill-down) tutarlılığı

- Her kartın detay listesi, kartla **aynı sorgu nesnesinden** üretilir. Ancak listede eser tekil, kartta tekil sayı gösterilir.
- Garanti: `kart değeri == detay listesindeki satır sayısı` (sayım metrikleri için) veya `== satırların toplamı` (toplam metrikleri için). Bu eşitlik CI testinde her metrik için doğrulanır.

### 2.12 Mahremiyet

- Dağılım ve karşılaştırma göstergelerinde grup büyüklüğü **n < 10** ise gösterge gizlenir. Kurum ayarıyla değiştirilebilir, alt sınır 5.
- Histogram kovaları en az 5 kişi içerir.
- Tamamlayıcı grup koruması: bir filtre farkıyla tek kişinin değeri hesaplanabiliyorsa sonuç bastırılır.
- Cinsiyet ve yaş gibi hassas kırılımlar yalnız rektörlük ve yetkili roller tarafından görülür. Public'te hiç gösterilmez.

---

## 3. Mimari

```
Domain modülleri (scholarly, projects, activities, people, organization, metrics)
   │  alan olayları (transactional outbox)
   ▼
Projeksiyon (analytics modülü): olgu tabloları — artımlı güncellenir
   │
   ├── Metrik motoru  ── metrik sözlüğü (kodda tanımlı; etiket ve ayarlar DB'de)
   │      │
   │      ├── Panolar (kurum, birim, birey)
   │      ├── Rapor merkezi (PDF/XLSX)
   │      ├── Public istatistik (yalnız public kayıtlar, önbellekli)
   │      └── Dışa aktarma (CSV/XLSX + tanım sayfası)
   │
   └── Dönem dondurma (resmî raporlar için anlık görüntü)
```

### 3.1 Olgu tabloları (PostgreSQL)

| Tablo | Tanecik (grain) | Ana kolonlar |
|---|---|---|
| `f_work` | eser | yıl, tür, dil, açık erişim (normalize), geri çekilmiş mi, mecra, en iyi indeks, indeks dizisi, çeyreklik (kaynak başına, vekil yıl bayrağı ile), atıf (kaynak başına), FWCI, atıf yüzdeliği, uluslararası mı, SDG dizisi (kaynak + skor), kurum adresli mi, görünürlük |
| `f_work_author` | eser × kurum içi yazar | kişi, yayın yılındaki birim (+ ltree yolu), yayın yılındaki unvan, sıra, ilk/son/sorumlu yazar, kesir (1/n), görev dönemi içinde mi |
| `f_work_citation_year` | eser × kaynak × yıl | alınan atıf |
| `f_person_period` | kişi × yıl (ve referans tarihi) | birim, unvan, akademik mi, aktif mi, cinsiyet, doğum yılı |
| `f_project` / `f_project_member` | proje / proje × kişi | tür, fon kuruluşu (Crossref Funder ID), program, kapsam (ulusal/uluslararası), durum, başlangıç, bitiş, bütçe (tutar + para birimi), rol (yürütücü, araştırmacı, bursiyer…), kişinin o tarihteki birimi |
| `f_ip` / `f_ip_inventor` | fikri hak / hak × kişi | tür, ofis/ülke, başvuru tarihi, tescil tarihi, durum, numara |
| `f_supervision` | öğrenci-tez × danışman | derece, rol (asıl/eş), durum, başlangıç, mezuniyet tarihi, kurum içi mi |
| `f_teaching` | ders açılışı × kişi | akademik yıl, dönem, düzey, haftalık teorik + uygulama saati, öğrenci sayısı |
| `f_activity` | faaliyet × kişi | kayıt tipi kodu, faaliyet grubu, olay mı süreli mi, tarih aralığı, ülke, rol, kapsam |
| `f_award` / `f_award_member` | ödül | tür, veren kuruluş, kapsam, tarih, tutar |
| `f_data_quality` | kişi | kimlik kapsaması, yılı bilinmeyen kayıt, bekleyen gelen kutusu, eşleşmemiş adres, kopya şüphesi, son güncelleme |

- Toplu özet tablolar (ör. birim × yıl × tür × indeks) **projektörler tarafından artımlı güncellenir**. PostgreSQL materialized view artımlı yenilenemediği için ana yol değildir; `pg_ivm` uzantısı değerlendirilir.
- Projektörler durum tabanlıdır: olay geldiğinde agrega yeniden okunur, `version` eskiyse işlem atlanır (PLAN §5.1).
- Önbellek sürümü **metrik ailesi başına** tutulur (`dv_pub`, `dv_cit`, `dv_prj`…). Atıf güncellemesi proje önbelleğini geçersiz kılmaz.
- **Gece doğrulama işi:** olgu tabloları **okuma replikasında** domain tablolarından sıfırdan hesaplanıp sağlama toplamıyla karşılaştırılır. Fark varsa alarm üretilir ve projeksiyon onarılır.

### 3.2 Metrik sözlüğü

Her metrik kodda bir sınıf olarak tanımlanır (formül test edilebilir, SQL enjeksiyonu riski yoktur). DB'de düzenlenebilir meta verisi tutulur:

```
kod: pub.count
ad: {tr: "Yayın sayısı", en: "Number of publications", az: "Nəşrlərin sayı"}
tanım: {tr: "...", en: "...", az: "..."}            ← kullanıcıya "ⓘ Nasıl hesaplanır" olarak gösterilir
küme: E1 | E2 | E3
birim: eser | kişi | atıf | tutar(para) | oran | puan
izinli boyutlar: yıl, birim, unvan, tür, indeks, çeyreklik, kaynak, SDG, dil, açık erişim
varsayılanlar: kaynak, sayım yöntemi, çeyreklik kaynağı
kapsama: hangi alanın bilinmesine dayanır (ör. FWCI) → kapsama oranı döner
mahremiyet: k eşiği
```

Admin şunları düzenleyebilir: etiketler, açıklamalar, varsayılan kaynaklar, eşikler, panolarda hangi metriğin nerede görüneceği. **Admin formül değiştiremez.** Yeni metrik gerekiyorsa kodda eklenir, böylece test zorunluluğu korunur.

### 3.3 Sorgu sözleşmesi

```
POST /api/v1/analytics/query
{ "metric": "pub.count", "filters": {"year": [2021, 2025], "unit": "<id>", "index": ["SCI-E", "SSCI"]},
  "groupBy": ["year", "unit"], "options": {"counting": "whole", "citationSource": "WOS", "set": "E1"} }
→ { "rows": [...], "meta": { "definition": {...}, "dataAsOf": "...", "coverage": 0.93,
     "counting": "whole", "sources": ["WOS"], "suppressed": 0, "frozenPeriod": null, "dataVersion": 18234 } }

POST /api/v1/analytics/drill   (aynı gövde + sayfalama)  → kartla birebir aynı küme
POST /api/v1/analytics/export  (aynı gövde + biçim)     → XLSX: veri sayfası + "Tanımlar ve filtreler" sayfası
```

- Kapsam istekten değil oturumdan gelir.
- Sonuçlar `(metric, filters, scope, dataVersion)` anahtarıyla önbelleklenir.
- Sessiz kesme yoktur: tüm toplamalar SQL'de yapılır, sayfalama yalnız listelerde uygulanır.

### 3.4 Dönem dondurma

- Admin bir dönemi (ör. "2025 takvim yılı", "2025 YÖK raporu") dondurur. O anki olgu satırları `snapshot_id` ile kopyalanır.
- Resmî raporlar dondurulmuş dönemden üretilir. Sonradan eklenen veya düzeltilen kayıtlar dondurulmuş sayıları değiştirmez. Panoda "canlı" ile "dondurulmuş" arasındaki fark gösterilir.
- Dondurmayı kaldırmak gerekçe ister ve audit kaydına düşer.

---

## 4. Gösterge kataloğu

> Panoların yerleşimi ve rol bazlı görünürlüğü: [istatistik-roller-panolar.md §5](istatistik-roller-panolar.md).

Gösterim biçimi: `kod` — ad — tanım (kısa). Sütun "rdl-sis": eşdeğerlik (✓ var, düzeltildi; ✚ yeni).

### 4.1 Genel bakış

| Kod | Gösterge | Tanım | rdl-sis |
|---|---|---|---|
| `pub.count` | Yayın sayısı | E1, tekil eser, yıl filtresi yayın yılına uygulanır | ✓ |
| `pub.count.byType` | Türe göre yayın | Tür referans listesine göre | ✓ |
| `pub.count.indexed` | İndeksli yayın | Seçili indekslerden en az birinde olan eser | ✓ |
| `cit.toWorks` | Esere yapılan atıf | Seçili kaynakta, kümedeki eserlerin atıf toplamı | ✓ (çift sayım düzeltildi) |
| `cit.receivedInYear` | Yıl içinde alınan atıf | Yıllık seriden (WoS/OpenAlex) | ✓ (ayrıştırıldı) |
| `cit.perWork` | Eser başına atıf | `cit.toWorks / o kaynakta indeksli eser sayısı` (aynı küme ve aynı kaynak) | ✓ (payda düzeltildi) |
| `staff.academic` | Akademik kadro | §2.8 | ✓ (payda düzeltildi) |
| `pub.perStaff` | Öğretim elemanı başına yayın | `pub.count(Y) / staff.academic(31.12.Y)` | ✓ |
| `prj.started` / `prj.active` | Başlayan / yürütülen proje | Tekil proje | ✓ |
| `prj.budget` | Proje bütçesi | Para birimi başına; yürütülen projelerde isteğe bağlı yıllara pay edilir | ✓ |
| `ip.total` | Fikri hak | Beş türün toplamı, tekil | ✓ (hep 0 olan hata düzeltildi) |
| `sup.graduated` / `sup.ongoing` | Mezun edilen / süren danışmanlık | Asıl danışman; eş danışman ayrı gösterge | ✓ |
| `act.total` | Bilimsel faaliyet | Olay ve süreli kuralı (§2.5) | ✓ (hep 0 olan hata düzeltildi) |
| `staff.ageByTitle` | Unvana göre yaş ortalaması | Tam yaş, akademik kadro | ✓ |
| `staff.educationAbroad` | Yurt dışında derece alan kişi | **Kişi** sayısı (kayıt değil), en yüksek derece | ✓ |

### 4.2 Yayınlar

`pub.count`, `pub.trend.byType`, `pub.share.articles`, `pub.avgPerYear` (aralıktaki yıl sayısına bölünür), `pub.peak`, `pub.byUnit` (tam ve kesirli), `pub.perStaff.byUnit`, `pub.byTitle` (yayın yılındaki unvan), `pub.byResearcher` (sıralama), `pub.byLanguage`, `pub.byVenue` (en çok yayın yapılan dergiler), `pub.authorship.position` (ilk/son/sorumlu yazar oranları), `pub.multiAuthor.share` (doğru `author_count` ile), `pub.keywords` (normalize yazar anahtar kelimeleri; Keywords Plus ayrı), `pub.researchAreas` (WoS kategorisi / OECD FORD / OpenAlex topic; kaynak etiketli).

### 4.3 Atıflar

`cit.toWorks` (kaynak seçici), `cit.receivedInYear`, `cit.cohortByPubYear`, `cit.window3y` (✚ yayın yılı dahil 3 yıllık sabit atıf penceresi; yalnız WoS/OpenAlex yıllık serisi olan eserler, kapsama oranıyla; eski eserlerin avantajını giderir), `cit.perWork`, `cit.hIndex.institution` (kümeden hesaplanır), `cit.byTitle`, `cit.topWorks` (en çok atıf alan eserler), `cit.topResearchers` (eser kümesine göre; ayrıca kaynak profil değeri sütunu), `cit.sourceComparison` (kaynaklar yan yana, toplanmaz), `cit.selfExcluded` (kaynak sağlıyorsa).

### 4.4 Kalite (çeyreklik ve indeks)

`q.distribution` (Q1–Q4 + yok + kapsam dışı; payda dergi makaleleri), `q.q1q2.share`, `q.trend`, `idx.distribution` (çoklu indeks), `idx.wosCore.count`, `idx.scopus.count`, `idx.trdizin.count`, `idx.aak.count` (AZ), `q.proxyYear.share` (vekil yıl kullanılan oran; şeffaflık için).

### 4.5 Açık bilim ve etki (✚ ayrı sekme)

`oa.share` (normalize sözlük, bilinenler arasında), `oa.byStatus`, `impact.fwci.median` ve `impact.fwci.aboveOne` (varsayılanlar; FWCI dağılımı çarpık olduğu için ortalama ikincildir: `impact.fwci.mean`; kapsama oranıyla; kapsama %50'nin altındaysa gizlenir), `impact.top10.share` (OpenAlex yüzdelik ≥ 0.90), `collab.international.share` (kurum ülkesi dışında en az bir ülke adresi; **kaynak: yalnız OpenAlex**, çünkü MAW ülke bilgisini yalnız OpenAlex için veriyor; etiket ve kapsama oranı zorunlu), `collab.domesticInstitutions`, `collab.countries` (harita; **gerçek veri**, mock yok), `collab.coAuthorNetwork`.

### 4.6 Araştırmacılar ve kadro

`staff.academic.byTitle`, `staff.byUnit`, `staff.gender` (yetkili), `staff.gender.managers` (idari görev atamasından, sistem rolünden değil), `staff.age`, `staff.languages` (yabancı dil yeterliği, unvana göre), `staff.identifierCoverage` (ORCID / Scopus / WoS / Scholar / YÖKSİS; eksik kişi listesiyle), `staff.profileFreshness` (son kullanıcı güncellemesi), `staff.table` (araştırmacı tablosu: kaynak başına h ve atıf, eser sayısı; tüm satırlar dışa aktarılır, 20 satır sınırı yok).

### 4.7 Projeler

`prj.started`, `prj.active`, `prj.completed`, `prj.cancelled` (tarih ve durum kuralı), `prj.byFunderClass` (TÜBİTAK / AB / BAP / sanayi / uluslararası diğer / ulusal diğer; **fon kuruluşu referans kodundan**, alt-string eşleşmesi yok), `prj.byFunder`, `prj.byRole`, `prj.budget.byCurrency`, `prj.budget.tryEquivalent` (kurlu), `prj.collaboration` (ulusal ve uluslararası ortaklı), `prj.byTitle`, `prj.perStaff`, `prj.sdg`.

### 4.8 Fikri mülkiyet

`ip.applications` (başvuru yılı), `ip.grants` (tescil yılı), `ip.byType`, `ip.byOffice` (TÜRKPATENT / EPO / USPTO / WIPO-PCT / AzPatent…; ülke boşsa "bilinmiyor", ulusal sayılmaz), `ip.byStatus`, `ip.inventors`.

### 4.9 Bilimsel faaliyetler

`act.byGroup`, `act.byType`, `act.trend`, `act.byCountry` (yabancı ülke sayısı ayrı), `act.perStaff` (payda: akademik kadro), `act.refereeJournals` (yalnız hakemlik kayıt tipleri), `act.editorial`, `act.invitedTalks`, `act.topContributors`.

### 4.10 Başarılar

`award.count.byType`, `award.byScope` (uluslararası / ulusal / kurum içi; **referans kodundan**), `award.byGrantor`, `scholarship.amount.byCurrency`, `media.count`. Grup ödülü tek kayıt olarak sayılır.

### 4.11 Ders yükü

| Kod | Tanım |
|---|---|
| `teach.weeklyLoad.mean` | Kişi başına **dönem** haftalık ders saati ortalaması (güz ve bahar ayrı; yıllık değer iki dönemin ortalaması, toplamı değil) |
| `teach.courses` | Dönemde verilen ders sayısı |
| `teach.byLevel` | Ön lisans / lisans / yüksek lisans / doktora (kodlu) |
| `teach.bySemester` | Güz / bahar / yaz (kodlu) |
| `teach.byUnit` | Birim bazında |
| `teach.table` | Kişi tablosu; tüm sütunlar aynı pencerede, yoğun (dense) sıralama |

### 4.12 Tez danışmanlığı

`sup.graduated` (mezuniyet yılı, asıl danışman), `sup.graduated.co` (eş danışman), `sup.ongoing` (referans tarihinde süren), `sup.byDegree`, `sup.internal` (kurum içi öğrenci; **kurum kimliğiyle**, alt-string eşleşmesi yok), `sup.topAdvisors`.

### 4.13 Sürdürülebilirlik (SDG)

`sdg.works` (eser başına SDG; OpenAlex eşik ≥ ayar, varsayılan 0.4; WoS ayrı kaynak), `sdg.projects` (ayrı), `sdg.activities` (✚ yayın dışı faaliyetler), `sdg.coverage` (etiketli / etiketsiz), `sdg.trend`. "Atıf" kelimesi kullanılmaz.

### 4.14 Birim karşılaştırma ve sıralama verileri

- `unit.compare`: seçili birimler için standart gösterge seti. Tam ve kesirli sayım ile kişi başı değerler. Payda o yılın kadrosudur.
- `unit.activityMatrix` (✚): birim × faaliyet türü pivotu (AVESİS boşluğu).
- `ranking.export` (✚, F9 sonrası): THE / QS / URAP veri talep şablonları. Alan eşlemesi sözlükte tutulur.

### 4.15 Veri kalitesi (✚)

`dq.identifierCoverage`, `dq.unknownYear`, `dq.pendingInbox` (gelen kutusunda bekleyenler, kişi bazında), `dq.duplicateSuspects`, `dq.unmatchedAffiliation`, `dq.removedAtSource`, `dq.staleProfiles`, `dq.mawReconciliation` (§6.3). Her gösterge düzeltme ekranına bağlantı verir.

### 4.16 Bireysel (İstatistiklerim ve public profil)

- **Kaynak profil kartları:** her kaynak için h-index, atıf, eser sayısı, i10 ve veri tarihi. "En yüksek" etiketiyle tek sayı gösterilmez; isteğe bağlı vurgulanan kaynak kurum ayarıdır.
- **E3 kümesinden:** yayın sayısı ve trend, tür dağılımı, en çok yayın yapılan mecralar, yazar pozisyonları, açık erişim, FWCI, uluslararası iş birliği.
- **Yıllık atıf grafiği:** "alınan atıf" ve "yayın yılına göre atıf" ayrı sekmelerdedir.
- **Ortak yazarlar:** kurum içi kişiler eşleştirilmiş, dış yazarlar isim varyantı birleştirilmiş olarak gösterilir.
- **Metrik geçmişi:** `metric_observation` serisinden.
- **Public profilde:** yalnız public kayıtlar ve kurumun açtığı metrikler gösterilir.

### 4.17 Public ana sayfa

Sayaçlar (araştırmacı = akademik kadro, yayın, proje, birim, SDG eser sayısı), trend grafiği, çeyreklik pastası ve araştırma alanları (doğru bölünmüş, normalize). Hepsi yalnız public ve onaylı kayıtlardan üretilir, ISR ile önbelleklenir ve veri tarihi gösterilir.

---

## 5. Raporlar

Rapor merkezi grupları: Araştırmacı · Birim · Araştırma ve Çıktı · Resmî (✚). Her rapor:

- Metrik sözlüğündeki metriklerden oluşur; rapora özel hesaplama yoktur.
- Kapsam, filtre, dönem, sayım yöntemi, kaynaklar, veri tarihi ve "canlı mı dondurulmuş mu" bilgisini başlıkta taşır.
- PDF (kurum markalı, üç dilde) ve XLSX (sayısal hücreler + "Tanımlar" sayfası) olarak üretilir.
- Uzun raporlar arka plan işinde üretilir ve bildirimle teslim edilir. Zamanlanmış raporlar e-postayla gönderilebilir.

| Kod | Rapor | Not |
|---|---|---|
| R-ARS-01 | Araştırmacı kimlik kapsaması | Eksik kişi listesiyle |
| R-ARS-02 | Bilgi güncelleme denetimi | `last_user_edit_at` (senkron güncellemeleri sayılmaz) |
| R-BRM-01 | Birim faaliyet raporu | Tüm filtreler tüm bölümlere uygulanır |
| R-BRM-02 | SDG raporu | Alt birimler dahil, kesme yok |
| R-BRM-03 | Faaliyet sayıları (birim × tür matrisi) | Onaylı kayıtlar; kaynak seçici |
| R-ARC-01 | Projeler ve fon | Tekil proje; para birimi başına; fon sınıfı koddan |
| R-ARC-02 | Fikri mülkiyet | Ofis kodu; başvuru ve tescil ayrı |
| R-ARC-03 | Yıllık araştırma performansı | Tek tutarlı küme |
| R-RSM-01 | YÖK ÜİDR / izleme göstergeleri | Gösterge kodları ve tanımları güncel şablona birebir (bkz. `mevzuat.md`); E2 kümesi; dondurulmuş dönemden |
| R-RSM-02 | YÖK yıl sonu faaliyet raporu | ✚ |
| R-RSM-03 | AZ Bilim ve Eğitim Bakanlığı göstergeleri | ✚ (AZ profili; resmî metodoloji bulunamadı, pilot kurumla tanımlanacak) |
| R-RSM-04 | YÖKAK KİDR Ek-4 Ar-Ge göstergeleri (4.1–4.26) | ✚ `mevzuat.md` §4.2 eşlemesi |
| R-ARS-03 | Akademik CV | ✚ YÖK formatı, kurum formatı ve CSL atıf biçimiyle |

---

## 6. Doğruluk güvencesi

### 6.0 Bağımsız doğruluk kahini (oracle)

Her metrik kombinasyonunu elle hesaplamak mümkün değildir. Bu yüzden üç katmanlı bir doğrulama yapılır:

1. **Bağımsız kahin.** Metrik motorundan ayrı, sade ve okunabilir bir referans uygulama (domain tablolarından düz SQL veya Python) aynı tanımı hesaplar. CI, altın veri seti üzerinde metrik × kapsam × filtre kombinasyonlarını (rastgele örneklenmiş + sınır durumları) motor ile kahin arasında karşılaştırır. Kahin, metrik motorunun kodunu kullanamaz.
2. **Elle doğrulanmış örneklem.** Her metrik için en az bir, kritik metrikler için beş kombinasyon elle hesaplanır ve iki kişi tarafından kontrol edilir (`expected.xlsx`).
3. **Gerçek veri.** Anonimleştirilmiş rdl-sis veri setinde motor, kahin ve fark açıklama raporu karşılaştırılır.

### 6.1 Altın veri seti (golden dataset)

`apps/api/src/test/resources/golden/` altında elle kurulmuş, gerçekçi bir kurum bulunur:

- **Yapı:** 3 fakülte, 1 enstitü, 8 bölüm, 60 kişi. Unvan ve birim geçmişleri var; 2 kişi yıl içinde birim değiştiriyor, 1 birim birleşiyor.
- **Eserler (400):**
  - birimler arası ortak eserler, aynı eserin iki kurum içi yazarı
  - çok kaynaklı ve çelişen atıflar, vekil yıl çeyreklikleri
  - geri çekilmiş, yılı bilinmeyen, kurum adressiz eserler
  - 100+ yazarlı WoS kaydı
- **Diğer kayıtlar:**
  - çok katılımcılı ve çok para birimli projeler, iptal edilmiş proje
  - ortak patentler
  - eş danışmanlı tezler
  - güz/bahar/yaz dersleri
  - grup ödülleri
- **Beklenen değerler:** kahin çıktısı + elle doğrulanmış örneklem (`expected.xlsx`), §6.0'a göre.

Her metrik için bu set üzerinde test zorunludur. Beklenen değer dosyası değişirse PR'da ayrıca onay gerekir.

### 6.2 Değişmezler (property-based testler)

1. Kart = detay listesi (§2.11).
2. Kesirli sayımda alt birimler toplamı + örtük kovalar (doğrudan bağlı / atanmamış) = üst birim.
3. Tam sayımda üst birim ≤ alt birimler toplamı + örtük kovalar; üst birim = tekil eser sayısı.
4. Kapsam izolasyonu: A fakültesi dekanı, B fakültesine ait hiçbir satırı hiçbir metrikte göremez.
5. İlgisiz filtre sonucu değiştirmez (ör. atıf kaynağı seçimi yayın sayısını değiştirmez).
6. Hiçbir metrik farklı para birimlerini toplamaz (tip sistemi: `Money` toplama yalnız aynı para biriminde).
7. Hiçbir metrik farklı atıf kaynaklarını toplamaz (tip sistemi: `CitationCount<Source>`).
8. Dondurulmuş dönem sonuçları, canlı veri değişse de sabit kalır.
9. **Hassas boyutlarda** (cinsiyet, yaş, performans karşılaştırması) gizlenen (n < k) hücreler tamamlayıcı sorguyla geri hesaplanamaz. Yayın sayıları gibi public veriler bu kısıta tabi değildir.

### 6.3 Mutabakat

- **MAW mutabakatı (gece):** MAW'a yeni çağrı yapılmaz; son çekimde saklanan `overview` kullanılır. Her araştırmacı için Ultra'daki onaylı, aktif eser sayısı ile MAW `overview.publications.total` karşılaştırılır. Fark şu kovalarla açıklanmalıdır:
  - bekleyen gelen kutusu
  - reddedilenler
  - yalnız Ultra'da elle eklenenler
  - **kural gereği dışlananlar** (Scholar-only, DOI'siz ORCID-only, başlıksız)
  - birleşme bekleyenler

  Açıklanamayan fark veri kalitesi uyarısı üretir.
- **Projeksiyon mutabakatı (gece):** §3.1.
- **rdl-sis göç karşılaştırması:** göç aracı her metrik için rdl-sis değeri, Ultra değeri ve fark nedenini (çift sayım düzeltmesi, statü filtresi, kapsam düzeltmesi vb.) içeren bir "fark açıklama raporu" üretir. Kurumlar geçişte sayıların neden değiştiğini bu raporla görür.

### 6.4 Performans hedefleri

- Pano sorgusu p95 < 300 ms (10 bin kişi, 200 bin eser ölçeğinde test verisiyle; PLAN §1 hedef ölçeği).
- **DORA ilkesi:** bireysel karşılaştırma ve sıralama ekranlarında dergi düzeyi metrikler (çeyreklik, JCI) tek başına değerlendirme ölçütü olarak sunulmaz; ekranda bu ilke açıklanır.
- Rapor üretimi < 30 s; daha uzunsa arka plan işine geçer.
- Projeksiyon gecikmesi (olay → pano) < 60 s.

---

## 7. Bileşik göstergeler (RDL Newton ve performans karşılaştırması)

> **Kapsam dışı (PLAN K19):** Akademik teşvik, doçentlik, atama-yükseltme ve AAK unvan kriterleri gibi mevzuata dayalı puan hesaplamaları Ultra'da **yoktur**. Ultra bu süreçler için ham veriyi (kayıtlar, indeks, çeyreklik, yazar sırası) eksiksiz ve dışa aktarılabilir biçimde sağlar; puanı hesaplamaz.

### 7.1 RDL Newton

- rdl-sis formülü sözlüğe taşınır. Alt skorlar referans kodlarıyla beslenir.
- Ağırlıklar admin tarafından düzenlenir; toplam 1 değilse yayınlanamaz.
- Atıflar kaynaklar arası toplanmaz (kurum kaynağı kullanılır).
- Bütçe para birimi başına, kurla TRY karşılığı alınarak hesaplanır.
- Her hesaplama girdileriyle saklanır; yeniden hesaplama yetki ve sıklık kuralına bağlıdır.
- "Kurum içi değerlendirme göstergesidir, resmî puan değildir" notu taşır.
- **Görünürlük (K27):** bireysel skor yalnız kişinin kendisine görünür. Yöneticiler anonim dağılımı görür. Public ana sayfada Newton sıralaması **yoktur** (rdl-sis'teki "en yüksek Newton" listesi kaldırılır).

### 7.2 Bireysel performans karşılaştırması

- **Çekirdek göstergeler:** yayın (son 5 yıl, E3), Q1+Q2 (son 5 yıl), atıf ve h-index (kaynak seçili, kariyer), proje (son 5 yıl).
- **İsteğe bağlı göstergeler:** mezun öğrenci, ders yükü (sıralanmaz), FWCI (kapsama ≥ %50 ise).
- **Akran grubu:** bölüm, fakülte veya kurum; unvan kodu ile.
- **Konum kategorileri:** medyan tabanlı (EN ÜST / ÜSTÜNDE / TİPİK / ALTINDA / ORTAK SIFIR / VERİ YOK).
- **Mahremiyet:** §2.12; k = 10, tamamlayıcı grup koruması.
- Ders yükü dönem ortalamasıdır (§4.11).

---

## 8. Kabul kriterleri (istatistik modülü)

Modülün "tamam" sayılması için aşağıdakilerin hepsi sağlanmalıdır. Uygulama durumu (F6, 2026-11-05) her maddenin altında; ayrıntı: [analytics-impl.md](analytics-impl.md).

- [ ] §4'teki her metrik sözlükte tanımlı; üç dilde ad ve açıklama onaylı.
  - Uygulandı (78 kod, tr/en/az etiketli, açıklamalar onay bekliyor): §4.1 genel bakış (staff.educationAbroad hariç); §4.2 `pub.count`, `pub.count.byType`, `pub.trend.byType`, `pub.share.articles`, `pub.avgPerYear`, `pub.peak`, `pub.byUnit` (tam + kesirli), `pub.perStaff`, `pub.perStaff.byUnit`, `pub.byTitle`, `pub.byResearcher`, `pub.byLanguage`, `pub.byVenue`, `pub.authorship.position`, `pub.multiAuthor.share`, `pub.count.indexed`; §4.3 `cit.toWorks`, `cit.receivedInYear`, `cit.cohortByPubYear`, `cit.perWork`, `cit.hIndex.institution`, `cit.topWorks`, `cit.sourceComparison`; §4.4 `q.distribution`, `q.q1q2.share`, `q.proxyYear.share`, `idx.distribution`, `idx.wosCore/scopus/trdizin/aak.count` (`q.trend` = `q.distribution` + `groupBy year`); §4.5 `oa.share`, `oa.byStatus`, `impact.fwci.median/aboveOne/mean` (kapsama < %50 gizlenir), `impact.top10.share`; §4.6 `staff.academic(.byTitle)`, `staff.byUnit`, `staff.byPosition`, `staff.gender`, `staff.age`, `staff.ageByTitle` (S2, k-bastırma + tamamlayıcı koruma), `staff.identifierCoverage`; §4.7 `prj.started/active/completed/cancelled`, `prj.byFunderClass`, `prj.byRole`, `prj.budget.byCurrency`, `prj.perStaff`, `sdg.projects`; §4.8 `ip.applications`, `ip.grants`, `ip.byType`, `ip.byOffice`, `ip.total`; §4.9 `act.total`, `act.byType`, `act.byGroup`, `act.trend`, `act.perStaff`; §4.10 `award.count`, `award.count.byType`, `award.byScope`; §4.11 `teach.weeklyLoad.mean` (dönem ortalaması; yıllık = güz ve bahar ortalamalarının ortalaması), `teach.courses`; §4.12 `sup.graduated`, `sup.graduated.co`, `sup.ongoing`, `sup.byDegree`; §4.13 `sdg.works`, `sdg.coverage`; §4.15 `dq.identifierCoverage`, `dq.unknownYear`, `dq.pendingInbox`, `dq.duplicateSuspects`, `dq.unmatchedAffiliation`, `dq.removedAtSource`, `dq.retracted`, `dq.staleProfiles`; §4.16 `GET /api/v1/me/stats` (E3 + kaynak profil kartları); §4.17 `GET /api/v1/public/stats`.
  - Boyut olarak karşılanan (ayrı kod yok): `cit.byTitle`, `prj.byTitle`, `ip.byStatus`, `teach.byLevel/bySemester/byUnit`, `sdg.trend`, `unit.compare`, `unit.activityMatrix`.
  - Tamamlama (2026-11-05, V18, ayrıntı [analytics-impl.md §7](analytics-impl.md)): `staff.educationAbroad`, `staff.gender.managers` (S2), `staff.languages`, `staff.table` (tüm sütunlar, adlı, satır sınırı yok), `pub.keywords`, `cit.window3y`, `cit.citedShare`, `cit.perStaff`, `cit.topResearchers` (+ kaynak profil sütunu), `cit.selfExcluded` (kaynak sağlıyorsa; değilse not), `collab.international.share` ve `collab.countries` (yalnız OpenAlex ülkeleri, kapsama oranıyla), `prj.byFunder`, `prj.collaboration` (proje formundaki yapısal ortak listesi), `prj.budget.tryEquivalent` (kur tablosu), `scholarship.amount.byCurrency`, `ip.inventors`, `act.byCountry`, `act.topContributors`, `award.byGrantor`, `teach.table`, `sup.internal`, `sup.topAdvisors`, `sdg.activities`, `dq.mawReconciliation`. Sözlükte toplam 108 metrik kodu.
  - **Uygulanmadı:** `pub.researchAreas` (eser başına araştırma alanı saklanmıyor), `collab.domesticInstitutions` ve `collab.coAuthorNetwork` (MAW yazar başına yapısal kurum kimliği vermiyor; maw-metrik §8 talep 13), `ranking.export`, ağırlıklı veri kalitesi skoru; bireysel sayfada ortak yazarlar.
  - SDG: eserde yalnız etiket dizisi saklandığından OpenAlex skor eşiği (0,4) analitikte uygulanamıyor; kaynak başına SDG skoru ingest'e eklenmeli.
- [ ] Her metrik altın veri setinde kahin (oracle) ile birebir; elle doğrulanmış örneklem yeşil.
  - Kısmen: tamamlama metriklerinin tamamı `AnalyticsCompletionTest` içinde bağımsız `OracleCatalogue` (alan tablolarından düz SQL + Java) ile kapsam × yıl kombinasyonlarında karşılaştırılıyor (300+ kontrol). `AnalyticsGoldenTest` programatik altın veri seti (3 fakülte + 1 enstitü, 8 bölüm, birim birleşmesi, yıl içinde birim değiştiren ve eşzamanlı görevli kişiler, ~170 eser, ~150 kayıt) ve bağımsız kahin (`Oracle`, domain tablolarından düz SQL + Java) ile `pub.count` (E1/E2/E3, tam/kesirli), `pub.byUnit`, `cit.toWorks`, `cit.perWork`, `cit.hIndex.institution`, `q.distribution`, `oa.share`, `staff.academic`, `prj.started`, `prj.active`, `prj.budget.byCurrency`, `ip.grants`, `sup.graduated(.co)`, `award.count`, `act.total`, `teach.weeklyLoad.mean` kapsam × yıl × seçenek kombinasyonlarında (400+ kontrol) karşılaştırılıyor; Fakülte C için elle hesaplanmış örneklem ayrı testte. Diğer metrikler kahinde yok; `expected.xlsx` ve iki kişilik kontrol yapılmadı.
- [ ] §6.2 değişmezlerinin tamamı CI'da yeşil.
  - Testli: kart = detay (sayım ve toplam), kesirli toplanabilirlik (alt birim + örtük kovalar = üst), tam sayımda üst = tekil eser ≤ alt toplamı, kapsam izolasyonu, ilgisiz filtre, para birimi ve atıf kaynağı toplanmaz, dondurulmuş dönem sabitliği, S2 tek-hücre tamamlayıcı kurtarılamazlık. Tip sistemi düzeyinde `Money`/`CitationCount<Source>` yok; kural SQL'de (para birimi ve kaynak her zaman grup anahtarı).
- [ ] rdl-sis'teki her pano kartı ve her rapor sütunu Ultra'da bir metriğe eşlenmiş (eşdeğerlik tablosu %100). — Yapılmadı.
- [x] Rektör, dekan ve bölüm başkanı rolleriyle kapsam testleri yeşil. — Testli (rektör, dekan, bölüm başkanı, araştırmacı, anonim). Konu rolleri: `stats.dashboard.pNN.view` / `.named` atomları sorgu motorunda zorlanıyor; `DashboardMatrixTest` roller-panolar §4.2 matrisinden (spesifikasyondan kopyalanan tablo) 14 rol × 20 pano = 280 görünürlük/düzey kontrolü üretiyor. §4.2'deki parantezli alt kısıtlar (ör. "sanayi", "tescilli") pano altı filtre olarak uygulanmıyor.
- [x] Dondurulmuş dönem ile resmî rapor üretimi uçtan uca test edilmiş. — R-RSM-01 (ÜİDR 2023 kod kitabı) ve R-RSM-04 (KİDR v3.2.1 Ek-4) yalnız dondurulmuş dönemden üretiliyor (canlı istek reddedilir), XLSX ve PDF testli. Ultra'nın hesaplayamadığı göstergeler durum ve gerekçeyle satırda. R-RSM-02 ve R-RSM-03 bekliyor (doğrulanmış resmî şablon yok). Gösterge kodları resmî kaynakla yıllık doğrulanmalı (mevzuat.md D1, D2).
- [x] MAW ve projeksiyon mutabakat işleri çalışıyor ve alarm üretiyor. — Projeksiyon mutabakatı testli. MAW mutabakatı (gece, MAW çağrısı yok): son çekimde saklanan overview toplamı ile Ultra'daki onaylı aktif eserler; fark bekleyen gelen kutusu, reddedilenler, yalnız Ultra'da elle eklenenler, kural gereği dışlananlar (artık çekimde kaydediliyor) ve birleşme bekleyenlerle açıklanıyor; açıklanamayan fark audit alarmı ve `dq.mawReconciliation` üretiyor. `AnalyticsCompletionTest` ve `MawFlowTest` ile testli.
- [ ] Performans hedefleri (§6.4) yük testinde sağlanmış. — Yük testi düzeneği var (`mvn test -Pperf`, 10 bin kişi / 200 bin eser / 20 bin proje). Geliştirici makinesinde ayarlama sonrası p95: kayıt ve kadro metrikleri 41–114 ms (hedef içinde), eser metrikleri 360–1 400 ms, `cit.window3y` 2,5 s; **hedef henüz sağlanmadı**. Sonuçlar ve kalan işler: [analytics-impl.md §7](analytics-impl.md).
