# RDL Ultra — Panelden Kurulum ve Sistem Yönetimi Planı

> Durum: **plan; mimari kararlar verildi (K28–K32, §12)** (2026-11-05). Amaç: rdl-sis'teki *Deploy Manager v2* (masaüstü + SSH) aracına gerek kalmadan kurulumu, yapılandırmayı, güncellemeyi, yedeği ve işletimi **yönetici panelinden** yapmak.
> İlgili: [PLAN.md](../PLAN.md) K15 · [infra/README.md](../../infra/README.md) · rdl-sis `deploy-manager-v2/` ve `docs/DEPLOY_MANAGER_V2_PLANI.md` (salt-okur inceleme).

---

## 1. Deploy Manager v2 ne yapıyordu?

JavaFX masaüstü uygulaması. Operatör bilgisayarından SSH ile kurum sunucularına bağlanır. Sırlar yerel bir kasada (`vault.enc`) tutulur.

| Alan | Deploy Manager v2'de | Ultra'da karşılığı |
|---|---|---|
| Kurum envanteri | Operatör bilgisayarında `~/.rdlsis/` (çok kurum) | Her kurum kendi panelinde yönetir. İsteğe bağlı merkezî filo görünümü (§9) |
| Yeni kurum sihirbazı (9 adım) | Şablon → topoloji → SSH → kurum → ağ/SSL → git → entegrasyon → ön kontrol → kur | **Tek satır kurulum betiği** + panelde genişletilmiş kurulum sihirbazı (§4) |
| Kaynak koddan build | Sunucuda `git clone` + `docker compose up --build`, git token sunucuda | **İmzalı hazır imajlar** (CI'da derlenir). Sunucuda kaynak kod, git ve token yok |
| `.env` / nginx / compose düzenleme | Metin dosyası düzenle → diff → push → reload | **Tipli ayar formları**; dosyalar ajan tarafından şablondan üretilir, elle metin düzenleme yok |
| Güncelleme | Ref seç → build → sağlık → (elle) geri al | Sürüm kanalı + imza doğrulama → ön yedek → kopyada migration provası → geçiş → sağlık kapısı → **otomatik geri dönüş** (§6) |
| SSL | LE / kurumsal sertifika / harici TLS, yenileme onarımı | Caddy otomatik ACME + sertifika yükleme + harici TLS modu; panelde bitiş takibi (§5.3) |
| Yedek | Al / doğrula / indir / geri yükle / sakla | WAL arşivi + gece tam yedek (mevcut `infra/backup`) + panelden şimdi al, doğrula, indir, geri yükle, uzak kopya (§7) |
| Loglar, servis kontrol | `docker logs -f`, restart/stop/start, prune | Panelde canlı log (redaksiyonlu), servis yeniden başlat, disk temizliği (§5.5) |
| Sunucu inceleme ve sertleştirme denetimi | SSH ile toplu komut, drift | Panelde tanılama: host özeti, açık portlar, disk/RAM, sürümler, saat, sertleştirme bulguları, tanılama paketi (§5.6) |
| Sır rotasyonu | JWT/DB/MinIO/iç token | DB şifresi, ajan anahtarı, MAW anahtarı, SMTP, **KEK rotasyonu** (DEK'leri yeniden sarma) (§5.4) |
| Sunucu taşıma | Yedek → yeni host → geri yükle | "Taşınma paketi": tam yedek + yeni hostta `--restore` ile kurulum (§8) |
| CLI | `--health/--backup/--update/--install` | Host üzerinde `ultra` komutu: panel erişilemezken acil durum yolu (§8) |

**Ultra'da kaldırılanlar (bilinçli):**
- SSH şifre kasası.
- Sunucuda git ve token.
- Elle `.env`, nginx ve compose düzenleme. Drift ve "sunucuda elle değişmiş" sorunları bunun ürünüdür.
- Operatör bilgisayarına bağımlılık. Bilgisayar kaybolursa kurum yönetilemiyordu.
- Çok katmanlı (3 host) topoloji. Hedef ölçekte (10 bin kişi / 200 bin eser) tek host yeterlidir; K31'e bakınız.

### 1.1 Deploy Manager'ın hataları ve Ultra'daki önlemi

Kaynak: rdl-sis `BUG_REPORT_2026-10-21.md` §7 ve `DEPLOY_MANAGER_V2_PLANI.md` §1.4. Her hata sınıfı için Ultra'da **yapısal** bir önlem vardır; "dikkat ederiz" türünden önlem kabul edilmez.

| Deploy Manager hatası | Kök neden | Ultra'daki yapısal önlem |
|---|---|---|
| BUG-033 kasa ana şifresi bellekte sıfırlanıp kasa kalıcı kilitleniyor; S1 SSH şifresi düz metin; BUG-101 ortak `.tmp` dosyasıyla bozuk kasa | Sırlar operatör bilgisayarında, elle yönetilen bir kasada | **Operatör kasası yok.** Önyükleme sırları hostta root-only dosyalarda, uygulama sırları DB'de KEK ile şifreli. Ultra'nın hiçbir yerinde SSH şifresi tutulmaz |
| BUG-048 iki araç yan yana yazınca kurum/sır kaybı; BUG-112 CLI, GUI işlerini FAILED işaretliyor | Tek doğru kaynak yok (iki uygulama, yerel dosyalar) | **Tek doğru kaynak sunucudaki DB + ajan.** Panel, CLI ve filo görünümü aynı API/ajan üzerinden çalışır; yerel kayıt dosyası yoktur |
| BUG-050 kayda geçmeyen rastgele sır → sonraki güncellemede DB şifresi değişip backend bağlanamıyor; BUG-052 rotasyonda yarım geri alma | Sır üretimi ve kaydı ayrı adımlar; çok adımlı işlemlerde telafi eksik | Sır **önce kalıcı yazılır, sonra kullanılır** (write-ahead). Rotasyon iki aşamalıdır: yeni sır eklenir → servisler geçer → eski sır kaldırılır. Her adımın ters işlemi tanımlı ve test edilir |
| BUG-049 başarısız taşıma kaydı bozuyor, tekrar denemede boş DB taşınıyor; BUG-110 split kurulum ALL_IN_ONE sanılıyor | İşlem durumu ile kayıt durumu aynı nesnede, ara durumlar tanımsız | İşler **durum makinesi** ile yürür, kalıcı adım kaydı tutulur. Kurulum ve taşınma "aday → doğrulandı → etkin" geçişleriyle ilerler; doğrulanmadan etkinleşmez. Topoloji ajan tarafından ölçülür, varsayılmaz |
| BUG-051 SSH kopunca ikinci compose; BUG-100 iptal edilemeyen süreç "iptal edildi" sayılıyor; BUG-107 heartbeat'siz kilit, yedek kilitsiz; S2/S13 | Uzun işler operatör bağlantısına bağlı | İşler **sunucuda ajan tarafından** yürür, bağlantıya bağlı değildir. Kilit heartbeat'lidir ve DB'dedir; **tüm** yıkıcı işlemler (yedek dahil) kilit alır. İptal, süreç gerçekten durduğu doğrulanınca "iptal edildi" olur |
| BUG-108 başarısız yedek geçerli listeleniyor, restore yalnız `gzip -t`, yarım restore'da geri alma yok | Doğrulama yüzeysel | Yedek ancak manifest + `pg_restore --list` + boyut tutarlılığı geçince "geçerli" olur. Geri yükleme öncesi mevcut veri ayrı adla saklanır; herhangi bir adım başarısızsa ona dönülür. Üç ayda bir otomatik tatbikat yapılır |
| BUG-109 .env editörü yanlış compose ile boş DB başlatıyor; drift; S12 log rotasyonu yok | Elle dosya düzenleme, şablon dışı değişiklik | **Elle dosya düzenleme yok.** Tüm dosyalar sürümlü şablondan üretilir; log rotasyonu ve kaynak limitleri şablonda sabittir |
| BUG-103 içe alımda path traversal; BUG-104 içe alım başka kurumların SMTP şifresini eziyor | Güvenilmeyen paket içeriği doğrudan dosya sistemine ve genel ayarlara yazılıyor | Taşınma paketi açılırken her yol normalize edilir ve hedef dizin dışına çıkan girdi reddedilir. Boyut ve sayı sınırı vardır. Paket yalnız **o kurumun** ayarlarına uygulanır, global ayar yoktur |
| BUG-111 sır dosyaları önce 0644 açılıp sonra chmod; DB şifresi `/tmp`'de | Dosya izinleri sonradan veriliyor | Sır dosyaları baştan 0600 ile atomik oluşturulur (umask 077, aynı dizinde geçici dosya + rename). Sırlar geçici dizine hiç yazılmaz |
| BUG-113 kaldırma tüm yedekleri ve host genelindeki volume'ları siliyor | Yıkıcı işlemler kapsamı aşıyor | Kaldırma yalnız Ultra'nın kendi kaynaklarını (etiketli container/volume) siler. Yedekler varsayılan olarak **korunur**; silme ayrı bir onay ister. `docker system/volume prune` hiç çağrılmaz |
| S9 `StrictHostKeyChecking=no`, S10 keepalive yok | SSH ile uzaktan yönetim | SSH kullanılmaz; yönetim sunucunun içinden yapılır |
| S11 Let's Encrypt yenilemesi yok | Sertifika işi operatöre bırakılmış | Caddy otomatik yeniler; ajan bitişi izler ve 30/14/7 gün kala bildirim gönderir |
| BUG-033 gibi kritik hata testsiz kalmış ("54 test mutlu yolu kapsıyor") | Test kapsamı yalnız başarılı akışlar | Her ajan işlemi için **hata enjeksiyonlu testler** zorunludur: adım ortasında süreç öldürme, disk dolu, ağ kopması, imza hatası, sağlık kapısı başarısızlığı. Geri dönüş dalları da test edilir |

### 1.2 Kullanıcı dostu olmayan yanlar ve Ultra'daki karşılığı

| Deploy Manager'da | Ultra'da |
|---|---|
| Ayrı masaüstü uygulaması (exe/jar); yalnız kurulu olduğu bilgisayardan yönetim; bilgisayar kaybolursa kurum yönetilemez | Tarayıcıdan, her yerden, kurumun kendi panelinde yönetim |
| Ana şifre, kurtarma anahtarı, kasa kilidi, "düz metin şifre temizliği" gibi kavramlar | Kullanıcı yalnız kendi hesabıyla ve MFA ile girer; ayrı kasa kavramı yoktur |
| Sihirbazda SSH bilgisi, git deposu ve token, topoloji, roller | Sunucuda tek komut. Sihirbaz yalnız kurumun bildiği şeyleri sorar: ad, alan adı, e-posta sunucusu, yedek tercihi |
| `.env`, nginx ve compose metinlerini elle düzenleme; diff okuma | Anlaşılır form alanları, her alanda açıklama ve test düğmesi. Teknik dosya görünmez |
| Hata mesajları ham komut çıktısı ("compose up başarısız") | Her hatada **ne oldu / sistem ne yaptı / sizin ne yapmanız gerekir** üçlüsü. Ham log isteğe bağlı olarak "Ayrıntı" altında |
| Güncellemede ref/SHA seçimi, bileşen bazlı güncelleme, elle geri alma | "Yeni sürüm var: 1.4 — değişiklikler" → "Şimdi / gece 03:00'te güncelle". Başarısızlıkta sistem kendisi geri döner |
| Yalnız TR/EN | Tüm sistem ekranları tr/en/az; teknik terimler sözlükle tutarlı |
| Uyarılar yalnız uygulama açıkken görülür | Sertifika, yedek, disk ve güncelleme uyarıları e-posta ve uygulama içi bildirim olarak gelir |
| İşlemin ne kadar süreceği ve durumu belirsiz | Her iş adım adım ilerleme, tahmini süre ve "güvenle sayfadan çıkabilirsiniz" bilgisi gösterir |

---

## 2. Temel mimari: panel neden doğrudan sunucuyu yönetemez, ne eklenir?

API bir container içinde ve yetkisiz çalışır. Docker'ı, sertifikaları, yedek dizinini ve güncellemeyi yönetemez, yönetmemelidir de. Kendini güncelleyen bir sürecin, güncelleme sırasında kendini yeniden başlatması ve başarısızlıkta geri alması gerekir. Bu yüzden ayrı ve küçük bir **host ajanı** eklenir.

```
 Tarayıcı ──HTTPS──► Caddy ──► web (Next)          (panel ekranları)
                         └───► api (Spring)        (yetki, MFA, audit, iş kaydı)
                                   │  imzalı istek (iç ağ, HMAC + zaman damgası + nonce)
                                   ▼
                              ultra-agent  (küçük Go/Java servis, tek amaç)
                                   │  docker-socket-proxy (yalnız izinli Docker API uçları)
                                   ├─ /opt/rdlultra (şablonlar, sırlar 0600, yedek dizini)
                                   └─ compose yaşam döngüsü, sertifika, yedek/geri yükleme, güncelleme
```

**Ajan kuralları:**
1. **Kapalı işlem listesi.** Keyfi komut veya kabuk yoktur. Her işlem tipli bir istektir: `status`, `config.apply`, `service.restart`, `logs.stream`, `backup.run`, `backup.verify`, `backup.restore`, `update.check`, `update.run`, `update.rollback`, `cert.renew`, `cert.upload`, `secret.rotate`, `diag.bundle`, `maintenance.on/off`.
2. **Kimlik doğrulama:** API ile ajan arasında kurulumda üretilen anahtarla HMAC-SHA256. İstek gövdesi, zaman damgası (±60 sn) ve nonce (tekrar kullanılırsa red) imzalanır. Ajan yalnız iç Docker ağında dinler, dışarıya port açmaz.
3. **Docker erişimi** doğrudan socket ile değil, **docker-socket-proxy** üzerinden yapılır. Proxy yalnız container listeleme, inspect, log, restart, compose için gereken create/start/stop ve imaj çekme uçlarına izin verir. `exec`, `volumes` silme ve `system` uçları kapalıdır.
4. **Uzun işler ajan tarafında yaşar.** Güncelleme API'yi yeniden başlatır; iş ajan tarafından sürdürülür. Panel yeniden açıldığında iş durumu ve log kaldığı yerden okunur (Deploy Manager S2 sorununun karşılığı).
5. **Kilit:** aynı anda tek yıkıcı işlem. Bayat kilit 2 saat sonra yazılı gerekçeyle kırılır.
6. **Ajan da güncellenir.** Önce yeni ajan imajı provada çalışır, sonra eski ajan yerini devreder. Ajan güncellemesi başarısız olursa eski ajan kalır.

**Panel tarafı:** API'de `net.rdlultra.ops` modülü (uygulandı; [agent-protocol.md §9](agent-protocol.md)).
- **İş kaydı:** kim, ne zaman, gerekçe, durum, adımlar, log.
- **Yetki:** yeni izin atomu `platform.ops.manage`. Ayrıcalıklıdır, dolayısıyla MFA zorunludur.
- **Audit:** her işlem audit'e yazılır. Yıkıcı işlemler ayrıca yazılı onay ister ve K30'a göre ikinci yönetici onayı gerekebilir.

---

## 3. Yapılandırma nerede tutulur?

Deploy Manager'da her şey `.env` dosyasındaydı. Ultra'da ayarlar üç sınıfa ayrılır:

| Sınıf | Örnek | Nerede | Panelden değişir mi? |
|---|---|---|---|
| **Önyükleme sırları** | KEK, DB şifresi, ajan anahtarı, kurulum token'ı | Hostta `/opt/rdlultra/secrets/*` (root, 0600), container'a dosya olarak bağlanır | Yalnız rotasyon işiyle (§5.4); değer hiçbir zaman gösterilmez |
| **Altyapı ayarları** | Alan adı, TLS modu, ek alan adları, HTTP proxy, yedek zamanı/saklama, uzak yedek hedefi, kaynak limitleri | DB'de `ops_setting` (sürümlü, audit'li). Ajan bunları okuyup Caddyfile ve compose'u **şablondan üretir** | Evet: form → doğrula → önizleme (değişecek dosya farkı) → uygula → sağlık kontrolü → başarısızsa önceki sürüme dön |
| **Uygulama ayarları** | SMTP, MAW adresi ve anahtarı, oturum süresi, MFA politikası, kurum kimliği/markası, dil, analitik eşikleri | DB'de (mevcut `institution_settings` + yeni ayar tabloları). Sır olanlar KEK ile şifreli | Evet: anında, yeniden başlatma gerekmez (önbellek geçersiz kılma olayı) |

**Kural:** Hiçbir ayar hem `.env`'de hem DB'de durmaz. `.env` yalnız önyükleme için minimumda kalır: DB bağlantısı, Valkey, sır dosya yolları. SMTP, MAW, `PUBLIC_BASE_URL` gibi değerler env'den DB'ye taşınır. Env değeri varsa yalnız ilk kurulumda tohum olarak kullanılır.

Her ayar değişikliği **sürümlüdür**. Panelde "önceki yapılandırmaya dön" düğmesi vardır. Ayar dışa aktarımı yapılabilir; sırlar hariç tutulur ve ayar paketi formlarla aynı `.rdlpack` mantığıyla çalışır.

---

## 4. İlk kurulum: tek komut + panel sihirbazı

### 4.1 Sunucuda tek komut

```bash
curl -fsSLo install.sh https://get.<dağıtım-alanı>/install.sh && sha256sum -c install.sh.sha256 && sudo bash install.sh
```

Betik idempotenttir. Yarıda kesilirse yeniden çalıştırılabilir. Adımlar:
1. **Ön kontrol:**
   - işletim sistemi Ubuntu 22.04/24.04 veya Debian 12;
   - RAM ≥ 8 GB önerilir (≥ 4 GB zorunlu), disk ≥ 40 GB, saat senkronu;
   - 80/443 boş mu, dışarı erişim (imaj kaynağı, ACME), DNS A kaydı (alan adı verildiyse);
   - mevcut kurulum var mı;
   - her satır ✓/⚠/✗ ve öneriyle gösterilir.
2. Docker Engine ve Compose kurulumu. Snap Docker tespit edilip reddedilir.
3. `/opt/rdlultra` oluşturulur. Önyükleme sırları üretilir: KEK, DB şifresi, ajan anahtarı, kurulum token'ı.
4. **İmajlar çekilir ve imzaları doğrulanır** (cosign; sürüm manifesti imzalı; K29).
5. Yığın başlar. Alan adı verildiyse TLS hemen gelir. Verilmediyse sunucu IP'si üzerinden geçici self-signed HTTPS kullanılır ve uyarı gösterilir.
6. Ekrana şunlar yazılır: kurulum adresi, kurulum token'ı ve "bu token tek kullanımlıktır" uyarısı.

İsteğe bağlı bayraklar: `--domain`, `--email` (ACME), `--http-proxy`, `--restore <taşınma-paketi>` (§8), `--channel stable|lts`.

### 4.2 Panelde kurulum sihirbazı (mevcut `setup` genişler)

| Adım | İçerik | Test düğmesi |
|---|---|---|
| 1. Token | Mevcut | — |
| 2. Kurum | Ad (tr/en/az), kısa ad, ROR, ülke/bölge profili (TR/AZ), varsayılan dil, logo, renk | ROR sorgusu |
| 3. Alan adı ve TLS | Alan adı + ek adlar; **Let's Encrypt** / **kendi sertifikam** (yükle, zincir ve anahtar eşleşmesi doğrulanır) / **harici TLS** (WAF/ters proxy önde) | DNS kontrolü, ACME ön denemesi (staging) |
| 4. E-posta | SMTP sunucusu, port, TLS, kullanıcı, gönderen adresi | **Test e-postası gönder** |
| 5. MAW | Adres, API anahtarı | **Bağlantıyı test et** (sağlık + şema sürümü) |
| 6. Yedek politikası | Gece saati, saklama günü, şifreleme parolası (iki kez, bir kez gösterilir, "saklayın" uyarısı), **uzak kopya hedefi** (S3 uyumlu / SFTP) | **Uzak hedefe yaz-oku testi** |
| 7. Yönetici | Ad, e-posta, şifre → MFA kurulumu (zorunlu) | — |
| 8. Katalog | Varsayılan form ve referans kataloğu (TR/AZ) kur | Önizleme |
| 9. Özet | Kontrol listesi: DNS ✓, TLS ✓, SMTP ✓, MAW ✓, ilk yedek ✓ | "İlk yedeği şimdi al" |

Her adım taslak olarak kaydedilir. Sihirbaz yarıda kalırsa kaldığı yerden devam eder. Adım 3'ten sonra panel yeni alan adına yönlendirir.

---

## 5. Panelde "Sistem" bölümü (kurulum sonrası)

Konum: `/panel/admin/system`. İzin: `platform.ops.manage` + MFA.

### 5.1 Genel bakış
- Bileşen durumları (api, web, postgres, valkey, s3, caddy, agent) ve sürümler.
- Disk, RAM ve CPU.
- Sertifika bitiş günü.
- Son yedek yaşı ve WAL yaşı (RPO göstergesi).
- Bekleyen güncelleme.
- Açık sorunlar: sertleştirme bulguları, başarısız işler.

### 5.2 Yapılandırma
§3'teki altyapı ve uygulama ayarları tipli formlarla düzenlenir. Her değişiklik şu akıştan geçer: **doğrula → farkı göster → uygula → sağlık → (başarısızsa) otomatik geri dön**. Yapılandırma geçmişi tutulur ve önceki sürüme dönülebilir.

### 5.3 Alan adı ve sertifikalar
- Mod değiştirme (LE / kendi sertifikası / harici TLS).
- Sertifika yükleme: PEM, zincir ve anahtar eşleşmesi kontrol edilir.
- Bitiş takibi: 30, 14 ve 7 gün kala bildirim.
- "Şimdi yenile".
- Ek alan adı ekleme.

### 5.4 Sırlar ve anahtarlar
Değerler hiçbir zaman gösterilmez; yalnız "son rotasyon tarihi" görünür. Her rotasyon bir iştir ve audit'e yazılır.

| İşlem | Sonuç |
|---|---|
| DB şifresi rotasyonu | `ALTER USER` → sır dosyası → servislerin sırayla yeniden başlatılması |
| Ajan anahtarı rotasyonu | API ile ajan aynı anda geçiş yapar |
| MAW / SMTP anahtar değişimi | DB'de şifreli saklanır |
| **KEK rotasyonu** | Yeni KEK üretilir → tüm kişi DEK'leri yeniden sarılır (toplu iş, kaldığı yerden devam eder) → eski KEK imha edilir. Ön koşul: güncel yedek |
| Yedek şifreleme parolası değişimi | Yalnız yeni yedekler etkilenir; eski parola "eski yedekler için" ayrıca saklanmalıdır uyarısı |

### 5.5 Servisler ve loglar
- Container tablosu: durum, yeniden başlama sayısı, CPU/RAM.
- **Yeniden başlat:** yalnız api, web, valkey ve caddy için. Postgres yalnız bakım modunda yeniden başlatılabilir.
- Canlı log akışı: SSE, süzgeç, duraklat; sunucuda redaksiyonlu.
- Bakım modu: ziyaretçiye 503 bakım sayfası, yöneticilere erişim açık.
- Disk temizliği: eski imajlar, eski geçici yedekler.

### 5.6 Tanılama
- Host özeti: OS, çekirdek, uptime, saat senkronu, Docker sürümü, log rotasyonu, swap.
- **Sertleştirme denetimi:**
  - hosttaki açık portlar beklenen kümeyle karşılaştırılır;
  - SSH root girişi, parola ile giriş ve güvenlik duvarı durumu kontrol edilir; bunlar ajan tarafından salt-okur kontrol edilir;
  - öneri metni gösterilir, ancak SSH ayarları panelden değiştirilmez (kendini kilitleme riski).
- **Tanılama paketi:** redaksiyonlu zip; destek talebine eklenebilir.

### 5.7 İş merkezi
Tüm sistem işleri listelenir: adımlar, canlı log, süre, başlatan kişi, gerekçe. Panel kapansa da işler sürer. Bildirim modülüyle "iş bitti / başarısız" bildirimi gelir.

---

## 6. Güncelleme

1. **Sürüm kanalı:** ajan, imzalı sürüm manifestini günlük kontrol eder. Manifest şunları içerir: sürüm, imaj özetleri (digest), asgari kaynak sürüm (N-1 kuralı), değişiklik notları (tr/en/az), migration uyarıları.
2. Panelde "Güncelleme var" bildirimi görünür. Değişiklik notları okunur. "Şimdi" ya da **bakım penceresi** seçilir (ör. Pazar 03:00).
3. **Ön kontroller:**
   - sürüm penceresi (N-1 → N);
   - disk alanı ≥ yedek + imajlar;
   - son yedek başarılı mı;
   - çalışan uzun iş var mı;
   - imza doğrulama.
4. **Akış** (mevcut `infra/upgrade/upgrade.sh` mantığı ajana taşınır):
   - güncelleme öncesi yedek alınır;
   - yedekten geçici veritabanı açılır, yeni sürüm zamanlanmış işler kapalı olarak çalıştırılır (migration provası);
   - bakım modu açılır;
   - imajlar değiştirilir;
   - sağlık kapısı kontrol edilir: API readiness, web, örnek public sayfa, örnek giriş akışı.
5. **Başarısız olursa:** önceki imajlar ve güncelleme öncesi yedek otomatik geri yüklenir. Flyway yalnız ileri gittiği için DB de geri döner; aradaki yazımlar bakım modu sayesinde yoktur. Yönetici bildirim alır ve tanılama paketi otomatik eklenir.
6. **Elle geri alma:** son başarılı sürüme "geri al" (yazılı onay + gerekçe). Güncelleme sonrası 7 gün süreyle sunulur.
7. **Otomatik güncelleme** isteğe bağlıdır: yalnız yama sürümleri (x.y.Z), bakım penceresinde çalışır, varsayılan kapalıdır.

---

## 7. Yedek ve geri yükleme (panelden)

Mevcut `infra/backup` altyapısı korunur ve ajan tarafından çalıştırılır.

| Özellik | Ayrıntı |
|---|---|
| Şimdi yedek al | İş olarak; ilerleme ve log görünür |
| Liste | Tarih, boyut, şifreli mi, manifest doğrulandı mı, şema sürümü, uzak kopya durumu |
| Doğrula | sha256 manifest + `pg_restore --list` + isteğe bağlı **geçici veritabanına tatbikat** (mevcut `drill.sh`) |
| İndir | Tek kullanımlık, 15 dakika geçerli, imzalı bağlantı; şifreli yedek şifreli iner. İndirme audit'e yazılır |
| Uzak kopya | S3 uyumlu (MinIO, AWS, kurum depolaması) veya SFTP; her gece; başarısızlık bildirimi |
| Geri yükleme | Belirli bir yedeğe veya **belirli bir ana** (PITR) döner. Akış: bakım modu → mevcut veri ayrı bir isimle saklanır → geri yükle → sağlık → bakım kapanır. Yazılı onay ("GERİ YÜKLE <kurum kısa adı>") + MFA + gerekçe; K30'a göre ikinci yönetici onayı |
| Tatbikat takvimi | Üç ayda bir otomatik tatbikat (üretime dokunmaz); sonucu (RTO, sayımlar) panelde görünür |
| KVKK | Saklama süresi panelde açık yazılır. Silinen kişinin verisi en fazla bu süre kadar yedekte kalır. Geri yüklemeden sonra, yedek tarihinden sonra yapılmış KVKK silmeleri **yeniden uygulanır**. Bunun için silme kayıtları ayrı bir "silme defteri"nde tutulur ve geri yükleme sonrası otomatik çalışır |

---

## 8. Panel erişilemezken: host CLI ve taşınma

**`ultra` komutu** (hostta; ajanla aynı işlem listesini kullanır):

```
ultra status | logs <servis> | backup | backups | restore <ts> [--time T]
ultra update [--version V] | rollback | maintenance on|off
ultra admin reset-mfa <e-posta>        # kilitlenen yönetici; audit'e "break-glass" olarak yazılır
ultra diag                              # tanılama paketi
ultra export-migration > paket.ultra    # taşınma paketi: tam yedek + yapılandırma (sırlar ayrı parola ile şifreli)
```

**Sunucu taşıma:**
1. Eski sunucuda panelden ya da CLI'dan "Taşınma paketi" oluşturulur.
2. Yeni sunucuda `install.sh --restore paket.ultra` çalıştırılır.
3. DNS değiştirilir.
4. Panel "eski sunucuyu kapatın" hatırlatması yapar.

**rdl-sis'ten geçiş:** göç aracı (`tools/migrate-rdlsis`) panelden çalıştırılabilir. Panelde "rdl-sis'ten içe aktar" sihirbazı bulunur. rdl-sis veritabanına **salt-okur** bağlantı bilgisi girilir; ardından `plan` (kuru çalıştırma) raporu gösterilir, onaylanınca `migrate` çalışır ve fark raporu indirilir. Göç aracı ajan tarafından ayrı bir container'da çalıştırılır.

---

## 9. Birden çok kurum: merkezî filo görünümü (isteğe bağlı)

Deploy Manager tek ekranda birçok kurumu yönetiyordu. Ultra'da her kurum kendi panelinde egemendir. Kurumlar arası görünüm için **K28** seçenekleri:

| Seçenek | Ne olur | Gizlilik |
|---|---|---|
| A. Yok | Her kurum kendi panelinden yönetilir | En yüksek |
| B. **Kalp atışı** (**seçildi — K28**) | Varsayılan açık, kurum panelden kapatabilir. Ajan merkezî filo panosuna günlük olarak yalnız şunları gönderir: sürüm, sağlık, sertifika bitişi, son yedek yaşı, disk doluluk oranı. **Kişisel veri yok.** Filo panosu yalnız görür, işlem yapamaz | Yüksek; kurum açıp kapatabilir |
| C. Kalp atışı + **süreli destek modu** | Kurum yöneticisi panelden "destek erişimi ver (24 saat, şu işlemler)" der. Tedarikçi o süre boyunca güncelleme, yedek ve tanılama işlemlerini filo panosundan tetikleyebilir. Her işlem kurumun audit'ine düşer; kurum erişimi istediği an kapatır | Orta; açık rıza ve süre sınırlı |

---

## 10. Güvenlik ilkeleri

- Ajanın işlem listesi kapalıdır. Keyfi komut, dosya okuma veya yazma yoktur. Docker erişimi yalnız proxy üzerinden yapılır.
- Ajan dış ağa port açmaz. Panel → API → ajan zinciri imzalı ve tekrar korumalıdır.
- Tüm sistem işlemleri `platform.ops.manage` + MFA ister. Yıkıcı işlemler (geri yükleme, KEK rotasyonu, geri alma) yazılı onay + gerekçe ister; K30'a göre ikinci yönetici onayı gerekir.
- Sırlar hiçbir ekranda, logda, tanılama paketinde veya dışa aktarımda düz metin görünmez. Loglar redaksiyonludur.
- İmajlar ve sürüm manifesti imzalıdır. İmza doğrulanmadan hiçbir imaj çalıştırılmaz.
- Kurulum token'ı tek kullanımlıktır ve kurulum tamamlanınca geçersizleşir; bu zaten mevcuttur.
- Acil durum yolu (CLI) yalnız host root erişimi olan kişide vardır ve audit'e "break-glass" olarak yazılır.

---

## 11. Fazlar

| Faz | Teslimat | Kabul |
|---|---|---|
| **O1 · Ajan iskeleti** | `ultra-agent` + docker-socket-proxy; HMAC kimlik; `status`, `logs`, `service.restart`; API `platform/ops` + iş kaydı; panel Genel bakış + Servisler/Loglar | İmzasız, eski veya tekrar edilen istek reddedilir; izinli olmayan Docker ucu proxy'de 403 döner |
| **O2 · Tek komut kurulum** | `install.sh` (ön kontrol, Docker, sırlar, imza doğrulama, yığın), genişletilmiş setup sihirbazı (alan adı/TLS, SMTP testi, MAW testi, yedek politikası) | Temiz Ubuntu 24.04 VM'de 15 dakikada kurulum; yarıda kesilip yeniden çalıştırma |
| **O3 · Ayarlar DB'de** | env → DB taşıması, sürümlü `ops_setting`, şablondan Caddyfile/compose üretimi, doğrula-önizle-uygula-geri dön | Yanlış TLS ayarı sağlık kapısında otomatik geri döner |
| **O4 · Yedek paneli** | Şimdi al, doğrula, indir, uzak kopya, PITR geri yükleme, tatbikat takvimi, KVKK silme defterinin yeniden uygulanması | Tatbikat RPO ≤ 15 dk, RTO ≤ 2 sa; geri yükleme sonrası silinmiş kişi yeniden silinmiş durumda |
| **O5 · Güncelleme** | İmzalı sürüm manifesti + CI'da imaj imzalama, bakım penceresi, ön yedek, prova, sağlık kapısı, otomatik geri dönüş, 7 günlük geri alma | Bilerek bozuk sürümde otomatik geri dönüş; N-1 → N yükseltmesi staging'de |
| **O6 · Sertifika ve sırlar** | TLS modları, sertifika yükleme ve doğrulama, bitiş bildirimi, DB/ajan/MAW/SMTP rotasyonu, KEK rotasyonu | KEK rotasyonundan sonra eski audit mühürleri okunur, silinmiş kişilerinki okunmaz |
| **O7 · Tanılama ve CLI** | Sertleştirme denetimi, tanılama paketi, `ultra` CLI, taşınma paketi ve `--restore` | Panel kapalıyken CLI ile geri yükleme; taşınma paketiyle yeni host |
| **O8 · Filo** | Kalp atışı + filo panosu (yalnız görüntüleme; K28) | Kalp atışı yükünde kişisel veri olmadığı şema testiyle doğrulanır |
| **O9 · rdl-sis içe aktarma sihirbazı** | Göç aracının panelden çalıştırılması (plan → onay → migrate → rapor) | Fixture verisiyle panelden uçtan uca göç |

**Durum (2026-12-04):**
- **O1 · Ajan iskeleti — ajan + API tamam, panel ekranları yapılıyor.** Ajan (`agent/`, Go) O1 işlemlerini uygular. API tarafı
  `apps/api` içindeki `net.rdlultra.ops` modülüdür: imzalı istemci (başvuru test vektörü ve gerçek ajan imajına karşı sözleşme testi),
  `platform.ops.manage` izni (ayrıcalıklı → MFA; mevcut kurulumlarda `SISTEM_YONETICISI` rolüne bir kez eklenir), iş kaydı
  (`ops_job`, V24) ve ajan durumunun yansıtılması, dört göz onayı (K30: 24 saat, ikinci MFA'lı yönetici, tek onay modu
  audit'li), K28 kalp atışı önizlemesi ve şema denetimi, bildirimler (`OPS_JOB_DONE`, `OPS_JOB_FAILED`, `OPS_APPROVAL_REQUESTED`).
  Uç noktalar ve kurallar: [agent-protocol.md §9](agent-protocol.md). `GET /api/v1/admin/ops/backups` artık ops modülündedir
  (izin `platform.ops.manage`); eski dosya tabanlı alanlar aynen korunur, ajanın listesi `agent` altında eklenir.
  Kalan: panel Genel bakış + Servisler/Loglar + İş merkezi + Onaylar ekranları (web).
- **O2 · Tek komut kurulum.** `infra/install/install.sh` ayrı iş kalemidir (API işinde incelenmedi/doğrulanmadı). API tarafında O2
  için gereken, kurulumun ürettiği `ULTRA_AGENT_URL` + `ULTRA_AGENT_HMAC_KEY` (config-tree) ile ajana bağlanmaktır; bu hazırdır.
  Genişletilmiş setup sihirbazı adımları (alan adı/TLS, SMTP testi, MAW testi, yedek politikası) API'de henüz eklenmedi.
- O3–O9: başlamadı. Ajanda `501 not_implemented` döner; panel `GET /api/v1/admin/ops/capabilities` ile "Ox fazında gelecek"
  gösterir. Dört göz işlemleri (geri yükleme, geri alma, KEK rotasyonu) bugün yalnız talep + onay olarak kaydedilir; onaydan
  sonra ajan 501 döndüğü için iş `SUBMIT_FAILED / not_implemented` olarak kapanır.

Önerilen sıra: O1 → O2 → O4 → O5 → O3 → O6 → O7 → O9 → O8. Kurulum, yedek ve güncelleme önce gelir; çünkü üretimde en çok risk taşıyan işlemler bunlardır.

---

## 12. Mimari kararlar (verildi)

| # | Karar | Gerekçe |
|---|---|---|
| **K28** | **Kalp atışı (B), varsayılan açık, kurum kapatabilir.** Ajan günde bir kez yalnız şunları gönderir: sürüm, bileşen sağlığı, sertifika bitişi, son yedek yaşı, disk doluluk oranı ve anonim kurulum kimliği. Gönderilen içerik panelde aynen gösterilir ("şu bilgiler gönderiliyor"). Süreli destek modu (C) **yapılmaz**; ihtiyaç doğarsa ayrı karar verilir | Tedarikçi, birçok kurumun sertifika, yedek ve sürüm sorunlarını kurum fark etmeden görebilir; Deploy Manager'daki "tek ekranda tüm kurumlar" faydası korunur. Kişisel veri yoktur ve uzaktan işlem yetkisi verilmez, dolayısıyla KVKK ve kurum egemenliği riski oluşmaz |
| **K29** | **İmzalı imajlar; kayıt yeri yapılandırılabilir.** CI imajları derler, cosign ile imzalar ve imzalı sürüm manifesti yayınlar. Ajan, imza ve digest doğrulanmadan hiçbir imajı çalıştırmaz. Varsayılan kayıt GHCR'dır; kayıt adresi ve gerekirse çekme kimlik bilgisi önyükleme sırrıdır. Kapalı ağdaki kurumlar için çevrimdışı paket (`.tar` + imza) desteklenir | Sunucuda kaynak kod, git ve token kalmaz (Deploy Manager'daki git/token sorunları biter). Ticari model (açık ya da lisanslı kayıt) değişse de mimari aynı kalır |
| **K30** | **Dört göz varsayılan.** Geri yükleme, KEK rotasyonu, sürüm geri alma ve kaldırma işlemlerini bir yönetici başlatır, MFA'lı ikinci bir yönetici onaylar (süre 24 saat). Tek yöneticili kurum bu kuralı kapatabilir; kapatma kararı ve her tek onaylı işlem audit'e "tek onay" olarak yazılır. **İstisna:** güncelleme başarısız olunca yapılan otomatik geri dönüş onay beklemez | Yıkıcı ve geri alınamaz işlemlerde tek kişinin hatası ya da ele geçirilmiş tek hesap felakete yol açmasın. Otomatik geri dönüşün beklemesi ise kesinti süresini uzatır |
| **K31** | **Tek host varsayılan + harici PostgreSQL seçeneği.** Çok katmanlı (3 host) topoloji **yapılmaz**. Harici DB modunda ajan yedek ve PITR'yi yönetmez; panel bunu açıkça gösterir ("DB yedeği kurumunuzun sorumluluğunda") ve yalnız mantıksal döküm alır | Hedef ölçek tek hostta karşılanır. Deploy Manager'ın split topoloji hataları (BUG-108/109/110) bu karmaşıklıktan doğuyordu. Bazı üniversiteler DB'yi kendi yönetmek ister |
| **K32** | **Ajan Go ile yazılır.** Tek statik ikili, imaj < 20 MB, docker-socket-proxy'ye yalnız HTTP ile bağlanır. `ultra` CLI aynı ikilidir (`ultra-agent` / `ultra` alt komutları) | Küçük saldırı yüzeyi ve düşük bellek; JVM'siz hızlı başlangıç. Güncelleme sırasında API yeniden başlarken ajanın bağımsız ve hafif kalması gerekir |
| **K33** | **Mevcut `infra/backup` ve `infra/upgrade` betikleri ajanın ilk sürümüne kadar yedek yol olarak kalır.** O4–O5 bitince ajanın parçası olur; betikler yalnız acil durum belgesinde kalır | Kesintisiz geçiş; çalışan bir yedek yolu hep bulunur |
| **K34** | **SSH ayarları, güvenlik duvarı ve işletim sistemi paketleri panelden değiştirilmez**, yalnız denetlenir ve öneri verilir. İşletim sistemi güvenlik güncellemeleri `unattended-upgrades` ile kurulum betiğinde açılır | Kurumun BT politikasıyla çakışma ve kendini kilitleme riski; ajanın yetki yüzeyi küçük kalır |
