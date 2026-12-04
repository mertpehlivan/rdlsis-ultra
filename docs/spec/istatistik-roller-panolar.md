# RDL Ultra — İstatistik: Roller, Görünürlük ve Pano İçerikleri

> Sürüm 0.2 · 2026-11-05 · Durum: K20–K27 onaylandı
> Tamamlayıcı belge: [istatistik.md](istatistik.md). O belge sayım kurallarını ve metrik tanımlarını içerir; bu belge **kimin neyi, hangi detayda gördüğünü** ve **her panoda hangi verinin bulunduğunu** tanımlar.
>
> rdl-sis'te tüm yönetici rolleri (rektör, rektör yardımcısı, dekan, bölüm başkanı, sistem yöneticisi) aynı sekmeleri aynı detayda görüyordu; fark yalnız birim kapsamıydı. Hassas veri ayrımı, adlı/anonim ayrımı, konu bazlı roller ve görev süresine bağlı yetki yoktu.

---

## 1. İlkeler

1. **Asgari yetki.** Her rol, görevini yapmak için gereken en düşük detayı görür. Toplu sayı yeterliyse kişi adı gösterilmez.
2. **Yetki görevden doğar.** Yönetici yetkisi, kişinin idari görev kaydından (ör. "X Fakültesi Dekanı, 01.09.2025–") otomatik türetilir. Görev bitince yetki de biter. Vekâlet ve geçici yetki admin tarafından süreli olarak verilir.
3. **Kapsam ağaçtır.** Yönetici kendi biriminin tüm alt birimlerini görür, üst ve kardeş birimlerin ayrıntısını görmez (karşılaştırma kuralı §4.3).
4. **Veri sınıfı belirleyicidir.** Aynı panoda farklı sınıftaki veriler farklı rollere açılır (§3).
5. **Değerlendirme kişiye özeldir.** Bir kişinin akranlarına göre konumu (yüzdelik, kategori) yalnız kişinin kendisine gösterilir. Yöneticiler yalnız anonim dağılımı görür (DORA / Leiden ilkeleri).
6. **Her hassas erişim izlenir.** Adlı listeler, S1/S2 sınıfı veriler ve tüm dışa aktarımlar audit kaydına düşer. Dışa aktarılan dosyaya kullanıcı adı ve tarih filigranı eklenir.
7. **Her şey yapılandırılabilir.** Bu belgedeki matris varsayılandır. Admin, rol izin setlerini değiştirebilir; değişiklik audit'li ve gerekçelidir.

---

## 2. Roller

### 2.1 Birim kapsamlı yönetici rolleri (görevden türetilir)

| Kod | Türkiye | Azerbaycan | Görev atandığı birim tipi | Kapsam |
|---|---|---|---|---|
| `REKTOR` | Rektör | Rektor | Rektörlük | Kurumun tamamı |
| `REKTOR_YRD` | Rektör Yardımcısı | Prorektor | Rektörlük | Kurumun tamamı; **portföy** ile pano seti daraltılabilir (araştırma / eğitim / uluslararası / kalite) |
| `BIRIM_YONETICISI` | Dekan, Enstitü Müdürü, Yüksekokul Müdürü, MYO Müdürü | Dekan, İnstitut direktoru | Fakülte, enstitü, YO, MYO | Birim + alt birimler |
| `BIRIM_YONETICI_YRD` | Dekan Yardımcısı, Müdür Yardımcısı | Dekan müavini | Aynı | Aynı kapsam, daha dar veri sınıfı |
| `BOLUM_BASKANI` | Bölüm Başkanı | Kafedra müdiri | Bölüm | Bölüm + anabilim dalları |
| `ABD_BASKANI` | Anabilim Dalı Başkanı | — | Anabilim dalı | Anabilim dalı |
| `MERKEZ_MUDURU` | Araştırma/Uygulama Merkezi Müdürü | Mərkəz müdiri | Araştırma merkezi | Merkez üyeleri (üyelik kaydından) |

**Birim tipleri:** rdl-sis'teki tiplere (Rektörlük, Fakülte, Enstitü, YO, MYO, Bölüm, Program, Araştırma Merkezi, Koordinatörlük, İdari Birim) **Anabilim Dalı** eklenir. Rol → birim tipi kuralları referans verisidir ve admin tarafından düzenlenir.

### 2.2 Konu kapsamlı kurumsal roller (admin atar)

Bu roller birim yöneticisi değildir. Kurumun tamamını, ama yalnız ilgili konu panolarında görürler.

| Kod | Örnek görev | Gördüğü panolar |
|---|---|---|
| `KALITE_KOORD` | Kalite Koordinatörü, YÖKAK/ÜİDR raporlama sorumlusu | Resmî göstergeler, dönem dondurma, veri kalitesi, tüm panoların toplu hali |
| `ARASTIRMA_KOORD` | Araştırma Koordinatörü, BAP Koordinatörü, AZ: elmi katib | Yayın, atıf, kalite, açık bilim, iş birliği, projeler, SDG, veri kalitesi |
| `TTO` | Teknoloji Transfer Ofisi | Fikri mülkiyet (yayımlanmamış başvurular dahil), sanayi projeleri, sanayi ortak yayınlar |
| `ULUSLARARASI_OFIS` | Uluslararası İlişkiler | İş birliği, uluslararası projeler, akademik hareketlilik |
| `KUTUPHANE` | Kütüphane / Açık Bilim | Açık bilim, tam metin ve lisans, yayın veri kalitesi |
| `VERI_SORUMLUSU` | Kurumsal veri sorumlusu | Veri kalitesi (adlı), kimlik kapsaması, gelen kutusu durumu; değerlendirme verisi yok |

### 2.3 Diğer roller

| Kod | Açıklama |
|---|---|
| `SISTEM_YONETICISI` | Teknik yönetim ve tüm veriyi düzenleme. İstatistikte toplu ve adlı veriyi görür. Hassas kişisel kırılımlar (S2) ve bireysel değerlendirme (S3) varsayılan olarak kapalıdır. |
| `ARASTIRMACI` | Yalnız kendi verisi ve kendi konumu (§5.20) |
| `ZIYARETCI` | Public istatistikler (§5.21) |

### 2.4 Görev → yetki türetimi

```
idari_görev(kişi, görev_tipi, birim, başlangıç, bitiş, vekâlet_mi)
   └─ görev_tipi.yetki_rolü  (referans verisi: "Dekan" → BIRIM_YONETICISI)
        └─ etkin yetki = rol izin seti × birim alt ağacı × [başlangıç, bitiş]
```

- **Birden çok görev:** izinlerin birleşimi geçerlidir. Örnek: hem dekan hem araştırmacı olan kişi her ikisini görür.
- **Vekâlet:** "dekan vekili" görevi aynı izinleri süreli olarak verir.
- **Görev bitişi:** ertesi gün yetki otomatik düşer. Kişi ve ilgili admin bilgilendirilir.
- **Elle yetki:** admin herhangi bir kişiye süreli rol verebilir (ör. dış değerlendirme dönemi için kalite ekibine). Gerekçe zorunludur ve audit'e düşer.
- **YÖKSİS'ten gelen idari görevler** otomatik öneri olarak gelir; admin onaylar.

---

## 3. Veri sınıfları ve görünürlük düzeyleri

### 3.1 Veri sınıfları

| Sınıf | Tanım | Örnekler |
|---|---|---|
| **S0 · Akademik çıktı** | Doğası gereği public ya da yayımlanmış akademik veri | Yayın, atıf, çeyreklik, indeks, açık erişim, SDG, iş birliği ülkeleri, tamamlanmış ve public projeler, tescilli patentler, ödüller, tez sayıları, bilimsel faaliyetler, kadronun unvana göre sayısı |
| **S1 · Kurum içi** | Kurum yönetimi için gerekli, dışa açık olmayan veri | Proje bütçeleri, burs tutarları, ders yükü, yayımlanmamış patent başvuruları, gizli işaretli kayıtlar, kişi iletişim bilgileri, veri kalitesi ve profil güncelliği, gelen kutusu durumu, öğrenci adları |
| **S2 · Hassas kişisel** | KVKK açısından hassas; yalnız toplu ve eşik üzerinde gösterilir | Cinsiyet, yaş ve doğum yılı, uyruk, engellilik (tutuluyorsa) |
| **S3 · Bireysel değerlendirme** | Bir kişinin akranlarına göre konumu veya bileşik puanı | Performans yüzdeliği ve konum kategorisi, RDL Newton bireysel skoru |

### 3.2 Görünürlük düzeyleri

| Düzey | Anlamı |
|---|---|
| **—** | Görmez |
| **T** · Toplu | Sayılar, oranlar, dağılımlar, trendler. Kişi adı yok. S2 verisinde n < k hücreleri gizlenir. |
| **A** · Adlı | Kişi bazında satırlar (araştırmacı tablosu, katkıcı listeleri, detay listeleri) |
| **K** · Kendi | Yalnız kendi verisi |
| **P** · Public | Yalnız public kayıtlardan; giriş gerektirmez |

---

## 4. Görünürlük matrisi

### 4.1 Veri sınıfı × rol (kendi kapsamı içinde)

| Rol | S0 | S1 | S2 | S3 |
|---|---|---|---|---|
| Rektör | A | A | T | — (anonim dağılım: T) |
| Rektör Yrd. | A | A (portföy panoları) | T | — (T) |
| Dekan / Müdür | A | A | T | — (T) |
| Dekan / Müdür Yrd. | A | A (bütçe hariç) | — | — (T) |
| Bölüm Başkanı | A | A | — | — (T) |
| ABD Başkanı | A | A (bütçe hariç) | — | — (T) |
| Merkez Müdürü | A (merkez üyeleri) | T | — | — |
| Kalite Koord. | A | T (veri kalitesi: A) | T | — (T) |
| Araştırma Koord. | A | A (projeler ve bütçe) | — | — (T) |
| TTO | A (fikri mülkiyet, sanayi) | A (yayımlanmamış başvurular dahil) | — | — |
| Uluslararası Ofis | A (iş birliği) | T | — | — |
| Kütüphane | A (açık bilim, yayın) | A (tam metin ve lisans) | — | — |
| Veri Sorumlusu | A (veri kalitesi bağlamında) | A (veri kalitesi) | — | — |
| Sistem Yöneticisi | A | A | — (açılabilir, audit'li) | — |
| Araştırmacı | K | K | K | **K** (yalnız kendi konumu) |
| Ziyaretçi | P | — | — | — |

### 4.2 Pano × rol

Hücre: görünürlük düzeyi; parantez: kısıt. "Kendi" = kişinin kendi verisi.

| Pano | Rektör | R.Yrd | Dekan | D.Yrd | Böl.Bşk | ABD | Merkez | Kalite | Arş.K | TTO | Ulus. | Kütüp. | Veri S. | Sis.Y | Arş. | Ziy. |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| P01 Genel bakış | A | A | A | A | A | A | T | T | T | — | — | — | — | A | — | P |
| P02 Yayınlar | A | A | A | A | A | A | A | T | A | — | — | A | — | A | K | P |
| P03 Atıf ve etki | A | A | A | A | A | A | A | T | A | — | — | A | — | A | K | P |
| P04 Kalite (çeyreklik, indeks) | A | A | A | A | A | A | A | T | A | — | — | A | — | A | K | P |
| P05 Açık bilim | A | A | A | A | A | A | T | T | A | — | — | A | — | A | K | P |
| P06 İş birliği | A | A | A | A | A | A | A | T | A | T | A | — | — | A | K | P |
| P07 Kadro | A + S2:T | A + S2:T | A + S2:T | A | A | A | — | T + S2:T | — | — | — | — | — | A | — | P (yalnız toplam) |
| P08 Projeler ve fonlar | A | A | A | A (bütçe yok) | A | A (bütçe yok) | A | T | A | A (sanayi) | A (uluslararası) | — | — | A | K | P (bütçe yok) |
| P09 Fikri mülkiyet | A | A | A | A (tescilli) | A (tescilli) | A (tescilli) | T | T | T | A (tümü) | — | — | — | A | K | P (tescilli) |
| P10 Bilimsel faaliyetler | A | A | A | A | A | A | A | T | A | — | A (hareketlilik) | — | — | A | K | — |
| P11 Ödüller | A | A | A | A | A | A | A | T | A | — | — | — | — | A | K | P |
| P12 Ders yükü | A | A (eğitim portföyü) | A | A | A | A | — | T | — | — | — | — | — | A | K | — |
| P13 Tez danışmanlığı | A | A | A | A | A | A | — | T | T | — | — | — | — | A | K | P (sayılar) |
| P14 Sürdürülebilirlik (SDG) | A | A | A | A | A | A | A | T | A | — | — | — | — | A | K | P |
| P15 Birim karşılaştırma | A (tüm birimler) | A | §4.3 | §4.3 | §4.3 | — | — | T | T | — | — | — | — | A | — | — |
| P16 Resmî göstergeler | A | A (kalite portföyü) | T (kendi birimi) | — | — | — | — | A | T | — | — | — | — | A | — | — |
| P17 Veri kalitesi | A | A | A | A | A | A | A | A | A | — | — | A (yayın) | A | A | K | — |
| P18 Performans dağılımı | T | T | T | T | T | T | — | T | T | — | — | — | — | — | K (konum) | — |
| P19 Araştırmacı tablosu | A | A | A | A | A | A | A (üyeler) | — | A | — | — | — | — | A | — | — |
| P20 Hedef izleme | A (tanımla) | A | A (kendi hedefleri) | T | T | — | — | A | T | — | — | — | — | A | — | — |
| İstatistiklerim | — | — | — | — | — | — | — | — | — | — | — | — | — | — | K | — |

### 4.3 Kapsam dışı birimlerle karşılaştırma

| Soru | Kural (varsayılan, admin değiştirebilir) |
|---|---|
| Dekan diğer fakülteleri görür mü? | **S0 metrikleri** (yayın, atıf, çeyreklik, proje sayısı…) için **adlı birim karşılaştırması** görür. Bu veriler zaten public'tir. S1 (bütçe, ders yükü) ve kişi listeleri yalnız kendi kapsamında görünür. |
| Bölüm başkanı diğer bölümleri görür mü? | Aynı kural: kendi fakültesindeki ve kurumdaki diğer bölümlerin S0 metrikleri birim düzeyinde görünür. |
| Kurum ortalaması herkese görünür mü? | Evet. Her yönetici panosunda "kurum geneli" referans çizgisi bulunur (S0 ve S1 toplu değerler). |
| Başka birimden kişi listesi? | Hayır. Kişi bazlı satırlar yalnız kapsam içinde görünür. |

### 4.4 İşlem yetkileri

| İşlem | Rektör | R.Yrd | Dekan | Böl.Bşk | Kalite | Arş.K | Sis.Y |
|---|---|---|---|---|---|---|---|
| Toplu dışa aktarma (CSV/XLSX) | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Adlı dışa aktarma | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ |
| Rapor merkezi | ✓ | ✓ | kapsam | kapsam | ✓ | ✓ | ✓ |
| Dönem dondurma / kaldırma | — | — | — | — | ✓ | — | ✓ |
| Hedef tanımlama | kurum ve tüm birimler | portföy | kendi birimi ve alt birimleri | — | kurum | — | ✓ |
| Zamanlanmış rapor aboneliği | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Veri kalitesi hatırlatması gönderme | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Metrik etiket ve varsayılanlarını düzenleme | — | — | — | — | — | — | ✓ |

### 4.5 Hassas veri kuralları

- **S2** her zaman toplu gösterilir. Hücre n < 10 ise gizlenir. Tamamlayıcı grup koruması uygulanır (istatistik.md §2.12). Kişi bazında **hiçbir ekranda ve hiçbir dışa aktarımda** yer almaz.
- **S3** için yöneticiler yalnız anonim dağılım görür (histogram, medyan, çeyrekler). "En düşük performans gösteren 10 kişi" gibi bir liste **hiçbir rol için yoktur**.
- **Gizli işaretli kayıtlar** (araştırmacının public'te gizlediği): kurum içi sayımlara girer. Adlı listelerde kapsam yöneticilerine "gizli" etiketiyle görünür. Public'te görünmez.
- **Öğrenci adları** (tez danışmanlığı): yalnız danışman, bölüm başkanı ve enstitü müdürü görür. Diğer rollere yalnız sayılar gösterilir.
- **Yayımlanmamış patent başvuruları:** yalnız TTO, ilgili mucitler ve birim yöneticisi (başlık maskeli) görür.

---

## 5. Pano içerikleri

Her pano için standart filtreler:

- dönem: yıl aralığı veya akademik yıl
- birim: kapsam içinde ağaç seçici
- unvan ve kadro
- eser türü, indeks, atıf kaynağı, çeyreklik kaynağı
- sayım yöntemi (tam / kesirli)
- eser kümesi (E1 / E2 / E3)
- veri: canlı / dondurulmuş dönem

Her kartta ⓘ "Nasıl hesaplanır" açıklaması, veri tarihi, kaynak ve kapsama oranı bulunur. Her grafik ve tablo dışa aktarılabilir. Her sayıdan detay listesine inilir; detay listesi görünürlük düzeyine tabidir (T düzeyindeki kullanıcı detayda kişi adı yerine birim kırılımı görür).

Metrik kodları [istatistik.md §4](istatistik.md) ile aynıdır.

### 5.1 P01 · Genel bakış (role göre açılış ekranı)

Kullanıcı istatistik modülüne girdiğinde rolüne uygun açılış ekranını görür.

| Bölüm | Rektör / Rektör Yrd. | Dekan / Müdür | Bölüm Başkanı / ABD |
|---|---|---|---|
| Üst KPI şeridi (yıl, önceki yıla göre değişim, hedefe göre durum) | Yayın, WoS/Scopus indeksli yayın, Q1+Q2 oranı, atıf (seçili kaynak), yürütülen proje, dış kaynaklı proje bütçesi, tescilli patent, mezun doktora, akademik kadro, veri kalitesi skoru | Aynı set, fakülte için | Aynı set, bölüm için; bütçe yerine ders yükü ortalaması |
| Birimler | Fakülte ısı haritası: satır fakülte, sütun 6 ana gösterge, renk kurum ortalamasına göre | Bölümler tablosu + kurum ortalaması çizgisi | Anabilim dalları + kişi tablosu (P19 özeti) |
| Trend | 10 yıllık yayın ve atıf trendi (indeks kırılımlı) | Aynı, fakülte | Aynı, bölüm |
| Resmî göstergeler özeti | ÜİDR/KİDR seçili göstergeler, önceki yıl karşılaştırması (P16'ya bağlantı) | Fakültenin katkısı | — |
| Dikkat gerektirenler | Veri kalitesi düşük birimler; dondurulmamış dönem uyarısı; MAW senkron sorunları | Profil güncellemeyen kişi sayısı; bekleyen gelen kutuları; eksik ORCID | Aynı, adlı (S1) |
| Son olaylar | Yeni ödüller, büyük projeler, yüksek etkili yayınlar (son 30 gün) | Aynı, fakülte | Aynı, bölüm |

Merkez müdürü ve koordinatörler kendi konu panolarına göre özelleşmiş bir açılış ekranı görür.

### 5.2 P02 · Yayınlar

| Bileşen | İçerik |
|---|---|
| Kartlar | `pub.count`, `pub.count.indexed` (WoS Core / Scopus / TR Dizin / AAK), `pub.perStaff`, `pub.share.articles`, yılı bilinmeyen eser sayısı (veri kalitesi bağlantısı) |
| Grafikler | Yıllara ve türe göre yayın (yığılmış); dile göre dağılım; yazar pozisyonu (ilk, son, sorumlu yazar oranları); çok yazarlılık dağılımı; unvana göre yayın türü |
| Tablolar | Birime göre yayın (tam + kesirli sayım, kişi başı); en çok yayın yapılan mecralar (ISSN, çeyreklik); araştırma alanları (OECD FORD / WoS kategorisi / OpenAlex konu; kaynak etiketli); anahtar kelimeler (normalize) |
| Detay | Eser listesi (künye, CSL biçimi, indeks, çeyreklik, atıf); A düzeyinde yazar adlarıyla |

### 5.3 P03 · Atıf ve etki

| Bileşen | İçerik |
|---|---|
| Kartlar | `cit.toWorks` (kaynak seçici), `cit.receivedInYear`, `cit.perWork`, kurumsal h-index (kaynak başına), `cit.window3y`, FWCI medyanı ve FWCI > 1 oranı, en çok atıf alan %10 payı |
| Grafikler | Yıl içinde alınan atıf (WoS / OpenAlex); yayın yılı kohortuna göre atıf; kaynak karşılaştırması (yan yana, toplanmaz); unvana göre atıf |
| Tablolar | En çok atıf alan eserler; atıf alan eser oranı; birime göre atıf ve h-index |
| Uyarı metni | "Atıf sayıları kaynaklar arasında farklıdır ve toplanmaz. Öz-atıflar [düşülmüştür / düşülmemiştir]." |

### 5.4 P04 · Kalite (çeyreklik ve indeks)

| Bileşen | İçerik |
|---|---|
| Kartlar | Q1, Q2, Q3, Q4 sayıları; Q1+Q2 oranı (payda: dergi makaleleri); vekil yıl kullanım oranı; çeyrekliği olmayan indeksli makale |
| Grafikler | Yıllık çeyreklik trendi; indeks dağılımı (WoS edisyonları, Scopus, TR Dizin, AAK, PubMed); en iyi indeks dağılımı |
| Tablolar | Birime göre çeyreklik dağılımı; en çok yayın yapılan Q1 dergiler |
| Not | Çeyreklik kaynağı (SJR veya JCR) her başlıkta yazılır. DORA notu: "Dergi düzeyi göstergeler bireysel değerlendirmede tek ölçüt değildir." |

### 5.5 P05 · Açık bilim

Kartlar: açık erişim oranı ve türleri (gold, diamond, hybrid, bronze, green), tam metin yüklenmiş eser oranı, lisanslı (CC) tam metin oranı, ambargodaki dosyalar. Grafikler: yıllara göre açık erişim, birime göre açık erişim. Tablo: açık erişim için uygun ama tam metni olmayan eserler (kütüphane için iş listesi; A düzeyi).

### 5.6 P06 · İş birliği

Kartlar: uluslararası iş birliği oranı (OpenAlex, kapsama oranıyla), ulusal iş birliği oranı, kurum içi birimler arası ortak eser, sanayi ortak eser (kurum adı sözlüğüyle). Grafikler: ülke haritası; en çok ortak çalışılan kurumlar (ROR); birimler arası ortak yazarlık ağı. Tablolar: uluslararası ortak projeler, akademik hareketlilik (gelen ve giden).

### 5.7 P07 · Kadro

| Bileşen | İçerik | Sınıf |
|---|---|---|
| Kartlar | Akademik kadro (referans tarihinde), unvana göre dağılım, kadroya göre dağılım, doktoralı oranı, yurt dışında derece alan kişi oranı | S0 |
| Grafikler | Yıllara göre kadro değişimi; birime göre kadro; yabancı dil yeterliği (unvana göre) | S0 |
| Hassas | Cinsiyet dağılımı (unvan ve idari görev kırılımlı); yaş dağılımı ve unvana göre yaş ortalaması; yalnız toplu, n ≥ 10 | S2 |
| Kimlik kapsaması | ORCID / Scopus / WoS / Scholar / YÖKSİS kapsama oranı; eksik kişiler (A, S1) | S1 |
| Profil güncelliği | Son kullanıcı güncellemesine göre dağılım; uzun süredir güncellemeyenler (A, S1) | S1 |

### 5.8 P08 · Projeler ve fonlar

Kartlar:
- başlayan ve yürütülen proje
- tamamlanan, iptal edilen
- fon sınıfına göre (TÜBİTAK, AB/Horizon, BAP, sanayi, uluslararası diğer, ulusal diğer; AZ: Elm Fondu vb.)
- yürütücü rolündeki proje sayısı
- kişi başı proje

Bütçe (S1):
- para birimi başına toplam
- isteğe bağlı TRY karşılığı (kur kaynağıyla)
- yıllara pay edilmiş bütçe

Grafikler: yıllara göre proje (başlayan / yürütülen), fon sınıfı trendi, rol dağılımı. Tablolar: fon kuruluşları (ROR), proje listesi (başlık, yürütücü, ortaklar, süre, durum, bütçe yalnız S1 yetkisinde), ortaklı projeler.

### 5.9 P09 · Fikri mülkiyet

Kartlar: başvuru (yıl), tescil (yıl), türe göre (patent, faydalı model, endüstriyel tasarım, marka, eser), ofise göre (TÜRKPATENT, EPO, USPTO, WIPO-PCT, AzPatent). Yayımlanmamış başvurular yalnız TTO'ya ve birim yöneticisine (başlık maskeli) görünür. Tablolar: mucitlerle tescil listesi; lisanslama/ticarileştirme (TTO kaydıyla).

### 5.10 P10 · Bilimsel faaliyetler

Kartlar: toplam faaliyet, faaliyet grubu dağılımı (editörlük, hakemlik, kurul üyeliği, davetli konuşma, organizasyon, jüri, hareketlilik), kişi başı faaliyet. Grafikler: yıllara göre (olay ve süreli kuralı), ülke dağılımı. Tablolar: hakemlik yapılan dergiler, editörlük görevleri, düzenlenen uluslararası etkinlikler (ÜİDR B.7).

### 5.11 P11 · Ödüller ve başarılar

Kartlar: ödül sayısı (uluslararası / ulusal / kurum içi), veren kuruluş grubu (TÜBA, TÜBİTAK, YÖK, Cumhurbaşkanlığı, uluslararası; ÜİDR B.6), burslar (sayı; tutar S1), medya yansımaları. Tablo: ödül listesi.

### 5.12 P12 · Ders yükü (S1)

Kartlar: dönem başına kişi başı haftalık ders saati ortalaması (güz ve bahar ayrı), verilen ders sayısı, düzeye göre (ön lisans, lisans, YL, doktora). Grafikler: akademik yıllara göre trend, birime göre ortalama, unvana göre ortalama. Tablo: kişi bazında dönem yükü (bölüm başkanı ve dekan için; ders atama planlamasında kullanılır). **Ders yükü sıralama veya performans göstergesi olarak sunulmaz.**

### 5.13 P13 · Tez danışmanlığı ve lisansüstü

Kartlar: mezun edilen YL ve doktora (asıl danışman), eş danışmanlık, süren danışmanlık, öğretim üyesi başına öğrenci (KİDR 4.25–4.26), ortalama mezuniyet süresi. Grafikler: yıllara göre mezuniyet, dereceye göre, kurum içi / dışı öğrenci. Tablo: danışman bazında sayılar (öğrenci adları yalnız yetkili rollere).

### 5.14 P14 · Sürdürülebilirlik (SDG)

Kartlar: SDG etiketli eser oranı, SDG başına eser (OpenAlex eşikli; WoS ayrı), SDG etiketli proje ve faaliyet. Grafikler: 17 amaç dağılımı, yıllara göre ilk 5 SDG. Tablo: SDG başına eser ve proje listesi. Bu pano üniversite sıralama başvurularında (THE Impact) kullanılır.

### 5.15 P15 · Birim karşılaştırma

- Seçilen birimler için standart gösterge seti: tam ve kesirli sayım, kişi başı değerler; payda o yılın kadrosudur.
- Görünümler: tablo, radar ve sıralı çubuk.
- Birim × faaliyet türü pivot matrisi.
- Görünürlük §4.3'e göre: kapsam dışı birimler için yalnız S0 metrikleri.

### 5.16 P16 · Resmî göstergeler

- ÜİDR (B ve C göstergeleri) ve YÖKAK KİDR Ek-4 göstergeleri ([mevzuat.md](mevzuat.md) §1), yıl sürümlü şablonla.
- Her gösterge için: değer, önceki yıl, kaynak (Ultra hesabı / elle giriş / harici), kapsama oranı, doğrulama durumu.
- **Elle giriş formu:** Ultra'nın hesaplayamadığı göstergeler (bütçe payları, TGB, burslar) için yetkili kullanıcı değer ve dayanak girer.
- Dondurulmuş dönemden rapor üretimi (R-RSM-01, R-RSM-04).

### 5.17 P17 · Veri kalitesi

Kartlar:
- veri kalitesi skoru (ağırlıklı bileşik; ağırlıklar admin ayarı)
- kimlik kapsaması
- yılı bilinmeyen kayıtlar
- bekleyen gelen kutusu
- kopya şüphesi
- eşleşmemiş adres (E2)
- kaynakta kaldırılan eserler
- düzeltme kayması (MAW'ın farklı söylediği admin düzeltmeleri)
- uzun süredir güncellenmeyen profiller

Tablo: kişi ve birim bazında sorun listesi. Her satırdan düzeltme ekranına gidilir. Ayrıca "hatırlatma gönder" işlemi vardır (şablonlu e-posta, toplu).

### 5.18 P18 · Performans dağılımı (anonim)

- Seçili göstergede (yayın, Q1+Q2, atıf, h-index, proje, mezun öğrenci) birim ve unvan grubu için histogram, medyan ve çeyrekler.
- Kişi adı yoktur, n < 10 ise gizlenir.
- Yöneticilere "dağılımın şekli" gösterilir, kişinin konumu gösterilmez.
- Araştırmacı aynı ekranda kendi konumunu görür (§5.20).

### 5.19 P19 · Araştırmacı tablosu (adlı)

Kapsam içindeki her akademik personel için bir satır:
- ad, unvan, birim
- yayın (dönem), indeksli yayın, Q1+Q2
- atıf ve h-index (seçili kaynak; ayrıca kaynak profil değeri)
- proje (yürütücü / araştırmacı), danışmanlık, faaliyet sayısı
- kimlik kapsaması, son güncelleme

Kurallar:
- Sıralanabilir ve filtrelenebilir; tam dışa aktarma yapılır (satır sınırı yoktur).
- Yüzdelik ve konum kategorisi **gösterilmez** (S3).

### 5.20 İstatistiklerim (araştırmacı)

- Kendi kaynak profil kartları (WoS, Scopus, Scholar, OpenAlex, TR Dizin): h-index, atıf, eser, i10, veri tarihi.
- Eser kümesi E3 üzerinden: yayın trendi, tür dağılımı, mecralar, yazar pozisyonu, açık erişim, FWCI, iş birliği, SDG.
- Atıf: alınan atıf ve yayın yılına göre atıf (ayrı sekmeler); metrik geçmişi.
- **Akranlara göre konumum (S3, yalnız kendisi):** bölüm, fakülte ve kurum akran grubunda medyan tabanlı konum kategorisi ve yüzdelik. n < 10 ise gösterilmez.
- Kendi veri kalitesi: eksik kimlikler, bekleyen gelen kutusu, eksik alanlar; düzeltme bağlantılarıyla.
- RDL Newton skoru, alt skorlar, veri kalitesi ve eksik veri uyarıları: yalnız kendisi.

### 5.21 Public istatistik (ziyaretçi)

- **Ana sayfa:** akademik kadro, yayın, proje, birim, SDG eser sayıları; yayın trendi; çeyreklik dağılımı; araştırma alanları.
- **Birim sayfası:** birimin S0 özeti.
- **Araştırmacı profili:** kişinin public kayıtlarından metrikler ve kaynak profil kartları (kurumun açtığı metrikler).
- Yalnız public ve onaylı kayıtlar kullanılır. S1, S2, S3 asla gösterilmez. Veri tarihi yazılır.

### 5.22 P20 · Hedef izleme

- Yetkili kullanıcı birim ve yıl için gösterge hedefi tanımlar (ör. stratejik plan: "2027'de Q1+Q2 oranı %45").
- Panolarda hedef çizgisi, gerçekleşme yüzdesi ve gidişat tahmini (doğrusal) gösterilir.
- Hedefler ve değişiklikleri audit'lidir.

---

## 6. Bildirimler ve periyodik özetler

| Kime | Ne | Sıklık (varsayılan) |
|---|---|---|
| Rektör, Rektör Yrd. | Kurum özet bülteni: KPI değişimleri, öne çıkan çıktılar, veri kalitesi | Aylık |
| Dekan / Müdür | Birim özet bülteni + dikkat gerektirenler | Aylık |
| Bölüm Başkanı | Bölüm özeti + profilini güncellemeyenler, bekleyen gelen kutuları | Aylık |
| Kalite Koord. | Dönem sonu yaklaşırken veri kalitesi kontrol listesi | Dönem sonundan 60 / 30 / 7 gün önce |
| Araştırmacı | Yeni eserler, gelen kutusu hatırlatması, metrik değişimi | Olay bazlı + aylık özet |

Kullanıcı bildirim tercihlerini kendi değiştirebilir. Bültenler kişinin dilinde gönderilir ve aynı görünürlük kurallarına tabidir.

---

## 7. Teknik uygulama

- **İzin atomları:**
  - `stats.dashboard.<P..>.view`
  - `stats.level.named`
  - `stats.class.S1`, `stats.class.S2`
  - `stats.self.position`
  - `stats.compare.outOfScope.S0`
  - `stats.export`, `stats.export.named`
  - `stats.period.freeze`, `stats.targets.manage`
  - `stats.dq.remind`
  - `reports.<kod>.run`

  Roller bu atomların setleridir. Varsayılan setler bu belgedeki matristen üretilir; admin düzenler.
- **Zorlama sorgu motorunda yapılır** (istatistik.md §3.3):
  - Oturumdaki etkin yetki (rol × kapsam × sınıf), her sorguya filtre ve projeksiyon kuralı olarak eklenir.
  - Yetkisiz sınıftaki kolonlar sonuçtan çıkarılır; adlı satırlar birim kırılımına indirgenir.
  - İstemci bunu aşamaz.
- **Audit:** adlı görüntüleme, S1/S2 erişimi ve tüm dışa aktarımlar kaydedilir (kim, hangi pano, hangi filtre, kaç satır).
- **Performans:** etkin yetki oturum başında hesaplanır ve önbelleklenir. Görev değişikliği olayında (`AffiliationChanged`, `AdminRoleChanged`) önbellek geçersiz kılınır.

---

## 8. Kabul testleri

- [ ] §4.1 ve §4.2 matrisinden **otomatik yetki testleri** üretilir: her rol × pano × veri sınıfı için "görür / görmez / toplu görür" doğrulanır. Matris değişirse testler de değişir.
- [ ] Kapsam izolasyonu: dekan A, fakülte B'nin kişi listesini, S1 verisini ve detay satırlarını hiçbir uçtan alamaz. Yalnız S0 birim karşılaştırmasını görür.
- [ ] S2 hiçbir yanıtta kişi bazında bulunmaz (API yanıt şeması taraması + uçtan uca test).
- [ ] S3: yöneticinin hiçbir yanıtında başka bir kişinin yüzdeliği veya konum kategorisi bulunmaz.
- [ ] Görev bitişinin ertesi günü yetki düşer (zaman simülasyonlu test).
- [ ] Vekâlet ve elle verilen süreli yetkiler süre sonunda düşer.
- [ ] Dışa aktarılan dosyada filigran ve audit kaydı var.
- [ ] Public uçlar yalnız public + onaylı kayıtları sayar.

---

## 9. Kararlar

K20–K26 kullanıcı tarafından **2026-11-05** tarihinde onaylandı.

| # | Karar | Durum |
|---|---|---|
| K20 | Yönetici yetkisi idari görev kayıtlarından otomatik türetilsin, görev bitince düşsün | ✅ Evet (vekâlet ve elle süreli yetki ile) |
| K21 | Yöneticiler kapsam dışı birimleri karşılaştırabilsin mi? | ✅ Yalnız S0 metrikleri, birim düzeyinde; kişi listesi ve S1 yok |
| K22 | Cinsiyet ve yaş istatistikleri kimde? | ✅ Rektör, rektör yardımcısı, dekan/müdür, kalite koordinatörü; yalnız toplu, n ≥ 10 |
| K23 | Bireysel performans konumu kimde? | ✅ Yalnız kişinin kendisinde; yöneticiler anonim dağılım görür |
| K24 | Sistem yöneticisi S2/S3 görsün mü? | ✅ Varsayılan hayır; gerekirse süreli ve audit'li açılır |
| K25 | Konu kapsamlı roller (kalite, araştırma, TTO, uluslararası, kütüphane, veri sorumlusu) | ✅ Eklensin |
| K26 | Hedef izleme ve periyodik bültenler | ✅ Eklensin |
| K27 | RDL Newton ve performans karşılaştırması | ✅ İkisi de kalır (2026-11-05). Bireysel skor ve konum S3: yalnız kişinin kendisi görür; yöneticiler anonim dağılım görür. |
