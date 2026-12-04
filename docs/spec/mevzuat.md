# Mevzuat: Resmî Rapor Göstergeleri ve Unvan Kesişimi

> Sürüm 0.2 · 2026-11-05 · Web araştırmasıyla derlendi.
>
> **Kapsam (PLAN K19):** Akademik teşvik, doçentlik, atama-yükseltme ve AAK unvan kriterlerine dayalı puan hesaplamaları Ultra'da **yoktur**. Bu dosya yalnız (1) resmî rapor göstergelerini ve (2) unvan ve görev sistemleri arasındaki kesişimi tanımlar.
>
> ⚠️ **Erişim kısıtı.** yok.gov.tr ve veriyonetim.yok.gov.tr bu ortamdan erişilemedi. Gösterge kodları, gösterge kitabının üniversitelerde yayımlanan kopyalarından alındı. Resmî rapor şablonları **yıl sürümlü veri** olarak tutulur; her yıl resmî kaynaktan güncellenir.

## 1. YÖK ÜİDR ve YÖKAK KİDR göstergeleri

### 1.1 ÜİDR

- 2025 raporu 19/12/2025'te yayımlandı: 201 üniversite, 67 gösterge, 5 alan (A Eğitim-Öğretim, B Ar-Ge/Proje/Yayın, C Uluslararasılaşma, D Sürdürülebilirlik, E Topluma Hizmet).
- **DOĞRULANACAK:** yalnız 2023 kod kitabı (2022 verisi) doğrulanabildi. 2025 setinde "ilk %10'luk dergilerdeki yayın" göstergesi var; kodlar yeniden numaralanmış olabilir. Rapor şablonu **yıl sürümlü veri** olarak tutulur.
- **Sayım kuralı:** aynı üniversiteden ortak yazarlar tek yayın sayılır; iş birliği yapan her üniversite yayını ayrı sayar. → Ultra tam sayım + kurum düzeyinde tekil sayımla uyumludur.

**B göstergeleri (2023 kod kitabı)**

| Kod | Gösterge | Ultra karşılığı / not |
|---|---|---|
| B.1 | Öğretim elemanı başına ulusal hakemli (TR Dizin) yayın; makale + derleme | `idx.trdizin.count / staff.academic` |
| B.2.1 | WoS indeksli yayın (SCI/SCIE/SSCI/AHCI + ESCI; makale, derleme, kitap bölümü), öğretim elemanı başına | E2 kümesi |
| B.2.2 | Ulusal iş birliği oranı | InCites; MAW'da yok → kurum içi hesap (yerli kurum adresi), kapsama oranıyla |
| B.3.1 | En çok atıf alan %10'daki yayınlar (5 yıllık pencere) | InCites; OpenAlex yüzdelik vekil olarak, etiketli |
| B.3.2 | Atıf almış indeksli yayın oranı (5 yıl, öz-atıf hariç) | Öz-atıf hariç veri yok → etiketli yaklaşık değer |
| B.3.3 | Ulusal veritabanlarındaki atıflar | YÖKSİS / TR Dizin |
| B.4 | Açık erişim oranı | `oa.share` |
| B.5.1–3 | Patent, faydalı model ve tasarım başvuru ve tescilleri | `ip.*` |
| B.6 | Bilim, teşvik ve sanat ödülleri (Cumhurbaşkanlığı, YÖK, TÜBİTAK, TÜBA, TÜSEB) | `award.*` (ödül veren kuruluş kodu) |
| B.7 | Düzenlenen uluslararası sempozyum ve sergiler | `act.*` |
| B.8 / B.9 | YÖK bursiyerleri / TÜBİTAK BİDEB bursları | ✚ yeni kayıt tipi gerekir |
| B.10 | TÜBİTAK projeleri (ARDEB 1001/1002/1003/1004/1005/1007/1071/3001/3005/3501, COST, ikili, ERA-NET; BİDEB 2236) | `prj.byFunderClass` (program kodları referans listesinde) |
| B.11 | Diğer ulusal/uluslararası Ar-Ge projeleri (≥ 9 ay, BAP hariç, B.10 ile çift sayım yok) | |
| B.14–B.17 | Bütçe, sanayi, TGB, doktora sonrası | Kısmen kurum verisi; elle giriş formu |

**C göstergeleri:** C.5 uluslararası fonlu projeler; C.6 yabancı kurumlarla ortak projeler; C.7 uluslararası iş birliği oranı (OpenAlex, etiketli).

### 1.2 YÖKAK KİDR

- Kılavuz v3.2.1 (24/01/2025): https://www.yokak.gov.tr/documents/national-doc/KIDR_Haz%C4%B1rlama_K%C4%B1lavuzu_3.2.1_yeni.pdf
- **Ek-4 Ar-Ge göstergeleri (4.1–4.26), Ultra karşılıkları:**

| Gösterge | Ultra karşılığı |
|---|---|
| 4.1 / 4.2 | SCI/SSCI/AHCI makale + derleme / öğretim üyesi başına |
| 4.3 / 4.4 | 3 yıllık ortalama atıf (WoS) / öğretim üyesi başına |
| 4.5 / 4.6 | Q1 yayın sayısı / oranı |
| 4.7 / 4.8 | Scopus toplam / öğretim üyesi başına |
| 4.9 | FWCI ("Alan Ağırlıklı Atıf Endeksi"; MAW OpenAlex FWCI'si vekil, etiketli) |
| 4.10 / 4.11 | Uluslararası iş birliği |
| 4.12 / 4.13 | Üniversite–sanayi ortak yayın (✚ sanayi adresi eşleşmesi gerekir) |
| 4.14 / 4.15 | İlk %10 atıf alan yayınlar |
| 4.16 / 4.17 | İlk %10 dergilerdeki yayınlar (SJR / CiteScore yüzdelik) |
| 4.18–4.20 | Tamamlanan dış kaynaklı projeler / öğretim üyesi başına / bütçesi (BAP hariç) |
| 4.21 | Sonuçlanan patent, faydalı model ve tasarımlar |
| 4.22 | Aktif teknoloji şirketleri (✚ kayıt tipi) |
| 4.23 / 4.24 | TÜBA/TÜBİTAK ödüllü öğretim üyeleri / uluslararası ödüller |
| 4.25 / 4.26 | Öğretim üyesi başına tezli YL ve doktora öğrencisi (danışmanlık verisinden) |

- CNCI iki şablonda da adıyla geçmiyor. FWCI KİDR'de var.
- → **Yeni rapor:** `R-RSM-04 YÖKAK KİDR Ek-4`.

## 2. Unvan ve görev kesişimi (crosswalk; eşitlik değildir)

| TR kadro | EN | AZ vəzifə (görev) | AZ elmi ad / dərəcə |
|---|---|---|---|
| Profesör | Professor | professor | "professor" elmi adı (AAK) |
| Doçent | Associate Professor | dosent | "dosent" elmi adı (AAK) |
| Dr. Öğretim Üyesi | Assistant Professor | baş müəllim (**en yakın karşılık; tam eşdeğer değil**) | — |
| Öğretim Görevlisi | Lecturer | müəllim | — |
| Araştırma Görevlisi | Research Assistant | assistent | — |

- AZ'de "professor" ve "dosent" hem AAK unvanı hem kadro görevidir. Ultra modeli bu yüzden unvanı ve görevi ayrı tutar (PLAN §6).
- AZ dereceleri: fəlsəfə doktoru (PhD), elmlər doktoru (DSc).
- AZ araştırma enstitüsü görevleri: baş / aparıcı / böyük elmi işçi, elmi işçi.

## 3. Azerbaycan referans listeleri

- AAK'nin kabul ettiği uluslararası indeks sistemleri: https://aak.gov.az/documents/34
- Alan bazında AAK'nin tavsiye ettiği ulusal dergiler: https://aak.gov.az/documents/35

Bu iki liste Ultra'da **referans listesi** olarak tutulur (AZ indeks kapsamı göstergesi `idx.aak.count` için) ve admin tarafından yönetilir. Sayfalar JS ile render edildiği için içerikleri bu çalışmada alınamadı.

Bakanlığın resmî bir üniversite araştırma derecelendirme metodolojisi bulunamadı. `R-RSM-03` AZ raporu pilot kurumla birlikte tanımlanacak.

## 4. Açık doğrulama işleri (F0 teslimatı)

| # | İş | Kaynak |
|---|---|---|
| D1 | ÜİDR 2025 gösterge kitabını al; R-RSM-01 gösterge kodlarını güncelle | veriyonetim.yok.gov.tr |
| D2 | YÖKAK KİDR Ek-4 göstergelerini güncel kılavuzla karşılaştır (R-RSM-04) | yokak.gov.tr |
| D3 | AAK indeks sistemleri ve ulusal dergi listesi → referans listeleri | aak.gov.az |
| D4 | AZ unvan ve görev listesini bakanlık düzenlemesiyle doğrula (§2) | e-qanun.az |
