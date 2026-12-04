# rdl-sis → RDL Ultra Özellik Eşdeğerlik Listesi

> Sürüm 0.1 · 2026-11-05
> Kaynak: rdl-sis frontend rota haritası, admin ekranları, 62 controller / 374 endpoint, kullanıcı kılavuzları ve bağımsız inceleme.
> **Kural:** Her satır ya "Ultra'da karşılanır" (faz ve modül belirtilir) ya da "bilinçli olarak bırakılır" (gerekçeyle) durumundadır. Belirsiz satır kalmaz. Faz kabulünde ilgili satırlar "tamam" olarak işaretlenir.
>
> Durum: ☐ planlandı · ☑ tamam · ✖ bilinçli olarak bırakıldı

## 1. Public portal

| rdl-sis | Ultra | Faz | Durum |
|---|---|---|---|
| Ana sayfa: hero, grafikler, öne çıkan Newton araştırmacıları (K27 ile kaldırıldı; yerine admin seçimli öne çıkan araştırmacılar), SDG, son tezler | CMS blokları + public istatistik (§4.17) + tez arşivi | F5 | ☐ |
| Hakkında: ekip, SSS | CMS sayfaları, admin düzenler | F5 | ☐ |
| İletişim rehberi + iletişim formu | CMS + A15 | F5 | ☐ |
| Araştırmacı dizini + arama | SSR liste, fold'lu arama | F5 | ☐ |
| Araştırmacı profili (`/researcher/[slug]`), JSON-LD Person | `/arastirmaci/[slug]`, ProfilePage + Person, 301 | F5 | ☐ |
| Yayın tarayıcı (facet'li) | SSR liste + **eser detay sayfası** (rdl-sis'te yoktu) | F5 | ☐ |
| Projeler listesi | SSR liste + **proje detay sayfası** | F5 | ☐ |
| Birimler ağacı (bozuk `/unit/{id}` linkleri) | Birim sayfaları (slug), birim istatistik özeti | F5 | ☐ |
| Tezler (harici sistem proxy'si) | A13 tez connector'ı + `/tezler` | F5 | ☐ |
| Global arama | Birleşik arama (eser, kişi, proje, birim) | F3/F5 | ☐ |
| Anonim destek talebi + token'lı takip | A15 | F5/F8 | ☐ |
| Public ortak yazar ağı (`PublicCoAuthorNetworkController`) | Profil sayfasında ağ görselleştirme (lazy) | F5 | ☐ |
| Public istatistik uçları | `publicsite` + metrik motoru (yalnız public kayıtlar) | F6b | ☐ |
| Uluslararası iş birliği uç noktası (**mock veri**) | Gerçek veri (OpenAlex etiketli) | F6b | ☐ |
| `sitemap.ts`, `robots.ts` | Sitemap index, robots, OAI-PMH | F5 | ☐ |
| `/public/capabilities` | `platform` capabilities sözleşmesi (OpenAPI'de) | F1 | ☐ |
| `/deployment/**` (public) | Sağlık ve sürüm uç noktası (kimliksiz yalnız asgari bilgi) | F0 | ☐ |

## 2. Kimlik doğrulama ve kurulum

| rdl-sis | Ultra | Faz | Durum |
|---|---|---|---|
| Giriş, şifremi unuttum, sıfırlama | Oturum + MFA + sıfırlama | F0 | ☐ |
| `/settings` (404 veriyordu) | Hesap ayarları: parola, MFA, dil, bildirim tercihleri | F1 | ☐ |
| Kurulum sihirbazı (açık uçlar) | A1, tek seferlik token | F1 | ☐ |
| Davet e-postası + parola belirleme | Toplu ve tekli davet | F1 | ☐ |

## 3. Araştırmacı paneli

| rdl-sis | Ultra | Faz | Durum |
|---|---|---|---|
| Panel ana sayfası (kartlar) | Kaynak etiketli kartlar | F3 | ☐ |
| Profil: genel, biyografi, kimlikler | Profil + ORCID OAuth | F1/F3 | ☐ |
| ~90 CV kategorisi (`category/[category]`) | Kayıt tipleri + form motoru | F2/F3 | ☐ |
| Yayınlarım gelen kutusu (doğrulanmış / bekleyen / doğrulanmamış, toplu onay, ret gerekçesi, mevcutla bağla, sorular) | F4 gelen kutusu + ret hafızası | F4 | ☐ |
| Reddedilenler listesi + geri yükleme | `rejected_match` ekranı | F4 | ☐ |
| Senkron isteği + canlı ilerleme (WebSocket) | MAW isteği + SSE (Redis fan-out) | F4 | ☐ |
| Yayın PDF yükleme, erişim, kapak | A14 tam metin modeli | F3 | ☐ |
| Ortak yazar onay/ret (`CoAuthorController`) | Ortak kayıt onayları | F3 | ☐ |
| İçe aktarım: YÖKSİS, ORCID, MAW, CV dosyası | Connector'lar (kişi tarafı) | F7 (ORCID/CV), F1 (YÖKSİS kişi) | ☐ |
| arXiv / PubMed / Crossref / TR Dizin arama-ekle | Manuel giriş arama connector'ları | F3 | ☐ |
| RDL Newton paneli | `istatistik.md` §7.1 (yalnız kişinin kendisi) | F6c | ☐ |
| Ortak yazarlık ağı | Profil ve panel | F5 | ☐ |
| İstatistiklerim | §4.16 | F6b | ☐ |
| Performans karşılaştırması | §7.5 | F6c | ☐ |
| Destek taleplerim | `support` | F8 | ☐ |
| CV dışa aktarma (rdl-sis'te planlıydı) | PDF/DOCX, YÖK formatı, CSL | F3 | ☐ |
| `/dashboard/academic` (ölü taslak), yönlendirme rotaları | — | — | ✖ ölü kod |

## 4. Kurumsal analitik ve raporlar

| rdl-sis | Ultra | Faz | Durum |
|---|---|---|---|
| 14 istatistik sekmesi | 20 pano (`istatistik.md` §4) | F6a/b | ☐ |
| Rapor merkezi (R1–R11; R12–R13 teşvik raporları hariç) | `istatistik.md` §5 | F6b | ☐ |
| Puanlama şemaları (teşvik, doçentlik, GS/Spor) ve bireysel/birim akademik faaliyet raporları | — | — | ✖ K19: mevzuat puanlaması kapsam dışı |
| Metrik geçmişi kartı | `metric_observation` | F4 | ☐ |
| `POST /statistics/sync` (indeksi sil-yeniden kur) | Gerek yok; projeksiyon + gece doğrulaması | F6a | ✖ yerine daha iyisi |
| `/impact-stats` (kullanılmayan vekil) | — | — | ✖ anlamsız metrik |

## 5. Yönetim paneli

| rdl-sis | Ultra | Faz | Durum |
|---|---|---|---|
| Admin panosu | Sistem sağlık + iş kuyrukları + veri kalitesi özeti | F1 | ☐ |
| Kullanıcılar: arama, düzenle, aktif/pasif, sil, toplu sil, CSV/Scopus CSV içe aktar, toplu foto, toplu parola e-postası, slug atama, bekleyen kullanıcılar | §8.2 Kişiler + A2 | F1 | ☐ |
| "Tüm admin dışı kullanıcıları sil" | Toplu işlem: soft delete, çift onay, geri alma | F1 | ☐ (güvenli biçimde) |
| Birimler (az adı yoktu) | Birim ağacı + lineage, tr/en/az | F1 | ☐ |
| Puanlama şemaları | — | — | ✖ K19 |
| Yayın operasyonları: tümünü yenile, yazar normalize, ayrışmalar, çeyreklik yeniden hesap, kopya birleştirme, bayat bekleyen, parti geri alma, baseline CSV, mutabakat | §8.2 Yayın operasyonları | F4 | ☐ |
| Senkron incelemeleri (onay, ret, geri al), sağlayıcı sağlığı, gölge rapor, MAW kayıt, hasat adayları + kimlik düzenleme, toplu hasat | F4 MAW yönetimi | F4 | ☐ |
| Yayın PDF'leri (yalnız aç/kapat) | Tam metin yönetimi (sil dahil) | F3 | ☐ |
| YÖKSİS bağlayıcı: durum, test, roster önizleme ve uygula, kişi önizleme, CV işleri | A2 + connector ekranı | F1/F7 | ☐ |
| YÖK Akademik Excel içe aktarım | A2 | F1 | ☐ |
| Toplu e-posta: oluştur, önizle, test, iptal, yeniden dene | `communication` (+ şablon yönetimi, taslak düzenleme) | F8 | ☐ |
| Destek talepleri | `support` (+ kategoriler, hazır yanıtlar) | F8 | ☐ |
| Ayarlar (salt-okunur env) | Kurum ayarları tamamen düzenlenebilir | F1 | ☐ |
| Newton yeniden hesapla (yetkisiz uçlar) | Yetkili, sıklık kurallı | F6c | ☐ |
| `TestController`, smoke uçları | — | — | ✖ prod'da test ucu yok |
| `/units-legacy`, `/profiles` kopya API'leri | Tek API | — | ✖ kopya |

## 6. Kapsam dışı (kesin karar K4)

| rdl-sis | Gerekçe |
|---|---|
| wos-scopus-bot (broker), Chrome eklentisi, operator-panel, yearly-fixes ekranı | MAW tüm bu hattın yerini alır. Yıllık atıf temizleme kuralları MAW semantik kurallarına taşındı. |
| `/internal/apply-sync` + `X-Internal-Key` | Broker callback'i; MAW pull modelinde gerek yok |
| CitationReportSync / DoiEnrichment (410 dönen uçlar) | Ölü |
| Deploy manager v1/v2 (JavaFX) | Yerini `infra/upgrade` + compose kurulumu alır (K15) |
| `tools/researcher-exporter-extension`, `yok-akademik-extension` | YÖK Akademik verisi XLSX içe aktarımla alınır. Eklenti gerekirse ayrı proje olarak yaşar. |
| `tools/promo-video` | Pazarlama aracı; ürün dışı |

## 7. rdl-sis'te olmayan, Ultra'da eklenenler (özet)

Eser, proje ve birim detay sayfaları · form oluşturucu ve sürümleme · `.rdlpack` taşınabilirliği · referans listesi yönetimi · çeviri yönetimi ve akademik sözlük · vekâleten düzenleme · alan köken ve düzeltme katmanı · eser ilişkileri · tam metin lisans ve ambargo · ORCID OAuth · OAI-PMH (OpenAIRE) · dönem dondurma · veri kalitesi panosu · bildirim merkezi · MAW hız bütçesi · crypto-shredding · yedekleme tatbikatı · sürüm yükseltme aracı · dark mode ve mobil panel.
