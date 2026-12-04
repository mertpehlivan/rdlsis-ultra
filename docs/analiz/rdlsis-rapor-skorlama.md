# rdl-sis Raporlar, Skorlama ve Performans: Envanter ve Hata Kaydı

> ⚠️ **2026-11-05 kararı (PLAN K19):** teşvik, doçentlik ve atama-yükseltme puanlaması Ultra'da kapsam dışıdır. §1'deki R12–R13 ve §2 yalnız tarihsel kayıttır.

> Kaynak: rdl-sis kod incelemesi (2026-11-05). Amaç iki yönlü: Ultra'da **eksiksiz özellik eşdeğerliği** sağlamak ve **sayısal hataları tekrarlamamak**.
> Mevzuat doğrulaması: `docs/spec/mevzuat.md`.

## 0. Kök neden

rdl-sis raporları üç farklı yayın kaynağını karıştırıyor (ES `publication_stats`, onaylı `StagedPublication`, `FormEntry pub_*`). Ayrıca iki farklı kapsam mekanizması kullanıyor: birim ağacı ve profildeki serbest metin fakülte/bölüm string'i. Bu yüzden aynı gösterge farklı raporlarda farklı sayı veriyor.

**Ultra kuralı:** tek olgu katmanı (§ istatistik spesifikasyonu), tek kapsam mekanizması (birim ağacı ID'si), tek metrik sözlüğü.

## 1. Rapor kataloğu (eşdeğerlik listesi)

| Kod | Rapor | Parametreler | İçerik | rdl-sis hataları |
|---|---|---|---|---|
| R1 | Birim faaliyet raporu (PDF) | fakülte, bölüm, yıl aralığı, dil | Kartlar (araştırmacı, onaylı yayın, toplam atıf); unvan dağılımı + cinsiyet + yaş ortalaması; yayın türü dağılımı | Kartlar bölüm ve yıl filtresini yok sayıyor; onaylı yayın sorgusunda fakülte filtresi yok (BUG-063); atıf = WoS + Scopus **toplamı** (çift sayım) |
| R2 | Araştırmacı kimlik raporu (XLSX/PDF + JSON kapsama) | fakülte, bölüm | Kişi başına ORCID, Scopus, WoS, Scholar, YÖKSİS; kapsama oranı | Kapsam string ile belirleniyor |
| R3 | Bilgi güncelleme denetimi (XLSX) | gün (varsayılan 180) | `lastUserEditedAt` eski olanlar | İyi tasarım (senkron güncellemesi sayılmıyor), korunacak |
| R6 | SKA/SDG raporu (XLSX/PDF) | yıl, fakülte, bölüm | SDG başına yayın sayısı, etiketleme kapsaması | Birim filtresi alt birimleri kapsamıyor (dekan kapsamında hiçbir şey çıkmıyor); 10.000 kayıt sınırı; tez gibi yayın dışı türler de dahil |
| R7 | Faaliyet sayıları (XLSX) | fakülte | Birim başına araştırmacı, yayın, atıf, ortalama h | Yayın sayısına onaysız/reddedilmiş kayıtlar da giriyor; atıf yalnız WoS; h yalnız WoS; en fazla 100 birim |
| R8 | Araştırma projeleri ve fon (XLSX) | fakülte, bölüm, yıl | Özet, sınıf (TÜBİTAK/Uluslararası/BAP/Ulusal), fon kuruluşu, detay | Ortak proje kişi sayısı kadar sayılıyor, bütçe de katlanıyor (BUG-064); sınıflandırma alt-string ile yapılıyor ("cost" yanlış eşleşiyor); para parse hatası ("1.500.000" kayboluyor, "1,500,000" = 1) |
| R9 | Fikri mülkiyet (XLSX) | fakülte, bölüm, yıl | Patent, faydalı model, endüstriyel tasarım, marka, eser; başvuru ve tescil; ulusal/uluslararası | Ülke boşsa "ulusal" sayılıyor; "Türkmenistan" Türkiye sanılıyor |
| R10 | Araştırma performansı (PDF/XLSX) | fakülte, bölüm, yıl | Özet, tür, yıllık trend, çeyreklik, indeks, atıf kaynakları | Q1+Q2 paydasına "sınıflanmamış" giriyor; çok yazarlılık oranı hiçbir filtreye uymuyor; birçok bölüm yıl ve bölüm filtresini yok sayıyor |
| R11 | YÖK izleme göstergeleri (XLSX) | fakülte, bölüm, yıl | B.1, B.2.1, B.2.2, B.3, B.4, B.5.x, B.7, B.9, B.10, B.11, C.5, C.7 | Pay yıl filtreli, payda tüm yıllar; gösterge kodları ÜİDR şablonuyla uyuşmuyor; ortak yayın, yazar sayısı kadar sayılıyor |
| R12 | Bireysel akademik faaliyet (teşvik/doçentlik; JSON/PDF/XLSX) | kişi, yıl, çerçeve | Grup puanları, tavanlar, kalemler, eşik, uyarılar | §2'deki skorlama hataları |
| R13 | Birim akademik faaliyet (XLSX) | çerçeve, yıl, fakülte, bölüm, CNCI, FWCI | Kişi başına toplam puan + eşik; birim özeti | Hatalar sessizce atlanıyor; FWCI 200 kayıtla kesiliyor ve çift sayıyor |

Rapor merkezi grupları (Yönetici Kılavuzu §11): Araştırmacı · Birim · Araştırma & Çıktı · Akademik Faaliyet. Ultra bu grupları korur.

## 2. Skorlama motoru

**Kural modeli (Ultra'da korunacak ve genişletilecek):**

- `thresholds`: toplam tavan, asgari eşik, post-doc asgarisi, öz-atıf oranı
- `caps`: grup tavanları
- `coefficients`:
  - `k` (yazar sayısı), `r` (rol), `p` (çeyreklik/indeks)
  - Bilinmeyen anahtarda rdl-sis sessizce 0.5 veya 1.0 kullanıyor. **Ultra'da bilinmeyen anahtar hata verir.**
- `areaCodes`: A1–A4 temel alan grupları
- `activities[]`: kod, grup, formül türü (`FLAT`, `PER_MONTH`, `PER_CITATION`, `MULTIPLIER_BASE`), taban (alan bazlı), `maxCount`, `eligibility`. rdl-sis `eligibility` alanını **yok sayıyor**.
- Sürüm durumu: taslak / aktif / arşiv. Çerçeve ve yıl başına tek aktif şema.

**rdl-sis hataları (Ultra'da çözülecek):**

1. **Teşvik formülü.** rdl-sis tablo değerini ham puan olarak alıp tavana kırpıyor. Proje dokümanına göre doğru yöntem "oranlar toplamı × tür tavanı". Örnek: tek yazarlı A1 Q1 SCI makale rdl-sis'te 60 → 30 (tam tavan) çıkıyor; oran yöntemiyle 0.60 × 30 = 18 olmalı. **Resmî EK tablosuyla doğrulanacak** (`spec/mevzuat.md`).
2. **Atıf.** rdl-sis her yıl ömür boyu kümülatif atıfı kullanıyor, Scholar dahil kaynakların en büyüğünü alıyor, öz-atıfları düşmüyor ve atıf yapan değil atıf alan yayının indeksine göre sınıflıyor. Sonuç: atıfı olan herkes tavana ulaşıyor.
3. **Yayın.** Yılı boş yayınlar her yıla sayılıyor. Derleme, kitap, editörlük, ödül ve sergi faaliyetleri mapper'da **hiç üretilmiyor**.
4. **Doçentlik.**
   - Yazar payı yok (2 yazar: 0.8 / 0.5; 3+ yazar: başlıca ½, kalanı eşit).
   - Başlıca yazar ve alan bazlı asgariler yok.
   - M3, M6, M9, M12 ve M13 maddeleri eksik; kitap faaliyetleri yok.
   - Patent puanı mucit sayısına bölünmüyor.
   - Başlıca yazar soyadı alt-string eşleşmesiyle belirleniyor.
5. **Atama-yükseltme.** Çerçeve tanımlı ama tohum veri yok.
6. **Altyapı.** Önbellek replikaya özel (BUG-067). Elle eklenen yayın kopyaları puanı şişiriyor (BUG-042). Alan kodu çözümü HashMap sırasına bağlı, yani rastgele.

## 3. RDL Newton skoru

Formül: `S = 0.25·Eğitim + 0.35·Yayın + 0.20·Proje + 0.10·Buluş + 0.10·İtibar`. Normalizasyon lineer veya logaritmik, eşik T ile.

Alt skor tanımları rdl-sis'te belgelendi. Ultra'da metrik sözlüğüne birebir taşınır; ağırlıklar ve eşikler admin tarafından düzenlenebilir.

Hatalar:
- Ağırlıklar yeniden normalize edilmiyor.
- "Yüksek Lisans" içinde "lisans" geçtiği için lisans tezi olarak da sayılıyor.
- "international" içinde "national" geçtiği için uluslararası ödül 30 puan alıyor.
- Atıflar WoS + Scopus + Scholar **toplanıyor**.
- Bütçe toplamında para birimleri karışıyor; "1.500.000" 0 oluyor.
- `EDUCATION_CATEGORIES` gerçek kategori adlarıyla eşleşmiyor.
- Veri kalitesi en fazla %85 olabiliyor.
- `canRecalculate` her zaman true; isteğe bağlı hesaplama kalıcı yazılmıyor; toplu hesaplama boş `rawMetrics` yazıyor.
- Uç noktalarda yetki kontrolü yok.

**Ultra kuralı:**
- Sınıflandırma alt-string ile değil, referans kodlarıyla yapılır.
- Her hesaplama girdileriyle birlikte saklanır (tekrar üretilebilirlik).
- Ağırlıklar toplamı 1 değilse yayınlama engellenir.

## 4. Bireysel performans karşılaştırması (benchmark)

- **Popülasyon:** aktif akademik personel.
- **Akran grupları:** bölüm, fakülte, üniversite.
- **Unvan filtresi:** Arş. Gör. yalnız Arş. Gör. ile; diğerleri Arş. Gör. hariç karşılaştırılır.
- **Pencere:** son 5 yıl veya tüm zamanlar.
- **İstatistik:**
  - Doğrusal enterpolasyonlu çeyrekler; orta-sıra (mid-rank) yüzdelik.
  - n < 5 ise gizleme; histogram P90'da kesilir, küçük kovalar birleştirilir.
  - **Ultra'da korunacak.** n = 5'te kimlik çıkarım riski var (BUG-055); Ultra'da varsayılan eşik 10 ve kova asgarisi 5 olacak.
- **Metrikler:** yayın, Q1+Q2, FWCI, atıf, h-index, proje, YL mezun, doktora mezun, ders yükü.

Hatalar:
- Atıf ve h-index pencereye uymuyor (kümülatif) ve kaynakların en büyüğü alınıyor.
- Ders yükünde güz + bahar haftalık saatleri **toplanıyor**; değer yaklaşık iki katı çıkıyor.
- Unvan normalizasyonunda "Asst. Prof." → PROF, "Araş. Gör." → OTHER oluyor.
- Yayın kaynağı plandan farklı olarak FormEntry.

**Ultra kuralı:** unvan, kodlu referans listesinden gelir; metin normalizasyonu yapılmaz.

## 5. Metrik anlık görüntüleri ve yıllık atıf

- `ResearcherMetricSnapshot`: kaynak başına, yalnız değiştiğinde yazılıyor. Ultra'da bunun karşılığı `metric_observation`.
- `YearlyStatsSanitizer`: yalnız OpenAlex serisini temizliyor.
  - Kariyer başlangıcı L = min(doğrulanmış ilk yayın, Scholar ilk atıf), yoksa WoS.
  - L − 2'den önceki, gelecekteki ve geçersiz yıllar atılıyor; tüm satırlar silinecekse koruma devreye giriyor.
  - "Works" modunda seri, atıf yapan yıla göre yayın bazından kuruluyor.
  - **Ultra'da kural seti olarak korunacak.** Ancak gelecek yıl temizliği Scholar ve WoS serilerine de uygulanacak (doküman böyle istiyor, kod yapmıyordu).

## 6. Kullanıcı kılavuzlarından özellik beklentileri

- **İstatistik paneli sekmeleri:** Genel, Kategori, Kalite, Yayınlar, Atıflar, Yazarlar, Projeler, Aktivite, Ders Yükü, Başarılar, Fikri Haklar, Sürdürülebilirlik, Tez Danışmanlığı. Filtreler: yıl aralığı, fakülte, bölüm. Kaynak seçici: WoS / Scopus / Scholar / RDL.
- **Araştırmacı paneli kartları:** toplam yayın, toplam atıf, h-index, aktif proje. Ayrıca "İstatistiklerim" ve RDL Newton (veri kalitesi ve eksik veri uyarıları).
- **Puanlama şeması düzenleyici:** eşikler, tür tavanları, katsayılar, JSON modu, "yılı kopyala". Değişiklik o yılın raporlarına anında yansır.
- **Ultra ekleri:**
  - Şema değişikliği, **dondurulmuş dönem** raporlarını etkilemez.
  - Yeni şema yayınlanmadan önce "eski ve yeni puan farkı" önizlemesi gösterilir.
