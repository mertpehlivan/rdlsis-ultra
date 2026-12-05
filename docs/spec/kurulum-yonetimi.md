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

**Uygulama (O3, 2026-12-04).** Ayrıntılı sözleşme: [agent-protocol.md §5.5, §9.7, §9.8](agent-protocol.md).

| Değer | Tek evi | Tohum / ilk değer |
|---|---|---|
| Alan adı, ek adlar, IP erişimi, TLS modu (`acme` / `internal` / `external` / `custom`), yüklenen sertifikanın parmak izi ve özel CA kökü (O6), ACME e-postası ve CA'sı, güvenilen proxy'ler, dış proxy, gece yedeği saati ve saklama süresi, kaynak limitleri | `ops_setting` (V29; sürümlü, durumlu: `INSTALLED`, `APPLYING`, `APPLIED`, `SUPERSEDED`, `ROLLED_BACK`, `FAILED`; audit'li). Ajan bunu `caddy/Caddyfile`, `ultra.env`'in ayar anahtarları ve `settings.json` olarak **şablondan üretir** | `install.sh --domain/--email/--http-proxy` → `ultra config bootstrap` (ajanın aynı üreticisi) → `settings.json` (sürüm 0). API ilk açılışta bunu `config.current` ile okuyup sürüm 1 (`INSTALLED`) olarak kaydeder |
| Uzak yedek hedefi | `ops_backup_settings` (O4; kimlik bilgileri KEK ile mühürlü) | Kurulum sihirbazı veya Sistem → Yedekler |
| SMTP (sunucu, port, güvenlik, kullanıcı, **parola**, gönderen) | `app_setting.mail` (+ `app_setting_history`); parola KEK ile mühürlü (`app-setting-mail`) | `SMTP_HOST`, `SMTP_PORT`, `SMTP_SECURITY`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `MAIL_FROM` — yalnız bölüm DB'de yokken bir kez |
| MAW adresi ve **API anahtarı** | `app_setting.maw`; anahtar KEK ile mühürlü (`app-setting-maw`) | `MAW_BASE_URL`, `MAW_API_KEY` — bir kez |
| Genel taban adres, oturum boşta kalma süresi (15–1440 dk), MFA politikası (`privileged` / `all`) | `app_setting.general` (taban adres `institution_settings.public_base_url` ile aynı kalır) | `PUBLIC_BASE_URL`, `SESSION_TIMEOUT`, `MFA_POLICY` — bir kez |

- **Tohum kuralı:** API açılışta eksik bölümü env'den bir kez yazar (`source = seed`, günlükte "later environment values are ignored"). Bölüm DB'de varsa env değeri okunmaz; geliştirmede `.env.local` aynı yolla tohumlar. `install.sh` yalnız önyükleme değerlerini (imaj özetleri, sürüm, proje, sürüm sunucusu) yazar; yeniden çalıştırmada üretilmiş ayar anahtarlarını aynen taşır, `settings.json` varken `--domain` vb. bayrakları uyarıyla yok sayar.
- **Uygulama ayarları anında geçerlidir:** e-posta göndericisi ve MAW istemcisi ayarın sürüm numarası değişince yeniden kurulur; yeniden başlatma gerekmez. Oturum süresi yeni oturumlara uygulanır.
- **Altyapı değişikliği akışı:** form → `config.render` (dosya farkı, etkilenen servisler, `caddy validate` + `compose config` denetimi, `baseSha256`) → gerekçeli `config.apply` (önizlemeden sonra dosyalar değiştiyse `config_conflict`) → yazma → yalnız etkilenen servislerin yeniden oluşturulması → sağlık kapısı + site yoklaması → başarısızsa önceki dosyalar geri konur ve iş `ROLLED_BACK` olur. Aynı anda tek sürüm uygulanabilir (`config_apply_running`).
- **Geçmiş ve geri dönüş:** her sürüm saklanır; "bu sürüme dön" eski belgeyi yeni bir sürüm olarak (`source = revert`, `revertOf`) aynı akıştan geçirir.
- **Dışa/içe aktarma:** `.rdlpack` (`kind: rdlultra.settings`, sağlama toplamlı). Sırlar hiçbir zaman pakette yoktur (`secretsExcluded`). İçe aktarma şimdilik yalnız çözümlemedir (uyarılar: `secrets_not_included`, `domain_differs`, `other_institution`); uygulama formdan yapılır.
- **Güncelleme:** O5 güncellemesi yeni sürümün şablonlarıyla aynı `settings.json`'dan yeniden üretir; ayarlar korunur.
- **Sertifika ve sırlar (O6):** yüklenen sertifikanın **özel anahtarı yalnız hosttadır** (`secrets/certs/<parmak izi>/key.pem`,
  0600; uygulanınca `config/caddy/tls/custom.key`, 0600). Ayar belgesinde yalnız parmak izi (`tls.customCertSha256`) ve
  isteğe bağlı CA kökü durur; anahtar veritabanında, günlüklerde, audit'te, ayar geçmişinde ve dışa aktarmada yoktur.
  Önyükleme sırları (DB şifresi, ajan anahtarı, KEK) hostta kalır, rotasyonla değişir (§5.4); KEK geçmişi
  (`secrets/kek_history.json`, emekli anahtarlar yeni KEK ile mühürlü) eski yedeklerin okunabilmesi için saklanır.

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

**Uygulama (O2/O3, 2026-12-04).** Uç noktalar: [agent-protocol.md §9.8](agent-protocol.md).
- Tek kullanımlık token tamamlanana kadar her çağrıda gerekir; yanlış token mevcut `setup` sınırına sayılır, sihirbaz çağrıları ayrıca IP başına sınırlıdır.
- **Taslak** (`setup_draft`, tek satır): adım, bölüm verisi, atlanan bölümler (`mail`, `maw`, `offsite` atlanabilir), test sonuçları. Sırlar (SMTP parolası, MAW anahtarı, uzak hedef kimlik bilgileri) KEK ile mühürlenir (`setup-draft`) ve hiç geri gösterilmez (`passwordSet` vb.).
- **Testler:** ROR sorgusu (ROR v2), DNS (A/AAAA kaydı sunucu IP'sini gösteriyor mu), site önizleme + uygulama (`config.apply`, iş kökeni `setup`), SMTP test e-postası (tr/en/az), MAW sağlık + şema sürümü, uzak hedefe yaz-oku (`backup.offsite`).
- **Tamamlama:** taslaktaki e-posta/MAW ayarları `app_setting`'e (`source = setup`), yedek saati/saklama yeni bir ayar sürümüne, uzak hedef `ops_backup_settings`'e geçer; taslak silinir. Yanıt 2 saatlik **bitiş bileti** verir: özet (kontrol listesi) ve bir kez "ilk yedeği şimdi al".
- **Yapılmadı:** logo yükleme ve renk (kurum ayarları ekranında kalır), ACME staging ön denemesi (önizleme yalnız sözdizimi ve compose denetimi yapar; gerçek sertifika sağlık kapısında denenir), "kendi sertifikam" sihirbazda yok; O6 ile kurulumdan sonra Sistem → Sertifikalar'dan yüklenir.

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

Uygulandı (O3): Sistem → Yapılandırma. Altyapı formu (site, TLS, proxy, yedek, kaynaklar) → önizleme (dosya farkı, yeniden oluşturulacak servisler, denetimler) → gerekçeyle uygula → iş izleme; geçmiş tablosu ve "bu sürüme dön"; sürüm sapması (`drift`: diskteki `settings.json` ile etkin sürüm farklı) uyarısı; `.rdlpack` dışa aktarma ve içe aktarma çözümlemesi. Uygulama ayarları (SMTP, MAW, genel) ayrı kartlarda; parola/anahtar alanları yalnız yazılır, "test et" düğmeleri kaydetmeden aday değerle dener. Tümü `platform.ops.manage` + MFA ister ve audit'e yazılır (`ops.config.*`, `settings.*`).

### 5.3 Alan adı ve sertifikalar
- Mod değiştirme (LE / kendi sertifikası / harici TLS).
- Sertifika yükleme: PEM, zincir ve anahtar eşleşmesi kontrol edilir.
- Bitiş takibi: 30, 14 ve 7 gün kala bildirim.
- "Şimdi yenile".
- Ek alan adı ekleme.

Uygulandı (O6): Sistem → Sertifikalar.
- **Durum:** sitenin gerçekten sunduğu sertifika her ad için Caddy üzerinden yoklanır: veren, geçerlilik, kalan gün,
  SAN'lar, parmak izi, zincirin doğrulanması.
- **Yükleme:** sertifika zinciri + özel anahtar (+ isteğe bağlı özel CA kökü). Ajan doğrular ve her neden ayrı kodla
  döner: `key_mismatch`, `cert_expired`, `cert_not_yet_valid`, `san_mismatch`, `chain_order`, `not_server_cert`,
  `key_encrypted`, `key_weak` vb.; uyarılar `chain_untrusted`, `self_signed`, `expires_soon`. Geçen sertifika hosttaki
  depoya alınır, canlı site değişmez.
- **Uygulama:** `custom` modu Yapılandırma akışından (önizleme → `config.apply`) geçer. Sağlık kapısının site yoklaması
  zinciri sistem kökleri + verilen CA köküyle doğrular ve parmak izini sabitler. Doğrulamayı geçen ama istemcilerin
  doğrulayamayacağı bir sertifika otomatik olarak `ROLLED_BACK` olur.
- **Bildirim:** günlük denetim; `acme` ve `custom` modlarında 30/14/7/1 gün kala `OPS_CERT_EXPIRING` (her eşik ve
  sertifika için bir kez), ACME yenilemesi takılırsa `OPS_CERT_RENEWAL_STUCK`. "Şimdi denetle" düğmesi audit'lidir.

### 5.4 Sırlar ve anahtarlar
Değerler hiçbir zaman gösterilmez; yalnız "son rotasyon tarihi" görünür. Her rotasyon bir iştir ve audit'e yazılır.

| İşlem | Sonuç |
|---|---|
| DB şifresi rotasyonu | `ALTER USER` → sır dosyası → servislerin sırayla yeniden başlatılması |
| Ajan anahtarı rotasyonu | API ile ajan aynı anda geçiş yapar |
| MAW / SMTP anahtar değişimi | DB'de şifreli saklanır |
| **KEK rotasyonu** | Yeni KEK üretilir → tüm kişi DEK'leri yeniden sarılır (toplu iş, kaldığı yerden devam eder) → eski KEK imha edilir. Ön koşul: güncel yedek |
| Yedek şifreleme parolası değişimi | Yalnız yeni yedekler etkilenir; eski parola "eski yedekler için" ayrıca saklanmalıdır uyarısı |

Uygulandı (O6): Sistem → Sırlar. Değer hiçbir zaman gösterilmez; son rotasyon tarihi ve kişisi, anahtar kimlikleri,
KEK halkası (geçerli, sıradaki, emekli) ve amaç başına mühürlü değer sayıları görünür. Her rotasyon MFA + gerekçe
ister, audit'e yazılır, aynı anda tek rotasyon çalışır.

| İşlem | Uygulama |
|---|---|
| SMTP parolası, MAW anahtarı | Uygulama ayarı kaydedilerek (§3); son değişim tarihi ayar geçmişinden |
| DB şifresi | `secret.rotate db`: yeni şifre önce diske yazılır → `ALTER ROLE` (SQL'de yalnız SCRAM doğrulayıcısı) → sır dosyaları (api, postgres, backup) → api yeniden başlatılır → sağlık kapısı. Hata olursa yazılan dosyalar ve rol eski şifreye döner, iş `ROLLED_BACK` |
| Ajan anahtarı | `secret.rotate agent`: yeni anahtar "sıradaki" olarak eklenir (ajan ikisini de kabul eder) → API yeni anahtarla imzalamaya geçer → yeni anahtar kalıcı olur, eskisi silinir. Ajan yeniden başlarsa iş kaldığı aşamadan sürer |
| **KEK** | Dört göz + `ANAHTARI YENİLE <kısa ad>` onayı; ön koşul son 26 saatte geçerli yedek. Yeni KEK üretilir → API yeni değerleri onunla mühürler, tüm mühürlü değerleri yeniden mühürler (kaldığı yerden sürer, amaç başına sayım) ve silme defterini yeni anahtarla yeniden zincirler → eski KEK geçmişe emekli edilir (yalnız açmak için) → yeni KEK geçerli olur. E-postadaki bağlantıların imzaları 90 gün eski anahtarla da doğrulanır. Rotasyon öncesi bir yedek geri yüklenirse değerler emekli anahtarla açılır ve saatlik tarama onları yeni KEK'e taşır |

### 5.5 Servisler ve loglar
- Container tablosu: durum, yeniden başlama sayısı, CPU/RAM.
- **Yeniden başlat:** yalnız api, web, valkey ve caddy için. Postgres yalnız bakım modunda yeniden başlatılabilir.
- Canlı log akışı: SSE, süzgeç, duraklat; sunucuda redaksiyonlu.
- Bakım modu: ziyaretçiye 503 bakım sayfası, yöneticilere erişim açık.
- Disk temizliği: eski imajlar, eski geçici yedekler.

### 5.6 Tanılama
- Host özeti: OS, çekirdek, uptime, saat senkronu, Docker sürümü, log rotasyonu, swap.
- **Sertleştirme denetimi (O7, Sistem → Sertleştirme):** ajan işi `hardening.audit` + API'nin kendi kontrolleri. Her
  kontrol `pass / warn / fail / skip` sonucu ve tr/en/az düzeltme önerisiyle gösterilir (kontrol kimliği sabittir;
  metinler `packages/i18n` içinde `system.hardening.check.<id>`). Denetim her gün kendiliğinden çalışır (sistem işi);
  önceki çalıştırmada başarısız olmayan her yeni `fail` bütün operatörlere `OPS_HARDENING_FAILED` bildirimiyle gider.
  Kontroller:
  - dosyalar: `secrets/` altında dosyalar 0600, dizinler 0700, sahibi root;
  - ağ: yalnız caddy 80/443 yayınlar; hostta 80/443/SSH dışında dinleyen genel port yoktur; socket-proxy politikası
    sürüm şablonuyla aynıdır;
  - container'lar: salt-okur kök dosya sistemi, yetenek yok, `no-new-privileges`, mümkün olanlar root olmayan
    kullanıcıyla;
  - imajlar: digest ile sabitlenmiş, imzalı sürüm manifestiyle eşleşiyor;
  - TLS kipi, sertifikanın kalan günü, HSTS;
  - yedek: son yedeğin yaşı (26 sa uyarı, 48 sa hata), son başarılı tatbikat 91 günden genç, uzak kopya yapılandırılmış
    ve güncel;
  - anahtarlar: KEK geçmişi okunuyor ve güncel KEK ile mühürlü, yarım kalmış rotasyon yok; KEK ve geçmişinin sunucu
    dışında saklandığını bir yönetici onaylar (onay kid + geçmiş özetine bağlıdır, rotasyondan sonra yeniden istenir);
    silme defteri doğrulanıyor;
  - erişim: MFA politikası açık, MFA'sız operatör yok, kurulum jetonu harcanmış, dört göz politikası;
  - artıklar: geri yükleme/güncelleme öncesi saklanan birimler (7 günden eski = hata), saklama süresini aşan anahtar
    veya parola kopyası, KEK rotasyonlarının 30 günden eski defter kopyaları;
  - host: saat (sürüm sitesinin `Date` başlığına göre 5 sn uyarı, 60 sn hata; NTP), disk boşluğu (%20 uyarı, %10 hata),
    ajan sürümü = sürüm, güncellemeden kalan bekleyen `hostActionRequired`;
  - SSH root girişi, parola ile giriş ve güvenlik duvarı: ajan container içinden göremediği için bu host bilgilerini
    `sudo ultra audit` toplar ve işe verir (8 günden eski bilgiler kullanılmaz). SSH ayarları panelden değiştirilmez
    (kendini kilitleme riski); yalnız öneri gösterilir.
  - Denetim işi önce saklama kurallarını uygular (`PruneState`): `config.apply` anlık görüntüleri sertifika anahtarını
    artık kopyalamaz, sertifika deposuna başvuru (`custom.key.storeref`) tutar; eski kopyalar silinir; DB parolası
    anlık görüntüleri rotasyon sonuçlanınca silinir; silme defterinin `.pre-` kopyaları 30 gün sonra (en yenisi kalır)
    API tarafından silinir. Hepsi audit'lidir.
- **Tanılama paketi:** zip; destek talebine eklenebilir. Sürümler, sağlık, son 20 işin günlüğü, container durumları,
  redaksiyonlu yapılandırma, 30 günlük audit özeti (yalnız eylem sayıları) ve son sertleştirme sonucu içerir. Sıkı
  redaksiyon: `secrets/` altındaki her değer, anahtar/parola/jeton desenleri, e-posta adresleri, kimlikler ve
  veritabanındaki kişi ve kullanıcı adları çıkarılır; veritabanı içeriği ve yedek asla girmez. Panelden indirilir ya da
  `sudo ultra diag` ile üretilir.
- **Acil erişim kaydı (break-glass):** `ultra admin reset-mfa` gibi host CLI işlemleri `ops_break_glass` tablosuna
  yazılır; diğer operatörlere `OPS_BREAK_GLASS` bildirimi gider ve kayıt Sertleştirme sayfasında görünür.

### 5.7 İş merkezi
Tüm sistem işleri listelenir: adımlar, canlı log, süre, başlatan kişi, gerekçe. Panel kapansa da işler sürer. Bildirim modülüyle "iş bitti / başarısız" bildirimi gelir.

### 5.8 İçe aktarma (rdl-sis) — O9
`/panel/admin/system/import`. rdl-sis verisinin göç aracıyla (`tools/migrate-rdlsis`, imaj `MIGRATE_IMAGE`) panelden
aktarılması; ayrıntılı akış [goc.md](goc.md) §9.
- **Kaynak:** PostgreSQL bağlantısı (TLS, isteğe bağlı CA) ya da yüklenen pg_dump. Bağlantı testi salt-okunurluğu ve
  yazma reddini doğrular, rdl-sis şema sürümünü (V1–V20) bildirir; SMTP ayarları isteğe bağlı alınır, MAW elle girilir.
- **Ön denetim:** Ultra Flyway sürümü, katalog kurulu mu, hedef boş mu / sürdürülebilir önceki çalıştırma var mı;
  Ultra'da veri varsa uyarı.
- **Plan:** geri alınan tek transaction'da kuru çalıştırma; varlık sayımları, önem derecesine göre sorunlar, kod eşleme
  açıkları (panelde karara bağlanır), fark raporu. Onay için `UNEXPLAINED = 0`.
- **Onay ve göç:** dört göz (K30) + MFA + yazılı onay; göç öncesi otomatik yedek (§7), bakım modu, iş merkezinde
  faz faz ilerleme; ajan ya da API yeniden başlarsa aynı onayla sürdürülür.
- **Rapor ve geri alma:** sayımlar, sorunlar (Ultra kayıtlarına bağlantılı), fark CSV'si, eski URL yönlendirmeleri, MAW
  taban çizgisi, davet edilen hesaplar; "Bu göçü geri al" göç öncesi yedeğe, yedeğin bitiş anına (`targetTime`) dört gözle döner.
- **Sırlar:** kaynak parolası ve oturum anahtarı KEK ile ayrı amaçla (`ops-import-source`) mühürlenir; parola anlık
  görüntüden sonra, oturum anahtarı oturum kapanınca silinir.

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

**Uygulama (O5, 2026-12-04).** Ayrıntılar: [agent-protocol.md §5.4, §9](agent-protocol.md), [infra/release/README.md](../../infra/release/README.md).

- **Manifest ve doğrulama.** Ajan, `rdlultra.release/v1` manifestini `ULTRA_RELEASES_URL/channels/<kanal>.json` adresinden
  (`.sigstore.json` ile) ya da `/opt/rdlultra/updates/` dizinindeki çevrimdışı paketten okur. İmza, kurulumun
  `config/cosign.pub` anahtarıyla doğrulanır. Manifest `transparencyLog: true` diyorsa saydamlık kaydı da denetlenir.
  Doğrulanmayan manifest önbelleğe alınmaz ve panelde gösterilmez.
- **İmajlar.** İmajlar yalnız imzalı özetle (digest) çekilir; çekilen imaj bu özeti taşımıyorsa iş durur. Çevrimdışı
  paketteki imajlar `docker load` ile yüklenir; imaj kimlikleri imzalı manifestle karşılaştırılır. Doğrulanmamış hiçbir
  imaj çalıştırılmaz.
- **Panel.** Sistem → Güncellemeler sayfası:
  - kanal (`stable`/`lts`) ve uygunluk (N-1 → N, `minFromVersion`);
  - değişiklik ve migration notları (okurun dilinde) ile ön kontroller;
  - "Şimdi güncelle" ve "Bakım penceresinde güncelle". Pencere haftalık tanımlanır ve kurumun saat diliminde
    çalışır; varsayılanı Pazar 03:00, 2 saattir. Başlamadan önce iptal edilebilir;
  - isteğe bağlı otomatik yama güncellemesi;
  - geçmiş ve 7 günlük geri alma.
  Genel bakışta "Bekleyen güncelleme" kartı yer alır. Günlük denetimi API zamanlayıcısı yapar; yeni sürüm bildirimi
  (`OPS_UPDATE_AVAILABLE`) her sürüm için bir kez gönderilir.
- **Akış.** Adımlar:
  1. ön kontroller;
  2. imajlar;
  3. yeni ajanın sürüm provası;
  4. güncelleme öncesi yedek;
  5. migration provası: yedekten atılabilir veritabanı açılır, yeni API zamanlanmış işler kapalı olarak çalışır;
  6. bakım modu;
  7. veritabanı biriminin soğuk kopyası;
  8. yapılandırma ve imaj sabitlemeleri atomik olarak değiştirilir, servisler yeniden oluşturulur;
  9. sağlık kapısı: API readiness, `/actuator/health/signin` (sentetik giriş yolu), web, örnek public sayfa;
  10. bakım kapalı;
  11. gerekiyorsa ajan devri.

  Her aşama diske yazılır; ajan yeniden başlarsa iş kaldığı aşamadan sonuçlandırılır: kritik aşamada geri dönülür,
  sağlık kapısı geçildiyse ileri tamamlanır.
- **Hata.** Başarısızlıkta geri dönüş onaysız ve otomatiktir (K30 istisnası): önceki imajlar ve yapılandırma ile
  güncelleme öncesi veri geri gelir. İş `ROLLED_BACK` olur; tanılama paketi eklenir ve tüm operatörlere bildirim gider.
- **Elle geri alma.** Yalnız son başarılı güncellemeden önceki sürüme, 7 gün içinde yapılabilir. Şunları gerektirir:
  yazılı onay `GERİ AL <kısa ad>`, gerekçe, MFA ve ikinci bir yöneticinin onayı (K30).
- **Ajanın kendini güncellemesi.** Ajan önce yeni ajan imajını prova eder. Sonra ayrık bir yardımcı konteyner
  `ultra-agent` servisini yeni imajla yeniden oluşturur. Yeni ajan kendini doğrularsa iş tamamlanır; doğrulamazsa
  yardımcı eski ajanı geri koyar ve iş `agent_not_updated` uyarısıyla biter. Yedek (backup) imajı diğer imajlar gibi
  değiştirilir.
- **Socket proxy.** Ajan, Docker soketini tutan docker-socket-proxy'yi hiçbir zaman değiştirmez. Sürüm onun politikasını
  ya da imajını değiştiriyorsa sonuçta `hostActionRequired` görünür; bu durumda sunucuda `install.sh` yeniden
  çalıştırılır.
- **Acil durum yolu.** `infra/upgrade/upgrade.sh` acil durum yolu olarak kalır (K33).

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

**`ultra` komutu** (hostta, yalnız root; ajanın root'a ait yerel soketi üzerinden ajanla aynı işlem listesini
kullanır; panel ve API kapalıyken de çalışır):

```
ultra status | logs <servis> | backup -r "gerekçe" | backups
ultra restore <ts|latest> [--time T] -r "gerekçe"     # PITR; api/web kapalıyken de çalışır
ultra update [--version V] | rollback | maintenance on|off
ultra admin reset-mfa <e-posta> -r "gerekçe"          # kilitlenen yönetici; audit'e "break-glass" olarak yazılır
ultra audit                                           # sertleştirme denetimi (host bilgileriyle)
ultra diag                                            # tanılama paketi
ultra export-migration -o paket.ultra -r "gerekçe"    # taşınma paketi (parola sorulur)
ultra config show | apply FILE
```

- Yıkıcı komutlar yazılı onay ister (`GERİ YÜKLE`, `IMPORT` gibi; betiklerde `--yes`). Dört göz gerektiren işlemler
  CLI'da `approvalMode: break-glass` ile çalışır; bu kip yalnız yerel soketten kabul edilir.
- `admin reset-mfa`: kullanıcının ikinci faktörü ve oturumları sıfırlanır, 24 saat geçerli tek kullanımlık kayıt jetonu
  üretilir. Jeton CLI'da üretilir ve yalnız bir kez gösterilir; ajana yalnız SHA-256 özeti gider. Audit olayı
  `ops.break_glass.mfa_reset` ve `ops_break_glass` kaydı aynı veritabanı işleminde yazılır; API diğer operatörleri
  bildirimle uyarır.

**Taşınma paketi** (`paket.ultra`, agent-protocol §5.9):
- İçerik: tam yedek (yeni alınır); yapılandırma (`settings.json`, kurulum kimliği; etkin `ops_setting`, mühürlü sırlarıyla
  `app_setting`, `ops_backup_settings`, `ops_cert_state` veritabanıyla birlikte gelir); sırlar (`kek.b64`,
  `kek_history.json`, ajan HMAC anahtarı, DB/Valkey/S3 parolaları, yedek anahtarları, `secrets/certs/`,
  `config/caddy/tls/` ve `custom-ca-root.pem` dahil); KVKK silme defteri.
- Sırlar ayrı bir parolayla şifrelenir (PBKDF2-HMAC-SHA256 600 000 tur → AES-256-GCM akışı); manifest aynı paroladan
  türetilen anahtarla HMAC'lenir ve sürümleri, KEK kimliklerini ve her dosyanın SHA-256'sını taşır. Yanlış parola,
  değiştirilmiş paket ve izin verilmeyen sürüm ayrı hata kodlarıyla reddedilir.
- Panelde dört göz işlemidir (K30): MFA, `TAŞIMA PAKETİ <kurum kısa adı>` onayı, en az 12 karakterli parola. Parola
  istekle birlikte KEK ile mühürlenir, ikinci yönetici onaylayınca ajana verilir ve hemen silinir; audit'e ve günlüklere
  girmez. Paket sunucuda 24 saat indirilebilir.

**Sunucu taşıma:**
1. Eski sunucuda panelden (Sistem → Taşınma) ya da CLI'dan taşınma paketi oluşturulur ve indirilir.
2. Yeni sunucuda `sudo bash install.sh --restore paket.ultra [--domain yeni.alan.adi]` çalıştırılır. Parola terminalde
   sorulur (`--passphrase-file`, `--passphrase-stdin` de olur). Kurulum, paketin sürümünü kurar (`--version` ile aynı
   ana sürümün daha yenisi seçilebilir; farklı ana sürüm reddedilir). Paket ajanın doğrulanmış ikilisiyle açılır,
   `settings.json` `ultra config bootstrap`'tan önce yazılır, yığın başlatılır, `ultra migration import` veritabanını
   ve silme defterini geri yükler. İçe aktarma bu sunucunun WAL arşivini temizlediği için kurulum hemen ilk tam yedeği
   alır: zamana dönük geri yükleme bu yedekle başlar.
3. Alan adı değişiyorsa `--domain` verilir: ayarlar yeni sürüm olarak yazılır, panel bunu `import` kaynağıyla
   benimser; yeni adı kapsamayan özel sertifika varsa TLS kipi ACME'ye (e-posta varsa) ya da iç CA'ya döner.
4. Kurulum ve panel, eski sunucunun kapatılmasını ve DNS kaydının yeni sunucuya çevrilmesini hatırlatır.

**rdl-sis'ten geçiş:** göç aracı (`tools/migrate-rdlsis`) panelden çalıştırılabilir. Panelde "rdl-sis'ten içe aktar" sihirbazı bulunur. rdl-sis veritabanına **salt-okur** bağlantı bilgisi girilir; ardından `plan` (kuru çalıştırma) raporu gösterilir, onaylanınca `migrate` çalışır ve fark raporu indirilir. Göç aracı ajan tarafından ayrı bir container'da çalıştırılır.

---

## 9. Birden çok kurum: merkezî filo görünümü (isteğe bağlı)

Deploy Manager tek ekranda birçok kurumu yönetiyordu. Ultra'da her kurum kendi panelinde egemendir. Kurumlar arası görünüm için **K28** seçenekleri:

| Seçenek | Ne olur | Gizlilik |
|---|---|---|
| A. Yok | Her kurum kendi panelinden yönetilir | En yüksek |
| B. **Kalp atışı** (**seçildi — K28**) | Varsayılan açık, kurum panelden kapatabilir. Ajan merkezî filo panosuna günlük olarak yalnız şunları gönderir: sürüm, sağlık, sertifika bitişi, son yedek yaşı, disk doluluk oranı. **Kişisel veri yok.** Filo panosu yalnız görür, işlem yapamaz | Yüksek; kurum açıp kapatabilir |
| C. Kalp atışı + **süreli destek modu** | Kurum yöneticisi panelden "destek erişimi ver (24 saat, şu işlemler)" der. Tedarikçi o süre boyunca güncelleme, yedek ve tanılama işlemlerini filo panosundan tetikleyebilir. Her işlem kurumun audit'ine düşer; kurum erişimi istediği an kapatır | Orta; açık rıza ve süre sınırlı |

**Uygulama (O8, 2026-12-05).** B seçeneği uygulandı; C (destek modu) yapılmadı ve filo panosunda hiçbir işlem düğmesi yoktur.

- **Ne gönderilir:** sürüm, ajan sürümü, kanal ve bekleyen güncelleme var/yok; yedi servisin durumu (sabit liste);
  TLS modu ve sertifikanın kalan günü; son geçerli yedeğin yaşı (saat), son tatbikatın yaşı (gün), uzak kopya var/yok;
  disk doluluk yüzdesi; ayar sürümü; sertleştirme denetiminin geçti/uyarı/hata sayıları; açık rdl-sis içe aktarma
  oturumu var/yok; rastgele kurulum kimliği (UUIDv4) ve gönderim zamanı. Alan adı, IP, sunucu veya kurum adı, e-posta,
  kişi/kullanıcı sayısı, dosya yolu ve hata metni **yoktur**.
- **Şema:** tek dosya `agent/internal/heartbeat/schema/heartbeat.v1.json` (ajan ve pano gömülü kullanır, API jar'a
  paketler). Her nesne kapalı (`additionalProperties: false`), her alan zorunlu; dizgiler yalnız sabit listeden ya da
  üç sabit biçimden (UUID, zaman, sürüm), sayılar sınırlı tamsayı; dizi yok. Ajan yükü yalnız tipli yapılardan kurar,
  göndermeden önce şemaya ve kanonik bayt biçimine karşı doğrular; uymayanı göndermez (`refused`).
- **İmza:** kuruluma özel ed25519 anahtarı (`secrets/fleet_ed25519.key`, 0600; taşınma paketiyle taşınır). Pano
  anahtarı ilk temasta sabitler (TOFU); başka anahtar `409 key_mismatch`.
- **Gönderim:** günde bir (rastgele kaydırmalı), dış ağa açılan tek seferlik konteyner üzerinden ve O3 giden vekil
  sunucusuyla (`proxy.httpProxy`). Hata sessizdir, 15 dakikadan başlayıp ikiye katlanan aralıkla yeniden denenir.
  Uç nokta `ULTRA_HEARTBEAT_URL` (kurulum parametresi; panelde salt okunur: yönetici oturumu yükü başka yere
  yönlendirememeli).
- **Kapatma:** Sistem → Filo bildirimi. Karar sürümlü altyapı ayarlarındaki `fleet.heartbeat` alanıdır; değişiklik
  `config.apply` ile uygulanan yeni bir ayar sürümüdür (MFA, yazılı gerekçe, audit `ops.heartbeat.enabled|disabled`).
  Diğer her ayar değişikliği ve geri dönüş etkin kararı aynen taşır, yani bir form ya da eski sürüme dönüş rızayı
  değiştiremez. O8 öncesi kurulumlarda eski panel ayarı (`ops_policy.heartbeat_enabled`) bir kez `system` kaynaklı
  sürüm olarak taşınır; o zamana kadar ajan hiçbir şey göndermez. Host'ta root `config/heartbeat.disabled` ile de
  kapatabilir.
- **Filo panosu:** ayrı imaj (`rdlultra/fleet`, kurum paketinde yok; `release.yml`'de imzalı ve özetle sabit),
  yalnız görüntüleme, operatör girişi (parola + TOTP), kurulum listesi, sorun süzgeçleri (sertifika, yedek, tatbikat,
  disk, sessiz kurulum, geride kalan sürüm, sağlıksız servis), kurulum geçmişi, yalnız panoda tutulan etiketler, hız
  sınırı, IP kaydı yok. Ayrıntı: [`fleet/README.md`](../../fleet/README.md), protokol: [agent-protocol §5.11, §9.12](agent-protocol.md).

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
- **O2 · Tek komut kurulum — kurulum betiği ve sihirbaz tamam (2026-12-04).** `infra/install/install.sh` yalnız önyükleme
  değerlerini yazar; Caddyfile ve ayar anahtarlarını ajanın üreticisi (`ultra config bootstrap`) üretir. Genişletilmiş sihirbaz
  (§4.2 "Uygulama"): taslak + kaldığı yerden devam, ROR/DNS/site/SMTP/MAW/uzak hedef testleri, bitiş bileti, özet, ilk yedek.
  Panel: `/setup` adımları (tr/en/az). **Doğrulanmadı:** temiz Ubuntu 24.04 VM'de "15 dakikada kurulum" kabulü (laboratuvar
  iç içe konteynerdir), sihirbazın tarayıcıdan uçtan uca kullanımı (laboratuvar API üzerinden yürüdü), logo yükleme.
- **O3 · Ayarlar DB'de — tamam (2026-12-04).** Ayrıntı §3 "Uygulama", §5.2.
  - **Ajan:** `config.current`, `config.render`, `config.apply` (render → validate (`caddy validate` + `compose config`) →
    write (önce anlık görüntü) → yalnız etkilenen servisleri yeniden oluştur → sağlık kapısı + site yoklaması → hata olursa
    dosyaları geri koy, `ROLLED_BACK`; ajan yeniden başlarsa kalınan aşamadan geri döner), `ultra config bootstrap`.
    Şablonlar ajan imajında (`/usr/share/rdlultra/templates`), güncelleme yeni sürümün şablonlarıyla aynı `settings.json`'dan üretir.
  - **API:** V29 (`ops_setting`, `app_setting` + geçmiş, `setup_draft`); `AppSettings` (e-posta, MAW, genel; sırlar KEK ile
    mühürlü, sürüm değişince istemciler yeniden kurulur); `/api/v1/admin/ops/config*`, `/settings/app*`; `/api/v1/setup/**`
    sihirbaz uçları; audit `ops.config.*`, `settings.*`, `setup.*`.
  - **Panel:** Sistem → Yapılandırma (altyapı formu, fark önizleme, uygula, geçmiş/geri dön, dışa/içe aktarma, uygulama
    ayarları kartları ve testleri), kurulum sihirbazı adımları.
  - **Doğrulandı** (iç içe Ubuntu 24.04 + Docker Engine 29.1; gerçek `install.sh` ile temiz kurulum: yerel kayıt defterinden
    özetle çekilen, atılabilir anahtarla `sign-image.sh`/`sign-manifest.sh` ile imzalanmış 0.2.0; 65/66 denetim geçti):
    - kurulum: `settings.json` sürüm 0 (`bootstrap`), `ultra.env`'de sır ve uygulama ayarı yok; yeniden çalıştırma
      Caddyfile, `settings.json`, sırlar ve ayar anahtarlarını bayt düzeyinde değiştirmedi;
    - sihirbaz (API üzerinden): yanlış token 403; taslak yeni oturumda kaldığı yerden geldi; site `ultra.lab.test` +
      `internal` TLS `config.apply` (köken `setup`) ile ~8 sn'de uygulandı, alan adı Caddy yerel CA sertifikasıyla 200 verdi;
      mailpit üzerinden test e-postası (taslakta mühürlü parola ile), yanlış port `smtp_connect_failed`; MAW saplaması
      sağlık + şema 1 tamam, yanlış anahtar `maw_unauthorized`; MinIO'ya yaz-oku testi; tamamlama → yedek politikası
      (03:15, 20 gün) yeni ayar sürümü olarak uygulandı, `ultra.env` güncellendi; token harcandı, taslak silindi;
      bitiş biletiyle özet ve tek seferlik ilk yedek (ikincisi 409); SMTP parolası/MAW anahtarı DB'de düz metin değil;
    - panel: alan adı değişikliği önizlemesi Caddyfile ve `ultra.env` farkını ve yalnız `caddy` servisini gösterdi;
      gerekçesiz uygulama 422; eski önizleme özeti `config_conflict`; uygulama 8 sn, API yeniden başlamadı, genel taban
      adres siteyi izledi;
    - **yanlış TLS ayarı** (ACME, erişilemeyen CA dizini): önizleme geçerli, uygulamada sağlık kapısı düştü (TLS
      el sıkışması başarısız), iş 73 sn'de onaysız `ROLLED_BACK` (neden `health_gate_failed`), sürüm `ROLLED_BACK`,
      etkin sürüm değişmedi, Caddyfile/`settings.json`/`ultra.env` öncekiyle bayt düzeyinde aynı, site 200;
    - geçmişten geri dönüş (sürüm 3'e) yeni sürüm olarak uygulandı (`source = revert`);
    - uygulama ayarları: SMTP göndericisi değiştirildi → bir davet e-postası yeni göndericiyle gitti; MAW anahtarı
      değiştirildi → çalışan MAW istemcisi hemen yeni anahtarı kullandı (yanlış anahtar hemen 502); api/web yeniden
      başlamadı; geçmişte, audit'te ve api/ajan günlüklerinde sır yok;
    - `.rdlpack` dışa aktarmada sır yok; içe aktarma çözümlemesi `secrets_not_included` uyarısı verdi, değiştirilmiş paket
      `pack_checksum_invalid`;
    - O5 güncellemesi 0.2.0 → 0.3.0 (96 sn): Caddyfile, `ultra.env` ayar anahtarları ve `settings.json` aynı kaldı, sapma
      yok, uygulama ayarları korundu.

    Laboratuvar bulguları düzeltildi: `caddy validate` `tls internal` için yazılabilir `/data` ister (ajan doğrulama kabı
    artık `/data` ve `/config` için tmpfs kullanır; uyarı satırları ayrıntıdan çıkarıldı); sihirbazda kurum, kurulum adresiyle
    (`https://<ip>`) oluşunca taban adres siteyi izlemiyordu; geri dönen sürüm genel `rolled_back` yerine nedeni kaydeder.
    Tek başarısız denetim sınama sırasından kaynaklandı (son SMTP testi bilerek yanlış porttu; özet en son testi gösterir).
  - **Doğrulanmadı:** gerçek Let's Encrypt ile `acme` modu (laboratuvarda dış DNS yok; ACME yolu yalnız başarısızlık ve geri
    dönüş için denendi), `external` modu arkasında gerçek bir WAF, kaynak limiti değişikliğinin birden çok servisi yeniden
    oluşturması (birim testinde), sihirbazın tarayıcıdan kullanımı.
- **O4 · Yedek paneli — tamam (2026-12-04).** Ajan: `backup.restore` (PITR; bakım → durdur → mevcut veri etiketli yeni
  birimlere **kopyalanır**, silinmez → şifre çözülerek birime akıtılır → WAL hedefe kadar oynatılır → nesneler → başlat →
  sağlık kapısı → bakım kapalı; hata olursa saklanan birimler geri konur ve iş `ROLLED_BACK` olur; ajan yeniden başlarsa
  aynı geri dönüş kalınan aşamadan yapılır), `backup.verify` + `drill: true` (atılabilir veritabanına geri yükleme tatbikatı:
  RTO, RPO, şema sürümü, sayımlar), `backup.offsite` (S3/SFTP, sabitlenmiş rclone, yapılandırma stdin ile, kimlik bilgileri
  yalnız imzalı iş isteğinde ve bellekte; yaz-oku testi; uzak saklama süresi), `backup.download` (yalnız şifreli yedeğin
  tar akışı). API: tatbikat takvimi (varsayılan 91 gün, kapatılabilir), gece uzak kopya (zamanlayıcı), sistem işleri
  (`origin`, V27), uzak hedef ayarları (kimlik bilgileri KEK ile mühürlü, hiç gösterilmez), tek kullanımlık 15 dakikalık
  indirme bağlantısı (MFA + gerekçe, isteyen kullanıcıya bağlı, audit'li), geri yükleme onay ifadesi
  (`GERİ YÜKLE <kısa ad>`), geri yükleme sonrası işlerin benimsenmesi, KVKK silme defteri (veritabanı ve yedek dışında,
  HMAC zincirli dosya; geri yüklemeden sonra yeniden uygulanır). Panel: Sistem → Yedekler. `restore.sh` acil durum yolu
  olarak kalır (K33). Ayrıntılar: [agent-protocol.md §5.3, §9](agent-protocol.md).
  **Doğrulandı** (iç içe Ubuntu 24.04 + Docker Engine 29.1, `compose.prod.yaml` ile gerçek yığın, yerel imajlar): panel
  API'si üzerinden yedek → yedekten sonra yazılan satırlar → dört göz onaylı PITR geri yükleme (hedeften önceki satır var,
  sonraki yok; 600 000 satırlık tablo dahil); geri yükleme 60 sn (ajan), API 63 sn sonra yeniden hizmette; nesne deposu
  okunamadığında otomatik geri dönüş (`ROLLED_BACK`, yığın sağlıklı); tatbikat RTO 6 sn, RPO 78 sn (hedef 2 sa / 15 dk);
  zamanlanmış tatbikat ve gece uzak kopyası sistem işi olarak; MinIO (S3) ve SFTP'ye kopya + yaz-oku testi, yanlış
  parola ve farklı ana makine anahtarı reddedilir, kimlik bilgisi iş günlüğünde/hata metninde yok; indirme bağlantısı bir
  kez çalışır, başka yönetici 403, ikinci kullanım 404, 15 dakika sonra 404, indirilen dosya kimlikle çözülür; yedekten
  sonra silinen kişi geri yüklemeden sonra yeniden silinmiş (defter: "1 erasure re-applied").
  **Doğrulanmadı:** gerçek bulut S3/HTTPS uç noktası (laboratuvarda `http://` MinIO, `ULTRA_OFFSITE_ALLOW_HTTP`), büyük
  (> 1 GB) veritabanında süreler, imzalı sürüm imajlarıyla (digest) aynı akış; WAL arşivi hâlâ şifresiz ve uzak kopyaya
  gitmez (yalnız temel yedekler).
- **O5 · Güncelleme — tamam (2026-12-04).** Uygulama özeti §6 sonundadır.
  - **Ajan:** `update.check`, `update.run` ve `update.rollback` uygulandı. Ayrıca:
    - `ultra updates` / `ultra update` CLI komutları;
    - `ultra-agent release verify` (release CI aynı imzalı manifesti bununla denetler);
    - aşamaların diske yazılması ve yeniden başlamada sürdürme (Resume);
    - ajan devri.
  - **API:**
    - V28 (`ops_update_settings`, `ops_update_schedule`);
    - günlük denetim, bakım penceresi, otomatik yama güncellemesi (zamanlayıcı, ShedLock);
    - `/api/v1/admin/ops/updates*` uç noktaları;
    - dört göz onaylı geri alma (`GERİ AL <kısa ad>`);
    - `OPS_UPDATE_AVAILABLE` bildirimi; `update.*` sonuçları tüm operatörlere gider;
    - sentetik giriş sağlık grubu `/actuator/health/signin`;
    - veriyi geri getiren geri dönüşten sonra işlerin benimsenmesi (`origin: adopted`).
  - **Panel:** Sistem → Güncellemeler ve Genel bakış kartı "Bekleyen güncelleme" (tr/en/az).
  - **Doğrulandı.** Ortam:
    - iç içe Ubuntu 24.04 + Docker Engine 29.1, `compose.prod.yaml` ile gerçek yığın;
    - imajlar yerel kayıt defterinden imzalı özetle çekildi;
    - manifestler gerçek `sign-manifest.sh` + cosign v3.1.4 ve atılabilir bir anahtarla imzalandı;
    - sürüm sitesi `http://` üzerinden sunuldu (laboratuvara özgü `ULTRA_RELEASES_ALLOW_HTTP`);
    - N sürümü (0.3.0) depoda olmayan, yalnız laboratuvara özgü bir migration taşıdı.

    Sonuçlar (hepsi panel API'si üzerinden):
    - 0.2.0 → 0.3.0 güncellemesi 93 sn sürdü; prova, sağlık kapısı ve ajan devri başarılı oldu, veri korundu;
    - dört göz onaylı elle geri alma 0.2.0'a döndü; laboratuvar tablosu silindi, veri korundu, iş benimsendi;
    - bilerek bozuk 0.3.1 sürümünde migration provası geçti, sağlık kapısı `/actuator/health/signin` noktasında düştü.
      İş onaysız `ROLLED_BACK` oldu; önceki imajlar ve veri döndü, tanılama paketi eklendi, iki operatöre bildirim
      gitti;
    - değiştirilmiş kanal manifesti (`signature_invalid`) reddedildi;
    - yanlış imaj özeti (`image_pull_failed`) reddedildi; yığına dokunulmadı;
    - değiştirilmiş çevrimdışı paket geçersiz listelendi;
    - güncellemenin kritik aşamasında ajan yeniden başlatıldı; iş kaldığı aşamadan geri döndü, yeniden denemede
      güncelleme başarılı oldu;
    - çevrimdışı paketle 0.3.0 → 0.3.2 güncellemesi yapıldı; imaj kimlikleri doğrulandı ve ajan güncellendi.
  - **Doğrulanmadı:**
    - gerçek GitHub release akışı (`release.yml` yalnız actionlint ile denetlendi) ve `transparencyLog: true` ile Rekor
      kaydı;
    - containerd imaj deposunda üretilmiş çevrimdışı paket. Laboratuvar paketi aynı yerleşimde, klasik depo
      config özetleriyle üretildi;
    - socket-proxy politikasını değiştiren bir sürüm (`hostActionRequired` yalnız birim testinde);
    - bakım penceresinin gerçek saatte tetiklenmesi (zamanlayıcı mantığı entegrasyon testinde).
- **O6 · Sertifika ve sırlar — tamam (2026-12-05).** Ayrıntı: §5.3, §5.4, [agent-protocol.md §5.6, §5.7, §9](agent-protocol.md).
  - **Ajan:**
    - `cert.upload` (zincir + anahtar; neden kodlu doğrulama: `key_mismatch`, `cert_expired`, `cert_not_yet_valid`,
      `san_mismatch`, `key_weak`, `key_encrypted`, `chain_order` …; uyarılar `expires_soon`, `chain_untrusted`). Anahtar
      `secrets/certs/<sha256>/key.pem` (0600, PKCS8) olarak yalnız hostta durur;
    - `tls.mode: custom` ile `config.apply` anahtarı ve zinciri yönetilen çıktı olarak yazar (`caddy/tls/custom.key`
      0600): anlık görüntü, geri dönüş ve sağlık kapısı kapsamında;
    - `cert.status` sorgusu (sunulan sertifika ad başına, kalan gün, ACME yenilemesi takıldı mı: 20 günden az);
    - `secret.rotate`:
      - `db`: `ALTER ROLE` → sır dosyaları → api yeniden başlatma + sağlık kapısı; hata olursa dosyalar, rol
        parolası ve api geri alınır (`ROLLED_BACK`);
      - `agent`: iki anahtarlı örtüşme (sonraki anahtar dosyası, API yeni anahtarla imzalayınca terfi);
      - `kek`: üret → API'nin yeniden mühürlemesi → terfi (eski anahtar yeni KEK ile mühürlü geçmişe) → onay.
      Her aşama diske yazılır; ajan yeniden başlarsa kaldığı yerden sürer.
  - **API:**
    - mühürlü değerlerde KEK anahtar kimliği başlığı (`0x52 0x4B 0x01` + 4 baytlık kid; başlıksız eski değerler açılmaya devam eder);
    - anahtar halkası (current/next/retired) `app.security.kek-dir` dosyalarından ≤ 2 sn'de yeniden okunur;
    - amaç başına sayımlı, sürdürülebilir ve idempotent yeniden mühürleme;
    - silme defterinin yeni KEK ile yeniden zincirlenmesi (`.pre-` kopyası kalır);
    - HMAC belirteçleri için 90 günlük geçiş süresi;
    - geri yüklenen eski değerleri yeni KEK'e taşıyan süpürme;
    - günlük sertifika denetimi: 30/14/7/1 gün eşiklerinde yöneticilere tekilleştirilmiş bildirim, takılan ACME
      yenilemesi için ayrı bildirim (`ops_cert_state`, V30);
    - SMTP/MAW için son rotasyon tarihleri;
    - audit: `ops.cert.*`, `ops.secret.rotate`.
    KEK rotasyonu dört göz + MFA + `ANAHTARI YENİLE <kısa ad>` onay ifadesiyle yapılır.
  - **Panel:** Sistem → Sertifikalar, Sistem → Sırlar (tr/en/az).
  - **Doğrulandı.** Ortam: iç içe Ubuntu 24.04 + Docker Engine; gerçek `install.sh` ile imzalı 0.2.0 kurulumu; yerel kayıt
    defteri; mailpit, MinIO ve MAW saplaması. 88/88 denetim geçti (hepsi panel API'si üzerinden):
    - sertifika:
      - durum ajan üzerinden sorgulandı;
      - uyuşmayan anahtar, süresi geçmiş sertifika ve yanlış SAN reddedildi;
      - geçerli yükleme kabul edildi (`expires_soon` uyarısı); yanıtta anahtar yok;
      - `custom` uygulaması sağlık kapısını geçti, site yüklenen parmak iziyle 200 verdi;
      - doğrulamayı geçen ama sağlık kapısını bozan sertifika (bilinmeyen CA, `chain_untrusted`) ~65 sn'de onaysız
        `ROLLED_BACK` oldu; önceki sertifika sunuldu, sapma yok;
      - 7 gün eşiği bildirimi iki yöneticiye birer kez gitti;
      - anahtar `pg_dump`'ta, kap günlüklerinde ve dışa aktarmada yok;
    - DB parolası:
      - rotasyon 26 sn'de tamamlandı; üç projeksiyon yeni parolayı taşıdı;
      - PostgreSQL ağ üzerinden yeni parolayı kabul etti, eskisini reddetti;
      - parola günlüklerde yok;
      - `ALTER ROLE` sonrası zorlanan hata (api yeniden başladıktan sonra sağlık kapısı düştü) → `ROLLED_BACK`;
        dosyalar ve rol parolası önceki değere döndü, panel sağlıklı;
    - ajan anahtarı: `staged` aşamasında ajan yeniden başlatıldı, rotasyon yine başarılı oldu; eski anahtar sonraki
      ajan yeniden başlatmasında artık geçerli değil;
    - KEK (iki ardışık rotasyon):
      - kısa ad olmadan istek 422 aldı; isteyen kişi onaylayamadı (403);
      - yeniden mühürleme sırasında ajan yeniden başlatıldı, iş kaldığı yerden sürüp başarılı oldu;
      - amaç başına sayımlar raporlandı (`unreadable` 0); bütün mühürlü değerler yeni kid altında;
      - geçmiş iki emekli kid taşıyor;
      - SMTP, MAW, uzak hedef ve MFA girişi çalıştı;
      - yaşayan kişinin eski audit yükleri okundu; silinmiş kişininki okunmadı;
      - defter yeniden zincirlendi ve doğrulandı;
    - geri yükleme: iki rotasyon önceki KEK ile alınmış yedek (PITR, silmeden önceye) 61 sn'de geri yüklendi:
      - eski audit yükleri geçmişteki emekli anahtarla okundu;
      - defter silmeyi yeniden uyguladı (`reapplied: 1`);
      - süpürme 108 sn içinde bütün değerleri güncel KEK'e taşıdı;
      - defter doğrulandı, MFA girişi çalıştı.
  - **Laboratuvar bulguları düzeltildi:**
    - sertifika bildirimi olayı işlem dışında yayınlanıyordu (`@ApplicationModuleListener` hiç tetiklenmiyordu);
    - Windows geliştirme ortamında defterin yeniden zincirlenmesi atomik taşımada `AccessDenied` veriyordu (yerinde
      yazma yedeği eklendi);
    - `install.sh` KEK ve ajan anahtarı rotasyon dosyalarını (`APP_KEK_NEXT_BASE64`, `APP_KEK_HISTORY`,
      `ULTRA_AGENT_HMAC_KEY_NEXT`) api'ye yansıtmıyordu.
  - **Doğrulanmadı:**
    - gerçek bir CA'dan alınmış sertifika ve gerçek Let's Encrypt yenilemesinin takılması (takılma yalnız sahte
      durumla, entegrasyon testinde denendi);
    - 30/14/1 gün eşikleri gerçek saatte (birim ve entegrasyon testinde);
    - harici veritabanında DB rotasyonu (K31: desteklenmez, ön denetim reddeder);
    - büyük veride yeniden mühürleme süresi.
  - **O7 için not (O7'de kapatıldı):** `config.apply` anlık görüntüleri özel anahtarın bir kopyasını tutuyordu; defterin
    `.pre-` kopyaları birikiyordu. Saklama süreleri artık O7 budamasıyla uygulanıyor.
- **O7 · Tanılama ve CLI — tamam (2026-12-05).** Ayrıntı: §5.6, §8, [agent-protocol.md §5.8, §5.9, §9.10](agent-protocol.md).
  - **Ajan:**
    - `hardening.audit`: önce saklama budaması yapılır, ardından kontroller çalışır. Budanan O6 artıkları:
      - `config.apply` anahtar kopyaları (yalnız `custom.key.storeref` kalır);
      - `secret/<iş>` DB parolası anlık görüntüleri.
    - Kontroller: dosya izinleri, yayınlanan portlar, soket vekil politikası, kap sertleştirmesi, imaj pin/imza,
      TLS/HSTS, yedek tazeliği/tatbikat/uzak kopya, KEK geçmişi, saklanan veri birimleri, saat/NTP, disk, ajan sürümü,
      `hostActionRequired`.
    - Host olguları (dinleyen portlar, güvenlik duvarı, SSH, NTP) yalnız root `ultra audit` ile toplanır.
    - `hardening.latest` sorgusu; `diag.bundle` sıkı redaksiyonla.
    - `admin.reset_mfa` (`cliOnly`): break-glass satırı ve audit kaydı sıfırlamayla aynı DB işleminde yazılır.
    - `migration.export`: dört göz; PBKDF2 + AES-256-GCM akışı; HMAC'li manifest; paket yedeğin `pgdata/`
      dizinini de taşır.
    - `migration.import` ve `migration.status`; CLI'da `ultra migration verify|unpack|import`.
  - **API (V31):**
    - `ops_job.secret_sealed`: taşıma parolası onaya kadar mühürlü tutulur, gönderilince silinir.
    - `ops_break_glass` ve `ops_hardening_run` / `ops_hardening_ack` tabloları.
    - `HardeningService`, API'nin kendi kontrolleriyle: MFA'sız yönetici, MFA politikası, kurulum belirteci, dört göz,
      uzak yedek, KEK'in sunucu dışı kopyası (yönetici onayı `currentKid:historySha256` konusuna bağlı), silme
      defteri, defter kopyaları.
    - Günlük denetim (04:40) ve yalnız yeni FAIL'ler için `OPS_HARDENING_FAILED` bildirimi.
    - Break-glass satırları için diğer yöneticilere `OPS_BREAK_GLASS` bildirimi (hedef kişi hariç).
    - Defter `.pre-*` kopyalarının budanması: 30 gün; en yenisi her zaman kalır.
    - Taşınmış ayarların benimsenmesi (`ops.config.adopted`).
    - `MigrationOpsService`: MFA, onay ifadesi `TAŞIMA PAKETİ <kısa ad>`, en az 12 karakterlik parola.
  - **Kurulum:** `install.sh --restore paket.ultra [--passphrase-file F | --passphrase-stdin] [--domain D]`.
    - Paket önce bakılır: yapı, şema, sürüm ve alan adı.
    - Ana sürüm farkı reddedilir; sürüm, paketin sürümüne sabitlenir.
    - Parola apt'den önce okunur.
    - Sıra: `ultra migration unpack` (`settings.json`, bootstrap'tan önce) → stack → `ultra migration import` → bu
      sunucunun ilk tam yedeği.
    - Yanlış parola ve değiştirilmiş/bozuk paket çıkış kodu 5 ile reddedilir; hostta hiçbir şey bırakılmaz.
    - Özet, eski sunucuyu kapatmayı ve DNS'i değiştirmeyi hatırlatır.
  - **Panel:** Sistem → Sertleştirme, Sistem → Taşınma, Tanılama paketi indirme (tr/en/az).
  - **Doğrulandı.** Ortam: iç içe Ubuntu 24.04 + Docker Engine 29; gerçek `install.sh` ile imzalı 0.2.0 kurulumu.
    Önce O6 başlangıç durumu kuruldu (sihirbaz, ikinci yönetici, özel sertifika, KEK rotasyonu: 65/65 denetim geçti). O7 denetimleri: A tarafında 51, B tarafında 19; hepsi geçti. Yalnız tanılama adımı bir kez yeniden koşuldu: düzenek önceki koşunun zip dosyasını silmiyordu.
    Ardından:
    - sertleştirme (19 denetim):
      - `ultra audit` CLI kaynağıyla kaydedildi;
      - temiz kurulumda 23 pass / 2 warn / 2 fail. Fail'ler laboratuvarın gerçek bulguları: iç içe hostta güvenlik
        duvarı yok ve açık portlar var (`host_ports`); O6 eşik testinin kısa ömürlü özel sertifikası (`tls`).
      - `db_password` 0644 ve caddy'de fazladan `127.0.0.1:18080` portu → FAIL + düzeltme önerisi; ikisi "yeni
        FAIL" olarak raporlandı;
      - `OPS_HARDENING_FAILED` iki yöneticiye birer kez gitti;
      - saklanan veri birimi WARN verdi (7 günden genç);
      - düzeltmeden sonra üçü pass; KEK sunucu dışı kopya onayı warn'ı pass'e çevirdi.
    - budama: yerleştirilen O6 anahtar kopyası ve DB parolası anlık görüntüsü artık olarak listelendi, denetimin
      saklama adımında silindi, `snapshot_leftovers` pass.
    - tanılama (panel ve `ultra diag`, 44 dosya):
      - KEK, DB parolası, ajan anahtarı, SMTP parolası ve MAW anahtarı yok;
      - e-posta adresi yok, kişi/kullanıcı adı yok;
      - sürüm, sağlık, kaplar, sertleştirme, audit özeti, iş günlükleri ve redakte yapılandırma var.
    - api/web durdurulmuşken (CLI):
      - `ultra status` çalıştı;
      - `ultra backup` başarılı oldu;
      - `ultra restore <ts> --time T` PITR 51 sn'de T anına döndü (işaret tablosunda yalnız T'den önceki satır);
      - `ultra admin reset-mfa` tek kullanımlık kayıt belirteci verdi. Break-glass audit kaydı ve satırı yazıldı;
        belirteç DB'de ve günlükte yok;
      - yönetici yeni doğrulayıcı kaydetti, MFA girişi çalıştı;
      - diğer yöneticiye `OPS_BREAK_GLASS` gitti.
    - taşıma paketi (A, KEK rotasyonundan sonra, özel sertifikayla):
      - dört göz uygulandı: isteyen onaylayamadı (403);
      - panelden indirildi (12,7 MB, `pgdata/` dahil; sha256 eşleşti);
      - parola audit'te, iş kaydında ve günlüklerde yok; mühürlü kopya silindi;
      - manifestte sır yok;
      - `ultra migration verify`: doğru parola kabul edildi; yanlış parola çıkış kodu 4, değiştirilmiş paket 5.
    - yeni sunucu B (A kapatılıp silindi; boş hosta `install.sh --restore`, 19/19):
      - yanlış parola ve değiştirilmiş paket rc 5 ile reddedildi, hostta hiçbir şey bırakılmadı;
      - geri yükleme 111 sn sürdü ve bu sunucunun ilk tam yedeğini aldı; özet eski sunucuyu kapatmayı ve DNS'i hatırlatıyor;
      - aynı parola ve doğrulayıcıyla MFA girişi çalıştı; KEK ve KEK geçmişi aynı;
      - kişiler aynı; yaşayan kişinin eski audit yükleri okundu, silinmiş kişininki okunmadı;
      - SMTP mühürlü parolayla, MAW mühürlü anahtarla çalıştı;
      - taşınan özel sertifika sunuldu (parmak izi aynı);
      - defter doğrulandı (aynı kayıt sayısı);
      - ayar sürümü aynı, sapma yok; taşınma durumu içe aktarmayı gösteriyor;
      - B'de sertleştirme: 21 pass / 1 warn / 2 fail. `backup_fresh` pass; `tls` laboratuvar sertifikası nedeniyle fail;
        `restore_drill` fail, çünkü yeni sunucuda henüz tatbikat yok (panel bunu önerir);
      - kurulum sihirbazı çıkmıyor.
  - **Laboratuvar bulguları düzeltildi:**
    - paket yedeğin yalnız üst düzey dosyalarını taşıyordu; `pgdata/` (fiziksel taban yedek + WAL) eksikti ve B'de
      geri yükleme ön denetimi düşüyordu. Artık paketleniyor ve açılıyor (birim testi: açılan yedek MANIFEST'e göre
      doğrulanıyor);
    - `install.sh`: gerçek boyutlu pakette `tar -tf | head` errexit + pipefail altında SIGPIPE (141) ile duruyordu;
    - `install.sh`: bozuk tar `tar_entries_safe`'i geçip genel bir hatayla duruyordu; artık "değiştirilmiş veya bozuk"
      iletisi ve çıkış kodu 5 veriliyor (ikisine de kurulum testi eklendi);
    - CLI umask 077 ile çalıştığından açılan yedek 0700/0600 kalıyordu; geri yükleme (grup 70) `pgdata/` dizinini
      okuyamıyordu. Kipler artık açıkça 0750/0640 (umask 077 altında birim testi);
    - içe aktarma WAL arşivini temizlediği için B ilk gece yedeğine kadar korumasızdı; `install.sh` artık içe
      aktarmadan hemen sonra ilk tam yedeği alıyor;
    - laboratuvar düzeneği: `valkey` yalnız iç ağda olduğundan Docker yayınlanan portunu yok sayıyordu; port bozma
      testi caddy'ye fazladan bir eşlemeyle yapıldı.
  - **Doğrulanmadı:**
    - alan adı değişikliğiyle taşınma (yalnız Go birim testinde; laboratuvar özel sertifikayı sunabilmek için aynı
      adı kullandı);
    - 7 günden eski saklanan birimin FAIL'e dönmesi (Docker'ın bildirdiği oluşturma zamanı geriye alınamadığı için
      laboratuvarda yaşlandırılamadı; birim testinde);
    - büyük paketin tarayıcıdan indirilmesi (panel yanıtı bellekte tutuyor);
    - gerçek iki ayrı makine: B, A'nın silinmesinden sonra aynı iç içe hosta kuruldu (kayıt defteri ve servisler
      ortak).
- O9 (rdl-sis içe aktarma sihirbazı): tamamlandı (§5.8, goc.md §9, agent-protocol §5.10 / §9.11).
  - **Kod:** panel "Sistem → İçe aktarma" (kaynak PG bağlantısı veya yüklenen pg_dump → test → anlık görüntü → plan +
    kod eşleme → dört göz onayı → göç → rapor → geri alma → kapatma), API `/api/v1/admin/ops/import/**`
    (`ops.import.*` denetim kayıtları, `platform.ops.manage`), ajanın kapalı listedeki `import.upload/source/plan/
    migrate/cleanup` işleri, `migrate` imajı (`release.yml`'de imzalı ve özetle sabitlenmiş, çevrimdışı pakette,
    `install.sh` `MIGRATE_IMAGE`'ı yazıyor), V32 göçü.
  - **Kapılar:** API JUnit 205 test (0 hata, 1 atlanan; ModularityTests 4/4, RealAgentContractTest 4/4, OpsImportTest);
    ajan gofmt/vet temiz, `go test -race` tüm paketler ok; göç aracı 21 test; web i18n (tr=en=az=5943), lint,
    typecheck, 52 test, `rdlultra/web:verify` derlemesi; shellcheck 0; actionlint 0; kurulum testleri 51/0.
  - **Laboratuvar (2026-12-05, iç içe Ubuntu + Docker, gerçek `install.sh`, yerel kayıt defteri, tek kullanımlık
    cosign anahtarı, imzalı 0.2.0 sürümü — beş imaj dahil `migrate`; laboratuvara özel API yaması yok):**
    106/106 denetim. Fixture'lı rdl-sis PostgreSQL 15'i (V1–V20, SMTP ayarı, `rdl_ro` rolü) kaynak alındı:
    - test: süper kullanıcı uyarısı, yanlış parola `source_auth_failed`, salt okunur rol temiz, şema V1–V20 destekli,
      kaynak değişmedi;
    - anlık görüntü şifreli (RDLSNAP1, açık metinde ad/e-posta yok), parola anlık görüntüden sonra silindi
      (denetimli); rdl-sis SMTP'si `import` kaynağıyla benimsendi;
    - plan: Uzman/Specialist kod açıkları onayı engelledi, bilinmeyen kod 422, kararlar → yeniden plan
      UNEXPLAINED = 0 (23 satır), rapor paketi indirildi;
    - dört göz: yanlış onay sözcüğü 422, aynı kişi 403, onay bekleyen oturumda kod eşleme 409;
    - göç: yedek, bakım modu ve araç aşamaları iş adımı; sayımlar planla ve Ultra satırlarıyla eşit (kişi 7, birim 8,
      yayın 5, CV kaydı 8); Ayşe'nin UUID'si ve MAW anahtarı, `Əli Həsənov`, Uzman → `tr:specialist`, 3 DOI;
      `/about` → 308; MAW taban çizgisi 4; G2 parola kuralı; 54 sorun (37'si Ultra kaydına bağlı);
    - kesinti: araç kapsayıcısı başlar başlamaz ajan SIGKILL ile öldürüldü → ilk iş `interrupted`, yetim araç
      kapsayıcısı kaldırıldı; zamanlayıcı aynı onayla devam işini gönderdi; devam sırasında API yeniden başlatıldı;
      devam işi doğrulanmış göç öncesi yedeği yeniden kullandı (backup SKIPPED) ve bitti; varlık başına satırlar
      planla eşit;
    - yeniden çalıştırma: Ultra'da düzenlenen kişi ezilmedi (CONFLICT), rdl-sis'teki diğer değişiklik uygulandı;
      ikinci çalıştırma hiçbir satır yazmadı, tablo sayıları aynı;
    - geri alma: göç öncesi yedeğe, yedeğin bitiş anına dört gözle geri yükleme; aktarılan kişiler, eşleme
      satırları ve eski URL yönlendirmeleri gitti; oturum `ROLLED_BACK`, yeniden göç `session_closed` ile reddedildi;
    - kesilip devam ettirilmiş bir göçün geri alınması (3. oturum): rdl-sis'teki değişiklik geri alındı
      (`Həsənova → Həsənli → Həsənova`), geri yüklenen satırlarda "kesildi" görünen ilk işe devam edilmedi
      (geri yüklemeden sonra yeni göç işi 0), oturum `ROLLED_BACK`;
    - üç kaynak parolası (süper kullanıcı, salt okunur, SMTP) Ultra veritabanı dökümünde, kapsayıcı günlüklerinde ve
      `/opt/rdlultra` altındaki dosyalarda yok; kapatma mühürlü sırları sildi, temizlik oturum dizinini kaldırdı.
  - **Laboratuvar bulguları düzeltildi:**
    - `.dockerignore`'daki `**/target`, aracın `net.rdlultra.migrate.target` paketini dışlıyordu; `migrate` imajı
      derlenmiyordu (istisna eklendi);
    - `Set.of(...).contains(null)` oturum durumunu hesaplarken NPE atıyordu;
    - rdl-sis gönderen adresi saklamıyor; SMTP benimsenirken `from` boş kalıp 422 dönüyordu. Artık `smtpFrom`
      alanı, e-posta biçimindeki rdl-sis kullanıcı adı veya mevcut gönderen kullanılıyor;
    - geri alma `targetTime` vermeden geri yüklüyordu; WAL sonuna kadar oynatıldığı için göç geri geliyordu. Rapor
      artık yedeğin bitişini (`rollback.targetTime`) veriyor ve panel bunu gönderiyor;
    - kesilip devam ettirilen bir göç geri alındığında, geri yüklenen veritabanında ilk iş "kesildi" görünüyordu ve
      zamanlayıcı geri yükleme işi benimsenmeden önce ona devam ederek aktarımı yeniden uyguluyordu. Ajanın iş
      listesinde kesilen işten sonra bir geri yükleme/güncelleme varsa artık devam edilmiyor (elle devam 409
      `import_restored_since`);
    - aynı durumda geri yüklenen satırlardaki son iş sonuçsuz (yedek kimliği yok) olduğundan benimsenen geri yükleme
      oturuma bağlanamıyor ve oturum `MIGRATE_FAILED` kalıyordu; onaydan sonra istenen geri yükleme artık oturumu
      `ROLLED_BACK` yapıyor.
  - **Doğrulanmadı:** TLS `verify-full` kaynak bağlantısı (laboratuvar kaynağı TLS kullanmadı); panel arayüzü
    tarayıcıda tıklanarak (laboratuvar API üzerinden sürüldü); büyük (GB ölçeğinde) döküm yüklemesi.
- **O8 · Filo — tamam (2026-12-05).** Ayrıntı: §9 "Uygulama", [agent-protocol.md §5.11, §9.12](agent-protocol.md),
  [`fleet/README.md`](../../fleet/README.md).
  - **Kod:** ortak şema `agent/internal/heartbeat/schema/heartbeat.v1.json` (ajan, pano ve API aynı dosyayı aynı
    küçük JSON Schema alt kümesiyle doğrular); ajan göndericisi (tipli yapılar → şema + kanonik bayt denetimi →
    ed25519 imza → egress ağında tek seferlik curl konteyneri, O3 vekil ayarı; günlük + rastgele kaydırma, sessiz geri
    çekilme, son gönderim kaydı); karar `fleet.heartbeat` ayar alanında (`config.apply`, diğer uygulamalar kararı
    taşır, O8 öncesi kurulumlar için `system` kaynaklı aktarım, V33); API `GET/PUT /api/v1/admin/ops/heartbeat`
    (audit `ops.heartbeat.enabled|disabled`, eski `PUT policy heartbeatEnabled` → `422 heartbeat_setting_moved`);
    panel Sistem → Filo bildirimi (anahtar, gönderilen JSON'un kendisi, son gönderim, salt okunur uç nokta; tr/en/az);
    filo panosu `ultra-fleet` (ayrı imaj, `release.yml`'de imzalı ve özetle sabit, `fleet-image.txt`; compose
    örneği, README).
  - **Kapılar:** API JUnit 211 test (0 hata, 1 atlanan; ModularityTests 4/4, RealAgentContractTest 4/4 — gerçek
    ajanın yük baytları ortak şemaya uyuyor, HeartbeatSchemaTest 5, FleetHeartbeatPanelTest 3); ajan gofmt/vet temiz,
    `go test -race` 240+ test (heartbeat 6, fleet 12 + cmd, ops içinde kişisel veri tohumlu yük testi, proxy/imza/TOFU,
    opt-out ve geri çekilme testleri); göç aracı 21 test; web i18n (tr=en=az=6070), lint, typecheck, 59 test,
    `rdlultra/web:verify` derlemesi; shellcheck 0; actionlint 0; kurulum testleri 51/0.
  - **Laboratuvar (2026-12-05, iç içe Ubuntu + Docker, gerçek `install.sh`, imzalı 0.2.0, sihirbazla kurulmuş
    kurum verisi; pano konteynerde, adı yalnız laboratuvar vekil sunucusu üzerinden çözülüyor):** 46/46 O8 denetimi
    (sihirbazla 73/73):
    - taze kurulumda karar açık (`settings.json` `fleet.heartbeat: true`), panel uç noktayı salt okunur, yükü bayt
      olarak gösterdi; API şema denetimi geçerli; yükte alan adı, IP, e-posta, kurum/kişi adı yok;
    - vekil ayarlanmadan ilk gönderim `failed unreachable` (curl 6) olarak kaydedildi, bildirim yok, geri çekilme
      planlandı; panodaki veri boş;
    - `proxy.httpProxy` `config.apply` ile uygulandıktan 40 sn sonra pano `202` verdi; vekil günlüğünde
      `POST fleet.lab.test:8090 /v1/heartbeat 202`; pano anahtarı sabitledi;
    - panelin son yükü panonun sakladığı kayıtla bayt bayt aynı (SHA-256 eşit); panonun tüm verisinde ve günlüğünde
      alan adı, sunucu IP'si, istemci adresi, yönetici e-postası, kurum adı, kısa ad, SMTP parolası yok;
    - operatör girişi (parola + TOTP; yanlış parola 401), liste, kurulum geçmişi, yalnız panoda tutulan etiket,
      CSRF'siz etiket 403;
    - kapatma: gerekçesiz 422; gerekçeyle yeni ayar sürümü, audit `ops.heartbeat.disabled` (gerekçe ve
      `[true, false]`); 200 sn boyunca pano ve vekil günlüğünde yeni kayıt yok; pano kurulumu "sessiz" süzgecinde
      gösterdi; açma: audit `ops.heartbeat.enabled`, gönderim yeniden başladı, süzgeç temizlendi;
    - pano: imzasız 401, bilinen kimliğe yabancı anahtar 409 `key_mismatch`, imzadan sonra değişen gövde 401, 1 saat
      eski zaman 401, kimlik uyuşmazlığı 400, imzası doğru ama fazladan alan / iç içe fazladan alan / serbest metin /
      kanonik olmayan bayt 400 `schema_invalid`, tekrar 409 `replay`; sertifikası 5 gün kalan sentetik kurulum
      "sertifika" süzgecinde, laboratuvar kurulumu değil; `ultra-fleet forget` çalışırken uygulandı.
  - **Laboratuvar bulguları düzeltildi:**
    - kurulum sırasında ajan 24 saatlik aralıkla başlayıp ilk denemeyi ~6 dk sonraya planlamıştı; aralık 1 dakikaya
      düşürülünce plan korunuyordu. Artık geçerli aralığın üretebileceğinden ileri bir plan hemen yenileniyor (test
      eklendi);
    - audit kaydında önceki değer metin (`"true"`), yeni değer mantıksal değerdi; ikisi de mantıksal.
  - **Doğrulanmadı:** gerçek `https://fleet.rdlultra.net` uç noktası ve TLS önündeki Caddy (laboratuvar panosu düz
    http, `ULTRA_HEARTBEAT_ALLOW_HTTP`); `https` uç noktaya CONNECT ile vekil üzerinden gönderim (yalnız düz http
    vekil yolu); 24 saatlik gerçek ritim (laboratuvar 1 dk); O8 öncesi bir kurulumun `system` aktarımı (yalnız API
    testinde); panel ekranının tarayıcıda tıklanması (laboratuvar API üzerinden sürüldü); TLS `acme` modunda
    `certDaysLeft` (laboratuvar `internal`, değer `null`).

**O serisi durumu (2026-12-05):** O1–O9 kodu, API'si, paneli ve laboratuvar doğrulaması tamam. O1 maddesindeki
"panel ekranları yapılıyor" notu eskidir: Genel bakış, Servisler/Loglar, İş merkezi ve Onaylar ekranları
`apps/web/app/[locale]/panel/admin/system/` altındadır. Açık kalanlar her fazın "Doğrulanmadı" maddeleridir: temiz
Ubuntu VM'de 15 dakikada kurulum (O2), gerçek iki makineyle taşınma (O7), TLS `verify-full` kaynak (O9), gerçek
filo uç noktası ve `https` vekil yolu (O8), panel akışlarının tarayıcıdan uçtan uca kullanımı; K28 C seçeneği
(destek modu) bilinçli olarak yapılmadı.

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
