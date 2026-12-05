#!/usr/bin/env bash
# RDL Ultra — one-command installer (plan O2, docs/spec/kurulum-yonetimi.md §4).
#
#   curl -fsSLo install.sh https://get.<distribution-domain>/install.sh && sha256sum -c install.sh.sha256 \
#     && sudo bash install.sh --domain arastirma.example.edu.tr --email bilgiislem@example.edu.tr
#
# Idempotent and re-runnable: every step checks the real state first; secrets are generated once and never
# overwritten (write-ahead, BUG-050); an interrupted run is completed by running the same command again.
# Images run only after their signature/digest is verified (K29). OS security updates via unattended-upgrades (K34).
#
# Options
#   --domain NAME            public host name (Let's Encrypt). Without it: https://<server-ip>, self-signed, warning
#   --email ADDR             ACME account e-mail (required with --domain)
#   --http-proxy URL         outbound proxy for apt, Docker and the release download
#   --channel stable|lts     release channel (default stable)
#   --version X.Y.Z          pin a release instead of the channel's current one
#   --registry HOST/PATH     image registry or mirror for RDL Ultra images (default ghcr.io/rdlultra)
#   --cosign-key FILE        release signing public key (default: the key embedded in this script)
#   --release-manifest FILE  use a local signed release manifest (FILE + FILE.sigstore.json) instead of downloading
#   --offline-bundle FILE    air-gapped install from a release bundle (.tar[.gz]: release.json, release.json.sigstore.json,
#                            images.tar, cosign-linux-<arch>, optional trusted_root.json; see infra/release/README.md)
#   --restore FILE           move an installation here from a migration package of another server (O7, §8): verifies
#                            it (passphrase, HMAC, checksums, version policy), restores secrets, settings, certificates,
#                            the database and the erasure ledger. Release: the package's version unless --version is
#                            given (same major version, not older). With --domain the site moves to a new name.
#   --passphrase-file FILE   package passphrase from the first line of FILE (default: asked on the terminal)
#   --passphrase-stdin       package passphrase from the first line of standard input
#   --dry-run                preflight checks and the plan only; changes nothing (does not need root)
#   --yes                    do not ask for confirmation
#   -h | --help
set -Eeuo pipefail
umask 077

INSTALLER_VERSION=0.2.0
ULTRA_HOME=/opt/rdlultra
PROJECT=rdlultra
DEFAULT_REGISTRY=ghcr.io/rdlultra
RELEASES_URL=${ULTRA_RELEASES_URL:-https://get.rdlultra.net}
ACME_DIRECTORY=https://acme-v02.api.letsencrypt.org/directory
COSIGN_VERSION=v3.1.4
# shellcheck disable=SC2034 # read indirectly by install_cosign
COSIGN_SHA256_amd64=424e2c97d0b45fd7a6b608a87f090f35633f4c23ece5f092d48bba11aaf4bbfa
# shellcheck disable=SC2034
COSIGN_SHA256_arm64=ade83b7aac62e131cacfe96d958948b2150cc9efec46a570a2649b8e27dedad2
DOCKER_GPG_FINGERPRINT=9DC858229FC7DD38854AE2D88D81803C0EBFCD88
# Release signing public key (cosign, PEM). Filled in by the release pipeline (O5); until then use --cosign-key.
ULTRA_COSIGN_PUBKEY=''
MIN_RAM_KB=$((3500 * 1024))       # "4 GB" machines report ~3.8 GiB
REC_RAM_KB=$((7500 * 1024))
MIN_DISK_BYTES=$((38 * 1000 * 1000 * 1000))
MIN_FREE_BYTES=$((10 * 1000 * 1000 * 1000))
REC_FREE_BYTES=$((20 * 1000 * 1000 * 1000))
HEALTH_TIMEOUT=${ULTRA_HEALTH_TIMEOUT:-900}

DOMAIN='' EMAIL='' HTTP_PROXY_URL='' CHANNEL=stable VERSION_PIN='' REGISTRY='' COSIGN_KEY=''
RELEASE_MANIFEST='' OFFLINE_BUNDLE='' RESTORE_PKG='' DRY_RUN=0 ASSUME_YES=0
PASS_FILE='' PASS_STDIN=0 RESTORE_PASS='' RESTORE_VERSION='' RESTORE_DOMAIN='' RESTORE_DONE=0

# ------------------------------------------------------------------------------------------------ output
if [[ "${LC_ALL:-${LC_CTYPE:-${LANG:-}}}" =~ [Uu][Tt][Ff]-?8 ]]; then
  S_OK='✓' S_WARN='⚠' S_FAIL='✗' S_INFO='•'
else
  S_OK='[ok]' S_WARN='[!!]' S_FAIL='[XX]' S_INFO='[..]'
fi
N_FAIL=0 N_WARN=0
ok()   { printf '  %s %s\n' "$S_OK" "$1"; }
warn() { printf '  %s %s\n' "$S_WARN" "$1"; [[ -n "${2:-}" ]] && printf '      → %s\n' "$2"; N_WARN=$((N_WARN + 1)); }
fail() { printf '  %s %s\n' "$S_FAIL" "$1"; [[ -n "${2:-}" ]] && printf '      → %s\n' "$2"; N_FAIL=$((N_FAIL + 1)); }
info() { printf '  %s %s\n' "$S_INFO" "$1"; }
step() { printf '\n==> %s\n' "$1"; }
die()  { printf '\n%s %s\n' "$S_FAIL" "$1" >&2; [[ -n "${2:-}" ]] && printf '  → %s\n' "$2" >&2; exit "${3:-1}"; }
# shellcheck disable=SC2154 # rc is assigned inside the trap string
trap 'rc=$?; if [[ $BASHPID == "$$" ]]; then printf "\n%s installer stopped at line %s (exit %s). Nothing is lost: fix the cause and run the same command again.\n" "$S_FAIL" "$LINENO" "$rc" >&2; fi' ERR

usage() { sed -n '2,/^set -Eeuo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'; }

# ------------------------------------------------------------------------------------------------ arguments
parse_args() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --domain) DOMAIN=${2:?--domain needs a value}; shift 2 ;;
      --email) EMAIL=${2:?--email needs a value}; shift 2 ;;
      --http-proxy) HTTP_PROXY_URL=${2:?--http-proxy needs a value}; shift 2 ;;
      --channel) CHANNEL=${2:?--channel needs a value}; shift 2 ;;
      --version) VERSION_PIN=${2:?--version needs a value}; shift 2 ;;
      --registry) REGISTRY=${2:?--registry needs a value}; shift 2 ;;
      --cosign-key) COSIGN_KEY=${2:?--cosign-key needs a file}; shift 2 ;;
      --release-manifest) RELEASE_MANIFEST=${2:?--release-manifest needs a file}; shift 2 ;;
      --offline-bundle) OFFLINE_BUNDLE=${2:?--offline-bundle needs a file}; shift 2 ;;
      --restore) RESTORE_PKG=${2:?--restore needs a file}; shift 2 ;;
      --passphrase-file) PASS_FILE=${2:?--passphrase-file needs a file}; shift 2 ;;
      --passphrase-stdin) PASS_STDIN=1; shift ;;
      --dry-run|--preflight-only) DRY_RUN=1; shift ;;
      --yes|-y) ASSUME_YES=1; shift ;;
      -h|--help) usage; exit 0 ;;
      *) die "unknown option: $1" "see --help" 2 ;;
    esac
  done
}

# ------------------------------------------------------------------------------------------------ helpers
have() { command -v "$1" >/dev/null 2>&1; }
human() { awk -v b="$1" 'BEGIN { split("B KB MB GB TB", u); i = 1; while (b >= 1000 && i < 5) { b /= 1000; i++ } printf "%.1f %s", b, u[i] }'; }
# shellcheck source=/dev/null
os_field() { (. /etc/os-release 2>/dev/null; eval "printf '%s' \"\${$1:-}\""); }
arch() {
  case "$(uname -m)" in x86_64|amd64) echo amd64 ;; aarch64|arm64) echo arm64 ;; *) uname -m ;; esac
}
primary_ipv4() {
  local ip=''
  if have ip; then ip=$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for (i = 1; i < NF; i++) if ($i == "src") print $(i + 1)}' | head -n1); fi
  [[ -n "$ip" ]] || ip=$(hostname -I 2>/dev/null | awk '{print $1}')
  printf '%s' "$ip"
}
local_ipv4s() {
  if have ip; then ip -4 -o addr show 2>/dev/null | awk '{split($4, a, "/"); print a[1]}'; else hostname -I 2>/dev/null | tr ' ' '\n'; fi
}

# listening TCP/UDP ports from /proc (no ss/netstat dependency)
port_listening() { # proto port
  local hex files
  hex=$(printf '%04X' "$2")
  if [[ "$1" == tcp ]]; then files="/proc/net/tcp /proc/net/tcp6"; else files="/proc/net/udp /proc/net/udp6"; fi
  # shellcheck disable=SC2086
  awk -v p=":$hex" -v proto="$1" 'FNR > 1 { split($2, a, ":"); if (":" a[length(a)] == p && (proto == "udp" || $4 == "0A")) found = 1 } END { exit !found }' $files 2>/dev/null
}

reach() { # url → http code, or "tcp" when only a TCP connect was possible, or empty when unreachable
  local url=$1 host
  if have curl; then
    curl -sS -o /dev/null -m 10 -w '%{http_code}' "$url" 2>/dev/null || true
    return
  fi
  host=${url#https://}; host=${host%%/*}
  if timeout 6 bash -c "exec 3<>/dev/tcp/$host/443" 2>/dev/null; then echo tcp; fi
}

write_file() { # path mode content — atomic, final mode applied before content
  local path=$1 mode=$2 dir tmp
  dir=$(dirname "$path")
  tmp=$(mktemp "$dir/.$(basename "$path").tmp-XXXXXX")
  chmod "$mode" "$tmp"
  printf '%s' "$3" > "$tmp"
  sync "$tmp" 2>/dev/null || true
  mv -f "$tmp" "$path"
}

write_secret() { # path content — 0600 from creation (umask 077 + mktemp 0600), same directory, rename; never /tmp
  local path=$1 dir tmp
  dir=$(dirname "$path")
  case "$dir" in /tmp|/tmp/*|/var/tmp|/var/tmp/*|/dev/shm|/dev/shm/*) die "refusing to write a secret under $dir" ;; esac
  tmp=$(umask 077 && mktemp "$dir/.$(basename "$path").tmp-XXXXXX")
  printf '%s' "$2" > "$tmp"
  sync "$tmp" 2>/dev/null || true
  mv -f "$tmp" "$path"
}

ensure_secret() { # name generator… — write-ahead: generated once, persisted before anything uses it
  local f="$ULTRA_HOME/secrets/$1"; shift
  have openssl || die "openssl is required to generate secrets"
  if [[ -s "$f" ]]; then info "secret $(basename "$f") exists (kept)"; return; fi
  local v; v=$("$@") || die "could not generate secret $(basename "$f")"
  [[ -n "$v" ]] || die "could not generate secret $(basename "$f")"
  write_secret "$f" "$v"
  ok "secret $(basename "$f") generated"
}
gen_b64_32() { openssl rand -base64 32 | tr -d '\n'; }
gen_hex_32() { openssl rand -hex 32 | tr -d '\n'; }
gen_alnum() { # bounded: never loops forever if the random source fails
  local s='' _
  for _ in 1 2 3 4 5 6 7 8; do
    [[ ${#s} -lt $1 ]] || break
    s+=$(openssl rand -base64 64 | tr -dc 'A-Za-z0-9') || return 1
  done
  [[ ${#s} -ge $1 ]] || return 1
  printf '%s' "${s:0:$1}"
}
gen_alnum_32() { gen_alnum 32; }
gen_alnum_20_upper() { gen_alnum 40 | tr '[:lower:]' '[:upper:]' | cut -c1-20; }
gen_alnum_40() { gen_alnum 40; }
secret() { cat "$ULTRA_HOME/secrets/$1"; }

env_get() { [[ -f "$ULTRA_HOME/config/ultra.env" ]] && sed -n "s/^$1=//p" "$ULTRA_HOME/config/ultra.env" | tail -n1 || true; }

# tar_entries_safe <file>: no absolute paths, no "..", no links, no devices, bounded entry count
tar_entries_safe() {
  local f=$1 n=0 line type name
  while IFS= read -r line; do
    n=$((n + 1))
    type=${line:0:1}
    name=$(printf '%s' "$line" | awk '{ $1 = $2 = $3 = $4 = $5 = ""; sub(/^ +/, ""); print }')
    case "$type" in -|d) ;; *) echo "entry type '$type' not allowed: $name"; return 1 ;; esac
    case "/$name/" in */../*|//*) echo "unsafe path: $name"; return 1 ;; esac
    [[ "$name" != /* ]] || { echo "absolute path: $name"; return 1; }
  done < <(tar -tvf "$f" 2>/dev/null)
  [[ $n -gt 0 ]] || { echo "not a tar archive or empty"; return 1; }
  [[ $n -le 10000 ]] || { echo "too many entries ($n)"; return 1; }
}

# ------------------------------------------------------------------------------------------------ preflight
preflight() {
  step "Preflight checks"
  local id ver arch_ ram_kb disk_total disk_free target svc

  id=$(os_field ID) ver=$(os_field VERSION_ID)
  case "$id:$ver" in
    ubuntu:22.04|ubuntu:24.04|debian:12) ok "Operating system: $(os_field PRETTY_NAME)" ;;
    ubuntu:*|debian:*) fail "Operating system $(os_field PRETTY_NAME) is not supported" "use Ubuntu 22.04/24.04 LTS or Debian 12" ;;
    *) fail "Operating system '${id:-unknown} ${ver:-}' is not supported" "use Ubuntu 22.04/24.04 LTS or Debian 12" ;;
  esac
  arch_=$(arch)
  case "$arch_" in amd64|arm64) ok "CPU architecture: $arch_" ;; *) fail "CPU architecture $arch_ is not supported" "amd64 or arm64 required" ;; esac
  if [[ $EUID -eq 0 ]]; then ok "Running as root"
  elif [[ $DRY_RUN -eq 1 ]]; then warn "Not running as root (fine for --dry-run; some checks are limited)"
  else fail "Must run as root" "sudo bash install.sh …"; fi

  ram_kb=$(awk '/^MemTotal:/ {print $2}' /proc/meminfo 2>/dev/null || echo 0)
  if (( ram_kb < MIN_RAM_KB )); then fail "Memory: $(human $((ram_kb * 1024))) — at least 4 GB is required" "add memory to the server"
  elif (( ram_kb < REC_RAM_KB )); then warn "Memory: $(human $((ram_kb * 1024))) — 8 GB is recommended" "fine for a small institution; plan an upgrade for >2,000 people"
  else ok "Memory: $(human $((ram_kb * 1024)))"; fi
  if ! awk '/^SwapTotal:/ { exit !($2 > 0) }' /proc/meminfo 2>/dev/null; then
    warn "No swap configured" "a small swap file (2–4 GB) protects against out-of-memory kills"
  fi

  target=$ULTRA_HOME; while [[ ! -d "$target" ]]; do target=$(dirname "$target"); done
  read -r disk_total disk_free < <(df -P -B1 "$target" | awk 'NR == 2 {print $2, $4}')
  if (( disk_total < MIN_DISK_BYTES )); then fail "Disk at $target: $(human "$disk_total") — at least 40 GB is required" "give the server (or /opt) a larger disk"
  elif (( disk_free < MIN_FREE_BYTES )); then fail "Disk at $target: only $(human "$disk_free") free" "free at least 10 GB (20 GB recommended)"
  elif (( disk_free < REC_FREE_BYTES )); then warn "Disk at $target: $(human "$disk_free") free of $(human "$disk_total")" "20 GB free recommended; backups need roughly 2× the database size"
  else ok "Disk at $target: $(human "$disk_free") free of $(human "$disk_total")"; fi

  local existing=0 ours_running=0
  if [[ -f "$ULTRA_HOME/config/install-state" ]]; then
    existing=1
    info "Existing RDL Ultra installation found ($(sed -n 's/^version=//p' "$ULTRA_HOME/config/install-state")) — this run repairs/completes it; secrets and data are kept"
  elif [[ -d "$ULTRA_HOME/secrets" ]]; then
    existing=1
    info "Partial installation found in $ULTRA_HOME — this run completes it; existing secrets are kept"
  else
    ok "No previous installation in $ULTRA_HOME"
  fi
  if have docker && grep -q . < <(docker ps --filter "label=com.docker.compose.project=$PROJECT" --filter "label=com.docker.compose.service=caddy" -q 2>/dev/null); then
    ours_running=1
  fi

  for p in 80 443; do
    if port_listening tcp "$p"; then
      if (( ours_running )); then ok "Port $p/tcp is served by RDL Ultra (re-run)"
      else fail "Port $p/tcp is already in use" "stop the other web server (e.g. 'systemctl disable --now nginx apache2') or move it"; fi
    else ok "Port $p/tcp is free"; fi
  done
  if port_listening udp 443 && (( ! ours_running )); then warn "Port 443/udp is in use" "HTTP/3 will be unavailable; HTTPS still works"; fi

  if have timedatectl && [[ -d /run/systemd/system ]]; then
    if [[ "$(timedatectl show -p NTPSynchronized --value 2>/dev/null)" == yes ]]; then ok "Clock is synchronised (NTP)"
    else warn "Clock is not NTP-synchronised" "run 'timedatectl set-ntp true' — certificates, MFA codes and signed requests depend on correct time"; fi
  else
    warn "Clock synchronisation could not be checked (no systemd/timedatectl)" "make sure NTP (chrony/systemd-timesyncd) runs on the host"
  fi

  if have snap && snap list docker >/dev/null 2>&1 || [[ -e /snap/bin/docker ]]; then
    fail "Docker is installed as a snap package" "remove it ('snap remove docker'); the installer sets up Docker Engine from Docker's apt repository"
  elif have docker; then
    local dv; dv=$(docker version --format '{{.Server.Version}}' 2>/dev/null || true)
    if [[ -z "$dv" ]]; then warn "Docker is installed but the daemon is not reachable" "'systemctl start docker'; the installer will try"
    elif (( ${dv%%.*} < 24 )); then fail "Docker $dv is too old (24 or newer required)" "remove the distribution package ('apt remove docker.io') and re-run; the installer installs Docker Engine"
    elif ! docker compose version >/dev/null 2>&1; then fail "Docker $dv without the compose plugin" "'apt install docker-compose-plugin' (Docker repository) or remove docker.io and re-run"
    else ok "Docker $dv with compose plugin"; fi
  else
    ok "Docker not installed — will be installed from Docker's apt repository"
  fi

  case "$CHANNEL" in stable|lts) ok "Release channel: $CHANNEL${VERSION_PIN:+ (pinned $VERSION_PIN)}" ;; *) fail "Unknown channel '$CHANNEL'" "use --channel stable or --channel lts" ;; esac
  if [[ -n "$VERSION_PIN" && ! "$VERSION_PIN" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then fail "--version must look like 1.4.0"; fi

  if [[ -n "$COSIGN_KEY" ]]; then
    if [[ -r "$COSIGN_KEY" ]] && grep -q 'BEGIN PUBLIC KEY' "$COSIGN_KEY"; then ok "Release signing key: $COSIGN_KEY"
    else fail "--cosign-key $COSIGN_KEY is not a readable PEM public key"; fi
  elif [[ -n "$ULTRA_COSIGN_PUBKEY" ]]; then ok "Release signing key: embedded"
  else fail "No release signing key available" "pass --cosign-key FILE (images are never started without signature verification, K29)"; fi

  if [[ -n "$OFFLINE_BUNDLE" ]]; then
    local why
    if [[ ! -r "$OFFLINE_BUNDLE" ]]; then fail "Offline bundle $OFFLINE_BUNDLE is not readable"
    elif ! why=$(tar_entries_safe "$OFFLINE_BUNDLE"); then fail "Offline bundle rejected: $why"
    elif ! grep -qx 'release.json' < <(tar -tf "$OFFLINE_BUNDLE"); then fail "Offline bundle has no release.json"
    else ok "Offline bundle: $(basename "$OFFLINE_BUNDLE") ($(human "$(stat -c %s "$OFFLINE_BUNDLE")"))"; fi
  elif [[ -n "$RELEASE_MANIFEST" ]]; then
    if [[ -r "$RELEASE_MANIFEST" && -r "$RELEASE_MANIFEST.sigstore.json" ]]; then ok "Local release manifest: $RELEASE_MANIFEST"
    else fail "--release-manifest needs FILE and FILE.sigstore.json"; fi
  fi

  [[ -n "$HTTP_PROXY_URL" ]] && export http_proxy=$HTTP_PROXY_URL https_proxy=$HTTP_PROXY_URL HTTP_PROXY=$HTTP_PROXY_URL HTTPS_PROXY=$HTTP_PROXY_URL
  local reg_host code
  reg_host=${REGISTRY:-$DEFAULT_REGISTRY}; reg_host=${reg_host%%/*}
  if [[ -z "$OFFLINE_BUNDLE" ]]; then
    code=$(reach "https://$reg_host/v2/")
    case "$code" in 200|401|403|tcp) ok "Image registry $reg_host reachable${HTTP_PROXY_URL:+ via proxy}" ;;
      *) fail "Image registry $reg_host not reachable (${code:-no answer})" "allow outbound HTTPS to $reg_host, use --http-proxy, or install with --offline-bundle" ;; esac
    if [[ -z "$RELEASE_MANIFEST" ]]; then
      code=$(reach "$RELEASES_URL/")
      case "$code" in 2??|3??|401|403|404|tcp) ok "Release server ${RELEASES_URL#https://} reachable" ;;
        *) fail "Release server ${RELEASES_URL#https://} not reachable (${code:-no answer})" "allow outbound HTTPS or use --offline-bundle" ;; esac
    fi
    code=$(reach "https://download.docker.com/")
    case "$code" in 2??|3??|403|tcp) ok "Docker package repository reachable" ;;
      *) if have docker; then warn "download.docker.com not reachable" "only needed to install/upgrade Docker"; else fail "download.docker.com not reachable" "needed to install Docker Engine"; fi ;; esac
  else
    info "Offline install: registry and release server are not contacted"
  fi

  if [[ -n "$DOMAIN" ]]; then
    if [[ ! "$DOMAIN" =~ ^([a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\.)+[a-zA-Z]{2,63}$ ]]; then fail "--domain '$DOMAIN' is not a valid host name"; fi
    if [[ -z "$EMAIL" && -n "$RESTORE_PKG" ]]; then info "--domain without --email: the ACME e-mail of the restored settings is used"
    elif [[ -z "$EMAIL" ]]; then fail "--domain needs --email (ACME account and certificate expiry notices)"
    elif [[ ! "$EMAIL" =~ ^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$ ]]; then fail "--email '$EMAIL' is not an e-mail address"; fi
    code=$(reach "$ACME_DIRECTORY")
    case "$code" in 200|tcp) ok "Let's Encrypt (ACME) reachable" ;;
      *) fail "Let's Encrypt not reachable (${code:-no answer})" "allow outbound HTTPS to acme-v02.api.letsencrypt.org or use your own certificate later (panel → Domain & TLS)" ;; esac
    local resolved mine match=0 r
    resolved=$(getent ahostsv4 "$DOMAIN" 2>/dev/null | awk '{print $1}' | sort -u | tr '\n' ' ' || true)
    if [[ -z "$resolved" ]]; then
      fail "DNS: $DOMAIN has no A record" "create an A record pointing to this server's public IPv4 address, wait for it to propagate, re-run"
    else
      mine=$(local_ipv4s | tr '\n' ' ' || true)
      for r in $resolved; do [[ " $mine " == *" $r "* ]] && match=1; done
      if (( match )); then ok "DNS: $DOMAIN → $resolved(this server)"
      else warn "DNS: $DOMAIN → $resolved; this server's addresses are: ${mine:-unknown}" "fine behind NAT/a firewall that forwards 80/443 here; otherwise fix the A record before continuing"; fi
    fi
  elif [[ -n "$RESTORE_PKG" ]]; then
    if [[ -n "$RESTORE_DOMAIN" ]]; then
      info "the restored site keeps its name $RESTORE_DOMAIN: point its DNS A record to this server when you switch over"
    else
      info "the restored site has no domain: it answers on https://$(primary_ipv4 || echo '<server-ip>')"
    fi
  else
    warn "No --domain given" "the panel starts on https://$(primary_ipv4 || echo '<server-ip>') with a temporary self-signed certificate; set the domain later in the setup wizard"
    [[ -z "$EMAIL" ]] || info "--email is only used together with --domain"
  fi

  local note=''
  if (( existing )); then note=' — existing installation will be repaired/completed'; fi
  printf '\n  Summary: %d problem(s), %d warning(s)%s\n' "$N_FAIL" "$N_WARN" "$note"
}

# ------------------------------------------------------------------------------------------------ --restore
# First look at the package (before anything is installed): structure, manifest schema, source version and domain.
# The cryptographic verification (passphrase key check, manifest HMAC, checksums, version policy) is done by the
# verified agent binary in restore_unpack once the release is installed (agent-protocol §5.9).
check_restore_package() {
  step "Migration package"
  local f=$RESTORE_PKG why manifest first
  [[ -r "$f" && -f "$f" ]] || die "cannot read $f"
  if ! why=$(tar_entries_safe "$f"); then fail "package rejected: $why"; return; fi
  # tar lists a damaged archive up to the damage and then fails: the entries seen so far may all be safe
  tar -tf "$f" >/dev/null 2>&1 \
    || die "the migration package was modified or is damaged (nothing was changed): the archive cannot be read to the end" "copy it again from the old server and compare its sha256" 5
  ok "archive structure is safe (no absolute paths, '..' or links)"
  first=$(tar -tf "$f" 2>/dev/null | awk 'NR <= 3' | tr '\n' ' ')
  if ! manifest=$(tar -xOf "$f" manifest.json 2>/dev/null) || [[ "$manifest" != *'"rdlultra.migration/v1"'* ]]; then
    fail "manifest.json with schema rdlultra.migration/v1 not found"; return
  fi
  [[ "$first" == "manifest.json manifest.hmac secrets.enc "* ]] || { fail "package rejected: unexpected layout ($first)"; return; }
  RESTORE_VERSION=$(grep -m1 -o '"version": *"[^"]*"' <<<"$manifest" | sed 's/.*"\([^"]*\)"$/\1/' || true)
  RESTORE_DOMAIN=$(grep -m1 -o '"domain": *"[^"]*"' <<<"$manifest" | sed 's/.*"\([^"]*\)"$/\1/' || true)
  [[ "$RESTORE_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { fail "package rejected: no valid source version in the manifest"; return; }
  ok "manifest.json: RDL Ultra $RESTORE_VERSION${RESTORE_DOMAIN:+, site $RESTORE_DOMAIN} (verified with the passphrase later)"
  if [[ -n "$VERSION_PIN" && "${VERSION_PIN%%.*}" != "${RESTORE_VERSION%%.*}" ]]; then
    fail "--version $VERSION_PIN is another major version than the package ($RESTORE_VERSION)" "install $RESTORE_VERSION or a newer ${RESTORE_VERSION%%.*}.x release"
  elif [[ -z "$VERSION_PIN" && -z "$OFFLINE_BUNDLE" && -z "$RELEASE_MANIFEST" ]]; then
    VERSION_PIN=$RESTORE_VERSION
    info "release pinned to the package's version $RESTORE_VERSION (choose a newer one of the same major version with --version)"
  fi
  if [[ -s "$ULTRA_HOME/secrets/kek.b64" && ! -f "$ULTRA_HOME/agent/state/migration/pending.json" \
        && ! -f "$ULTRA_HOME/agent/state/migration/imported.json" ]]; then
    fail "this server already has an RDL Ultra installation ($ULTRA_HOME/secrets/kek.b64)" "restore a migration package onto a fresh server only"
  fi
  if [[ -n "$PASS_FILE" && ! -r "$PASS_FILE" ]]; then fail "cannot read the passphrase file $PASS_FILE"; fi
}

# The passphrase is read once at the start (stdin may be consumed later by package managers) and handed to the
# agent binary through a pipe — never on a command line or in a file of this script.
read_restore_passphrase() {
  [[ -n "$RESTORE_PKG" && -z "$PASS_FILE" ]] || return 0
  [[ ! -f "$ULTRA_HOME/agent/state/migration/pending.json" && ! -f "$ULTRA_HOME/agent/state/migration/imported.json" ]] || return 0
  if (( PASS_STDIN )); then
    IFS= read -r RESTORE_PASS || true
  elif [[ -t 0 ]]; then
    IFS= read -r -s -p 'Migration package passphrase: ' RESTORE_PASS; echo
  else
    die "the migration package passphrase is needed" "use --passphrase-file FILE or --passphrase-stdin, or run on a terminal" 2
  fi
  [[ ${#RESTORE_PASS} -ge 12 ]] || die "the passphrase is shorter than 12 characters" "use the passphrase given when the package was created" 2
}

restore_unpack() {
  step "Migration package: verify, decrypt and place (secrets, settings, certificates)"
  local st=$ULTRA_HOME/agent/state/migration out rc=0 flags=(--home "$ULTRA_HOME" --target-version "$ULTRA_VERSION" --json)
  if [[ -f "$st/imported.json" ]]; then info "already restored on this server ($st/imported.json)"; RESTORE_DONE=1; return; fi
  if [[ -f "$st/pending.json" ]]; then info "package already unpacked; continuing with the import"; return; fi
  [[ -z "$DOMAIN" ]] || flags+=(--domain "$DOMAIN")
  if [[ -n "$PASS_FILE" ]]; then
    out=$(/usr/local/bin/ultra migration unpack "$RESTORE_PKG" "${flags[@]}" --passphrase-file "$PASS_FILE" 2>&1) || rc=$?
  else
    out=$(printf '%s\n' "$RESTORE_PASS" | /usr/local/bin/ultra migration unpack "$RESTORE_PKG" "${flags[@]}" --passphrase-stdin 2>&1) || rc=$?
  fi
  RESTORE_PASS=''
  case $rc in
    0) ok "package verified (passphrase, manifest HMAC, checksums, version policy) and unpacked"
       printf '%s\n' "$out" | jq -r '"      backup \(.backupId) of \(.sourceVersion); site: \(.domain // "-")\(if .domainChanged then " (was \(.sourceDomain))" else "" end); TLS: \(.tlsMode); KEK \(.kekKid)", (.notes[]? | "      note: \(.)")' 2>/dev/null || true ;;
    4) die "wrong passphrase for the migration package (nothing was changed)" "run the installer again with the passphrase given when the package was created" 5 ;;
    5) die "the migration package was modified or is damaged (nothing was changed): ${out##*ultra migration: }" "copy it again from the old server and compare its sha256" 5 ;;
    6) die "version policy: ${out##*ultra migration: }" "install the package's release (--version $RESTORE_VERSION) or a newer one of the same major version" 5 ;;
    7) die "this server already holds an installation: ${out##*ultra migration: }" "restore onto a fresh server" 5 ;;
    *) die "unpacking the migration package failed: $out" "" 5 ;;
  esac
}

restore_import() {
  (( ! RESTORE_DONE )) || return 0
  step "Migration: database and erasure ledger (restore of the package's backup)"
  /usr/local/bin/ultra migration import --yes -r "migration from package $(basename "$RESTORE_PKG")" \
    || die "importing the database failed" "inspect 'ultra jobs' and 'ultra logs'; re-running the installer continues the import" 4
  ok "database, settings and erasure ledger restored; services restarted"
  # the import cleared this server's WAL archive: point-in-time recovery starts with this server's first full backup
  if /usr/local/bin/ultra backup -r "first backup on this server after the migration" >/dev/null 2>&1; then
    ok "first full backup on this server taken (point-in-time recovery starts here)"
  else
    warn "the first backup on this server failed" "run 'sudo ultra backup -r \"first backup\"' now; until then there is no point-in-time recovery on this server"
  fi
  PUBLIC_URL=$(env_get PUBLIC_BASE_URL)
  [[ -n "$PUBLIC_URL" ]] || PUBLIC_URL="https://$(primary_ipv4)"
}

# ------------------------------------------------------------------------------------------------ plan (dry run)
print_plan() {
  step "Plan (nothing has been changed)"
  info "install packages: ca-certificates curl gnupg jq openssl unattended-upgrades; enable automatic security updates (K34)"
  have docker || info "add Docker's apt repository (key fingerprint $DOCKER_GPG_FINGERPRINT) and install docker-ce + compose plugin"
  [[ -z "$HTTP_PROXY_URL" ]] || info "configure the proxy for apt and the Docker daemon"
  info "create $ULTRA_HOME/{secrets,config,backups,agent} (secrets: root only)"
  info "generate missing bootstrap secrets (KEK, DB/Valkey/S3 passwords, agent key, setup token, backup keys) — existing ones are kept"
  if [[ -n "$OFFLINE_BUNDLE" ]]; then info "verify the offline bundle signature (cosign $COSIGN_VERSION) and load its images, checking every image id"
  else info "download and verify the signed release manifest (${VERSION_PIN:-channel $CHANNEL}); pull every image by digest; verify RDL Ultra image signatures with cosign $COSIGN_VERSION"; fi
  info "write $ULTRA_HOME/config (compose.yaml, ultra.env with digests, socket-proxy policy, backup scripts)"
  info "render the first infrastructure settings with 'ultra config bootstrap' (Caddyfile, settings keys, settings.json)"
  info "install the host CLI /usr/local/bin/ultra; start the stack (project $PROJECT); wait until healthy"
  if [[ -n "$RESTORE_PKG" ]]; then
    info "migration: verify and unpack $RESTORE_PKG with the passphrase (secrets, settings${DOMAIN:+ moved to $DOMAIN}, certificates) before the configuration is rendered"
    info "migration: restore the package's database backup and erasure ledger ('ultra migration import'), then print the switch-over steps"
  else
    info "print the setup address and the one-time setup token"
  fi
}

# ------------------------------------------------------------------------------------------------ install steps
install_packages() {
  step "System packages"
  export DEBIAN_FRONTEND=noninteractive
  if [[ -n "$HTTP_PROXY_URL" ]]; then
    write_file /etc/apt/apt.conf.d/95rdlultra-proxy 0644 "Acquire::http::Proxy \"$HTTP_PROXY_URL\";
Acquire::https::Proxy \"$HTTP_PROXY_URL\";
"
    ok "apt proxy configured"
  fi
  apt-get update -qq
  apt-get install -y -qq ca-certificates curl gnupg jq openssl unattended-upgrades >/dev/null
  ok "ca-certificates curl gnupg jq openssl unattended-upgrades"
  # K34: OS security updates are installed automatically (Docker packages are not in the security origin and
  # therefore never restarted behind the institution's back)
  write_file /etc/apt/apt.conf.d/20auto-upgrades 0644 'APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
'
  systemctl enable --now unattended-upgrades >/dev/null 2>&1 || true
  ok "unattended-upgrades enabled (security updates)"
}

install_docker() {
  step "Docker Engine"
  if have docker && docker compose version >/dev/null 2>&1; then
    systemctl enable --now docker >/dev/null 2>&1 || true
    ok "Docker $(docker version --format '{{.Server.Version}}' 2>/dev/null || echo '?') already installed"
  else
    local id codename key fp
    id=$(os_field ID) codename=$(os_field VERSION_CODENAME)
    install -d -m 0755 /etc/apt/keyrings
    key=$(curl -fsSL "https://download.docker.com/linux/$id/gpg")
    fp=$(printf '%s' "$key" | gpg --show-keys --with-colons 2>/dev/null | awk -F: '/^fpr:/ {print $10; exit}')
    [[ "$fp" == "$DOCKER_GPG_FINGERPRINT" ]] || die "Docker repository key fingerprint mismatch ($fp)" "network interception? compare with https://docs.docker.com/engine/install/$id/"
    write_file /etc/apt/keyrings/docker.asc 0644 "$key"
    write_file /etc/apt/sources.list.d/docker.list 0644 "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/$id $codename stable
"
    apt-get update -qq
    apt-get install -y -qq docker-ce docker-ce-cli containerd.io docker-compose-plugin docker-buildx-plugin >/dev/null
    ok "docker-ce $(docker version --format '{{.Server.Version}}' 2>/dev/null) installed (repository key $DOCKER_GPG_FINGERPRINT)"
  fi
  if [[ ! -f /etc/docker/daemon.json ]]; then
    install -d -m 0755 /etc/docker
    write_file /etc/docker/daemon.json 0644 '{ "log-driver": "json-file", "log-opts": { "max-size": "20m", "max-file": "5" }, "live-restore": true }
'
    ok "Docker log rotation configured (/etc/docker/daemon.json)"
  else
    info "/etc/docker/daemon.json exists — left unchanged"
  fi
  if [[ -n "$HTTP_PROXY_URL" ]]; then
    install -d -m 0755 /etc/systemd/system/docker.service.d
    write_file /etc/systemd/system/docker.service.d/http-proxy.conf 0644 "[Service]
Environment=\"HTTP_PROXY=$HTTP_PROXY_URL\" \"HTTPS_PROXY=$HTTP_PROXY_URL\" \"NO_PROXY=localhost,127.0.0.1,::1\"
"
    systemctl daemon-reload
    systemctl restart docker
    ok "Docker daemon uses the proxy"
  else
    systemctl enable --now docker >/dev/null 2>&1 || true
  fi
  docker info >/dev/null 2>&1 || die "Docker daemon is not running" "'systemctl status docker'"
}

prepare_dirs() {
  step "Directories"
  install -d -m 0755 -o root -g root "$ULTRA_HOME" "$ULTRA_HOME/config" "$ULTRA_HOME/config/caddy" \
    "$ULTRA_HOME/config/caddy/state" "$ULTRA_HOME/config/caddy/maintenance" "$ULTRA_HOME/config/backup" \
    "$ULTRA_HOME/config/upgrade" "$ULTRA_HOME/config/postgres" "$ULTRA_HOME/config/socket-proxy" "$ULTRA_HOME/bin"
  install -d -m 0700 -o root -g root "$ULTRA_HOME/secrets" "$ULTRA_HOME/secrets/runtime" "$ULTRA_HOME/agent"
  # backups belong to the postgres uid (WAL archiving, backup.sh); group 70 lets the API read the status
  install -d -m 0750 -o 70 -g 70 "$ULTRA_HOME/backups"
  # base/ and wal/: postgres (uid 70) archives WAL; backup.sh runs as uid 0 / gid 70 without capabilities
  install -d -m 0770 -o 70 -g 70 "$ULTRA_HOME/backups/base" "$ULTRA_HOME/backups/wal"
  ok "$ULTRA_HOME/{config,secrets(0700),backups(postgres),agent(0700)}"
}

bootstrap_secrets() {
  step "Bootstrap secrets (write-ahead; never overwritten)"
  ensure_secret kek.b64 gen_b64_32
  ensure_secret db_password gen_alnum_32
  ensure_secret valkey_password gen_alnum_32
  ensure_secret s3_access_key gen_alnum_20_upper
  ensure_secret s3_secret_key gen_alnum_40
  ensure_secret agent_hmac.key gen_b64_32
  ensure_secret setup_token gen_alnum_32
  ensure_secret backup_hmac.key gen_hex_32
  # web server → API: lets public-search rate limits count the visitor's IP, not the web server's
  ensure_secret public_internal_token gen_alnum_32
  if [[ ! -s "$ULTRA_HOME/config/installation-id" ]]; then
    write_file "$ULTRA_HOME/config/installation-id" 0644 "$(cat /proc/sys/kernel/random/uuid)
"
  fi
  local bad
  bad=$(find "$ULTRA_HOME/secrets" -maxdepth 1 -type f ! -perm 0600 -printf '%f ' 2>/dev/null || true)
  [[ -z "$bad" ]] || die "secret files with wrong permissions: $bad"
  ok "all secret files are 0600 root"
}

COSIGN=''
install_cosign() {
  local a sum want dir
  a=$(arch)
  want=$(eval "printf '%s' \"\${COSIGN_SHA256_$a:-}\"")
  [[ -n "$want" ]] || die "no pinned cosign checksum for $a"
  COSIGN=$ULTRA_HOME/bin/cosign
  if [[ -x "$COSIGN" ]] && [[ "$(sha256sum "$COSIGN" | awk '{print $1}')" == "$want" ]]; then return; fi
  dir=$(mktemp -d "$ULTRA_HOME/agent/.cosign.XXXXXX")
  if [[ -n "$OFFLINE_BUNDLE" ]]; then
    cp "$BUNDLE_DIR/cosign-linux-$a" "$dir/cosign"
  else
    curl -fsSL -o "$dir/cosign" "https://github.com/sigstore/cosign/releases/download/$COSIGN_VERSION/cosign-linux-$a"
  fi
  sum=$(sha256sum "$dir/cosign" | awk '{print $1}')
  [[ "$sum" == "$want" ]] || { rm -rf "$dir"; die "cosign binary checksum mismatch ($sum)" "expected $want for cosign $COSIGN_VERSION"; }
  install -m 0755 "$dir/cosign" "$COSIGN"
  rm -rf "$dir"
  ok "cosign $COSIGN_VERSION installed ($ULTRA_HOME/bin/cosign, sha256 verified)"
}

KEYFILE=''
signing_key() {
  KEYFILE=$ULTRA_HOME/config/cosign.pub
  if [[ -n "$COSIGN_KEY" ]]; then install -m 0644 "$COSIGN_KEY" "$KEYFILE"
  else write_file "$KEYFILE" 0644 "$ULTRA_COSIGN_PUBKEY"; fi
}

BUNDLE_DIR='' MANIFEST=''
declare -A IMG=()
# Releases are signed with a pinned key and recorded in the Rekor transparency log. A private/air-gapped release
# pipeline without Rekor sets ULTRA_COSIGN_IGNORE_TLOG=1: the signature is still verified against the pinned key,
# only the transparency-log inclusion proof is skipped.
TLOG_FLAG=()
[[ "${ULTRA_COSIGN_IGNORE_TLOG:-}" != 1 ]] || TLOG_FLAG=(--insecure-ignore-tlog=true)
resolve_release() {
  step "Release (signature verification, K29)"
  signing_key
  local work=$ULTRA_HOME/agent/release
  rm -rf "$work"; install -d -m 0700 "$work"
  local offline_flag=()
  if [[ -n "$OFFLINE_BUNDLE" ]]; then
    BUNDLE_DIR=$work/bundle; install -d -m 0700 "$BUNDLE_DIR"
    tar_entries_safe "$OFFLINE_BUNDLE" >/dev/null || die "offline bundle rejected"
    tar -xf "$OFFLINE_BUNDLE" -C "$BUNDLE_DIR" --no-same-owner --no-same-permissions
    cp "$BUNDLE_DIR/release.json" "$work/release.json"
    cp "$BUNDLE_DIR/release.json.sigstore.json" "$work/release.json.sigstore.json"
    offline_flag=(--offline=true)
    # Sigstore trusted root shipped in the bundle: lets cosign check the transparency-log proof without network
    [[ ! -s "$BUNDLE_DIR/trusted_root.json" ]] || offline_flag+=(--trusted-root "$BUNDLE_DIR/trusted_root.json")
  elif [[ -n "$RELEASE_MANIFEST" ]]; then
    cp "$RELEASE_MANIFEST" "$work/release.json"
    cp "$RELEASE_MANIFEST.sigstore.json" "$work/release.json.sigstore.json"
  else
    local path="channels/$CHANNEL.json"
    [[ -z "$VERSION_PIN" ]] || path="releases/$VERSION_PIN.json"
    curl -fsSL -o "$work/release.json" "$RELEASES_URL/$path"
    curl -fsSL -o "$work/release.json.sigstore.json" "$RELEASES_URL/$path.sigstore.json"
  fi
  install_cosign
  local out
  if ! out=$("$COSIGN" verify-blob --key "$KEYFILE" --bundle "$work/release.json.sigstore.json" "${offline_flag[@]}" \
      "${TLOG_FLAG[@]}" "$work/release.json" 2>&1); then
    printf '%s\n' "$out" | tail -n 3 >&2
    die "release manifest signature is NOT valid" "do not continue; report this to your RDL Ultra supplier"
  fi
  ok "release manifest signature valid"
  MANIFEST=$work/release.json
  [[ "$(jq -r .schema "$MANIFEST")" == rdlultra.release/v1 ]] || die "unknown release manifest schema"
  ULTRA_VERSION=$(jq -r .version "$MANIFEST")
  [[ "$ULTRA_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "invalid version in release manifest"
  [[ -z "$VERSION_PIN" || "$VERSION_PIN" == "$ULTRA_VERSION" ]] || die "manifest is for $ULTRA_VERSION, not $VERSION_PIN"
  ok "RDL Ultra $ULTRA_VERSION ($(jq -r '.channel // "?"' "$MANIFEST"))"
  local key ref digest
  for key in api web agent backup migrate; do
    ref=$(jq -r ".images.$key.ref // empty" "$MANIFEST"); digest=$(jq -r ".images.$key.digest // empty" "$MANIFEST")
    [[ -n "$ref" && "$digest" =~ ^sha256:[0-9a-f]{64}$ ]] || die "release manifest lacks a digest for $key"
    [[ -z "$REGISTRY" ]] || ref="$REGISTRY/${ref##*/}"
    # drop a digest/tag, but keep a registry port (mirror.local:5000/rdlultra-api)
    ref=${ref%%@*}; [[ "${ref##*/}" != *:* ]] || ref=${ref%:*}
    IMG[$key]="$ref@$digest"
  done
  for key in postgres valkey seaweedfs caddy socketProxy; do
    ref=$(jq -r ".thirdParty.$key.ref // empty" "$MANIFEST"); digest=$(jq -r ".thirdParty.$key.digest // empty" "$MANIFEST")
    [[ -n "$ref" && "$digest" =~ ^sha256:[0-9a-f]{64}$ ]] || die "release manifest lacks a digest for $key"
    IMG[$key]="${ref%%@*}@$digest"
  done
}

pull_images() {
  step "Images"
  local key
  if [[ -n "$OFFLINE_BUNDLE" ]]; then
    docker load -q -i "$BUNDLE_DIR/images.tar" >/dev/null
    local a; a=$(arch)
    for key in "${!IMG[@]}"; do
      local tag want got
      tag=$(jq -r "(.images.$key // .thirdParty.$key).tag // empty" "$MANIFEST")
      want=$(jq -r --arg a "$a" "(.images.$key // .thirdParty.$key) | (.platforms[\$a].configDigest // .configDigest) // empty" "$MANIFEST")
      [[ -n "$tag" && "$want" =~ ^sha256: ]] || die "offline manifest lacks tag/configDigest for $key ($a)"
      got=$(docker image inspect -f '{{.Id}}' "$tag" 2>/dev/null || true)
      # the image id is the config digest on the classic image store and the manifest (or index) digest on the
      # containerd image store; all of them are content addresses taken from the signed manifest
      jq -e --arg a "$a" --arg g "$got" "(.images.$key // .thirdParty.$key) | \$g != \"\" and (\$g == .platforms[\$a].configDigest
          or \$g == .platforms[\$a].manifestDigest or \$g == .digest or \$g == .configDigest)" "$MANIFEST" >/dev/null \
        || die "image $tag id $got does not match the signed manifest ($want)"
      IMG[$key]=$got   # run by verified image id
      ok "$key: $tag ($got)"
    done
    return
  fi
  for key in "${!IMG[@]}"; do
    docker pull -q "${IMG[$key]}" >/dev/null || die "could not pull ${IMG[$key]}"
  done
  for key in api web agent backup migrate; do
    "$COSIGN" verify --key "$KEYFILE" "${TLOG_FLAG[@]}" "${IMG[$key]}" >/dev/null 2>&1 \
      || die "signature verification FAILED for ${IMG[$key]}" "the image is not started; report this to your supplier"
    ok "$key: signature valid (${IMG[$key]##*@})"
  done
  for key in postgres valkey seaweedfs caddy socketProxy; do ok "$key: pinned by digest from the signed manifest (${IMG[$key]##*@})"; done
}

backup_keys() {
  local f=$ULTRA_HOME/secrets/backup_identity.txt id
  if [[ ! -s "$f" ]]; then
    id=$(docker run --rm --network none --user 0:0 --entrypoint age-keygen "${IMG[backup]}" 2>/dev/null)
    [[ "$id" == *AGE-SECRET-KEY-* ]] || die "could not generate the backup encryption identity"
    write_secret "$f" "$id"
    ok "secret backup_identity.txt generated (age X25519)"
  else
    info "secret backup_identity.txt exists (kept)"
  fi
  if [[ ! -s "$ULTRA_HOME/secrets/backup_recipients.txt" ]]; then
    id=$(docker run --rm -i --network none --user 0:0 --entrypoint age-keygen "${IMG[backup]}" -y < "$f")
    [[ "$id" == age1* ]] || die "could not derive the backup recipient"
    write_secret "$ULTRA_HOME/secrets/backup_recipients.txt" "$id
"
  fi
}

TEMPLATES=''
fetch_templates() {
  local here; here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
  if [[ -f "$here/../compose.prod.yaml" && -f "$here/../caddy/Caddyfile.tmpl" && -f "$here/../config/settings.env.tmpl" ]]; then
    TEMPLATES=$(cd "$here/.." && pwd)
    info "templates from the local checkout ($TEMPLATES)"
    return
  fi
  TEMPLATES=$ULTRA_HOME/agent/templates
  rm -rf "$TEMPLATES"; install -d -m 0700 "$TEMPLATES"
  local cid; cid=$(docker create "${IMG[agent]}")
  docker cp "$cid:/usr/share/rdlultra/templates/." "$TEMPLATES/" >/dev/null
  docker rm "$cid" >/dev/null
  info "templates from the verified agent image"
}

# Keys of ultra.env owned by the infrastructure settings (agent-protocol §5.5): rendered by `ultra config bootstrap`
# now and by config.apply later; a re-run keeps them as they are (the panel owns them once settings.json exists).
SETTINGS_KEYS='^(DOMAIN|ACME_EMAIL|SERVER_IP|SITE_ADDRESS|TLS_ARG|DEFAULT_SNI|PUBLIC_BASE_URL|BACKUP_AT|BACKUP_RETENTION_DAYS|HTTP_PROXY|HTTPS_PROXY|NO_PROXY|[A-Z]+_MEM_LIMIT|[A-Z]+_CPUS)='

render_config() {
  step "Configuration (rendered from the release templates)"
  fetch_templates
  local c=$ULTRA_HOME/config ip kept out line flags=()
  install -m 0644 "$TEMPLATES/compose.prod.yaml" "$c/compose.yaml"
  install -m 0644 "$TEMPLATES/caddy/maintenance/index.html" "$c/caddy/maintenance/index.html"
  install -m 0644 "$TEMPLATES/socket-proxy/haproxy.cfg.template" "$c/socket-proxy/haproxy.cfg.template"
  install -m 0644 "$TEMPLATES"/backup/*.sh "$c/backup/"
  install -m 0644 "$TEMPLATES/postgres/init-wal-dir.sh" "$c/postgres/init-wal-dir.sh"
  [[ ! -f "$TEMPLATES/upgrade/upgrade.sh" ]] || install -m 0644 "$TEMPLATES/upgrade/upgrade.sh" "$c/upgrade/upgrade.sh"
  ip=$(primary_ipv4)
  [[ -n "$ip" ]] || die "cannot determine the server IPv4 address" "check 'ip -4 route' (the address is also the fallback site address)"
  # bootstrap values only: image pins, version, project. The settings keys of an earlier run are carried over
  # unchanged; the settings themselves (domain, TLS, backup policy, limits, proxy) are rendered below.
  kept=''
  [[ ! -f "$c/ultra.env" ]] || kept=$(grep -E "$SETTINGS_KEYS" "$c/ultra.env" || true)
  write_file "$c/ultra.env" 0640 "# Rendered by install.sh $INSTALLER_VERSION on $(date -u +%FT%TZ). No secrets in this file.
# Images are pinned by digest from the signed release manifest; do not edit by hand (re-run install.sh).
# The settings keys below the image pins are rendered by the host agent from the infrastructure settings
# (Sistem → Yapılandırma; 'ultra config show'); change them in the panel, not here.
ULTRA_PROJECT=$PROJECT
ULTRA_HOME=$ULTRA_HOME
ULTRA_VERSION=$ULTRA_VERSION
ULTRA_CHANNEL=$CHANNEL
API_IMAGE=${IMG[api]}
WEB_IMAGE=${IMG[web]}
AGENT_IMAGE=${IMG[agent]}
BACKUP_IMAGE=${IMG[backup]}
MIGRATE_IMAGE=${IMG[migrate]}
POSTGRES_IMAGE=${IMG[postgres]}
VALKEY_IMAGE=${IMG[valkey]}
SEAWEEDFS_IMAGE=${IMG[seaweedfs]}
CADDY_IMAGE=${IMG[caddy]}
SOCKET_PROXY_IMAGE=${IMG[socketProxy]}
ULTRA_RELEASES_URL=$RELEASES_URL
${kept:+$kept
}"
  # first configuration with the agent's own renderer (same code as config.apply): Caddyfile, settings keys of
  # ultra.env, settings.json. When settings.json exists the stored settings win (flags ignored with a warning).
  [[ -z "$DOMAIN" ]] || flags+=(--domain "$DOMAIN" --email "$EMAIL")
  [[ -z "$HTTP_PROXY_URL" ]] || flags+=(--http-proxy "$HTTP_PROXY_URL")
  out=$(/usr/local/bin/ultra config bootstrap --templates "$TEMPLATES" --config-dir "$c" --server-ip "$ip" "${flags[@]}" 2>&1) \
    || die "rendering the configuration failed: $out" "check --domain/--email; then re-run the installer"
  while IFS= read -r line; do
    case "$line" in
      warning:*) warn "${line#warning: }" "the panel owns these settings: Sistem → Yapılandırma" ;;
      '') ;;
      *) info "$line" ;;
    esac
  done <<<"$out"
  [[ -f "$c/caddy/Caddyfile" ]] || die "the agent did not render caddy/Caddyfile"
  PUBLIC_URL=$(env_get PUBLIC_BASE_URL)
  [[ -n "$PUBLIC_URL" ]] || PUBLIC_URL="https://$ip"
  ok "compose.yaml, ultra.env (digest-pinned + settings keys), Caddyfile (rendered), maintenance page, socket-proxy policy, backup scripts"
}

image_uid() { # image → uid:gid of its default user
  docker run --rm --network none --entrypoint sh "$1" -c 'printf "%s:%s" "$(id -u)" "$(id -g)"'
}

project() { # consumer uid:gid name=content…  — per-service read-only secret directory
  local consumer=$1 owner=$2; shift 2
  local d=$ULTRA_HOME/secrets/runtime/$consumer kv
  install -d -m 0700 -o root -g root "$d"
  chmod 0700 "$d"
  for kv in "$@"; do
    write_secret "$d/${kv%%=*}" "${kv#*=}"
  done
  chown -R "$owner" "$d"
  chmod 0400 "$d"/*
  chmod 0500 "$d"
}

project_secrets() {
  step "Per-service secret files (read-only, owned by the service uid)"
  local api_owner web_owner s3json
  api_owner=$(image_uid "${IMG[api]}")
  [[ "$api_owner" =~ ^[0-9]+:[0-9]+$ ]] || die "cannot determine the API image user"
  web_owner=$(image_uid "${IMG[web]}")
  [[ "$web_owner" =~ ^[0-9]+:[0-9]+$ ]] || die "cannot determine the web image user"
  # O6 rotations: a staged next key / the KEK history (retired keys) are projected when they exist
  local -a api_extra=()
  [[ ! -s "$ULTRA_HOME/secrets/kek.next.b64" ]] || api_extra+=("APP_KEK_NEXT_BASE64=$(secret kek.next.b64)")
  [[ ! -s "$ULTRA_HOME/secrets/kek_history.json" ]] || api_extra+=("APP_KEK_HISTORY=$(secret kek_history.json)")
  [[ ! -s "$ULTRA_HOME/secrets/agent_hmac.next.key" ]] || api_extra+=("ULTRA_AGENT_HMAC_KEY_NEXT=$(secret agent_hmac.next.key)")
  project api "$api_owner" \
    "DB_PASSWORD=$(secret db_password)" "APP_KEK_BASE64=$(secret kek.b64)" "APP_SETUP_TOKEN=$(secret setup_token)" \
    "spring.data.redis.password=$(secret valkey_password)" "ULTRA_AGENT_HMAC_KEY=$(secret agent_hmac.key)" \
    "PUBLIC_INTERNAL_TOKEN=$(secret public_internal_token)" "${api_extra[@]}"
  project web "$web_owner" "PUBLIC_INTERNAL_TOKEN=$(secret public_internal_token)"
  project postgres 70:70 "POSTGRES_PASSWORD=$(secret db_password)"
  project valkey 999:1000 "valkey.conf=requirepass $(secret valkey_password)
"
  # values travel through the environment (readable only by root), never on a command line
  s3json=$(S3A=$(secret s3_access_key) S3S=$(secret s3_secret_key) jq -n \
    '{identities: [{name: "rdlultra", credentials: [{accessKey: env.S3A, secretKey: env.S3S}], actions: ["Admin", "Read", "Write", "List", "Tagging"]}]}')
  project s3 0:0 "s3.json=$s3json"
  project backup 0:0 "PGPASSWORD=$(secret db_password)" "backup_recipients.txt=$(secret backup_recipients.txt)" \
    "backup_hmac.key=$(secret backup_hmac.key)"
  project restore 70:70 "backup_identity.txt=$(secret backup_identity.txt)" "backup_hmac.key=$(secret backup_hmac.key)"
  ok "api ($api_owner), web ($web_owner), postgres, valkey, s3, backup (encrypt-only), restore (decrypt)"
}

install_cli() {
  local cid tmp
  cid=$(docker create "${IMG[agent]}")
  tmp=$(mktemp "$ULTRA_HOME/agent/.ultra.XXXXXX")
  docker cp "$cid:/usr/local/bin/ultra-agent" "$tmp" >/dev/null
  docker rm "$cid" >/dev/null
  install -m 0755 "$tmp" /usr/local/bin/ultra
  rm -f "$tmp"
  ok "host CLI: /usr/local/bin/ultra ($(/usr/local/bin/ultra version 2>/dev/null || echo '?'))"
}

compose() { docker compose -p "$PROJECT" -f "$ULTRA_HOME/config/compose.yaml" --env-file "$ULTRA_HOME/config/ultra.env" "$@"; }

start_stack() {
  step "Starting RDL Ultra"
  compose config -q || die "rendered compose file is invalid"
  compose up -d --pull never --remove-orphans
  local deadline=$((SECONDS + HEALTH_TIMEOUT)) pending svc cid st health last=''
  while :; do
    pending=''
    for svc in postgres valkey s3 api web caddy docker-socket-proxy ultra-agent backup; do
      cid=$(compose ps -q "$svc" 2>/dev/null | head -n1)
      if [[ -z "$cid" ]]; then pending+=" $svc(missing)"; continue; fi
      st=$(docker inspect -f '{{.State.Status}}' "$cid")
      health=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$cid")
      if [[ "$st" != running ]] || [[ "$health" != healthy && "$health" != none ]]; then pending+=" $svc($st/$health)"; fi
    done
    [[ -n "$pending" ]] || break
    if (( SECONDS > deadline )); then
      compose ps >&2 || true
      die "not healthy after ${HEALTH_TIMEOUT}s:$pending" "inspect with 'docker compose -p $PROJECT logs <service>' or 'ultra diag'; then re-run this installer" 4
    fi
    [[ "$pending" == "$last" ]] || info "waiting for:$pending"
    last=$pending
    sleep 5
  done
  ok "all services running and healthy"
}

record_state() {
  write_file "$ULTRA_HOME/config/install-state" 0644 "version=$ULTRA_VERSION
channel=$CHANNEL
installer=$INSTALLER_VERSION
installedAt=$(date -u +%FT%TZ)
"
}

summary_restore() {
  step "Done: installation moved to this server"
  printf '\n  Sign in with the existing accounts (password and authenticator):  %s/tr/login\n' "$PUBLIC_URL"
  printf '\n  %s Before users switch over:\n' "$S_WARN"
  printf '      1. Shut the OLD server down (or stop its stack) so that only one copy writes data and sends e-mail.\n'
  printf '      2. Point the DNS A record of the site to this server; Let'\''s Encrypt certificates are issued then.\n'
  printf '      3. Check Sistem → Sertleştirme and run a backup; delete the package file (it holds the keys).\n'
  printf '\n  The KEK, its history and backup_identity.txt are the same as on the old server: the off-server copies stay valid.\n\n'
}

summary() {
  if [[ -n "$RESTORE_PKG" ]]; then summary_restore; return; fi
  step "Done"
  printf '\n  Open the setup wizard:   %s/tr/setup\n' "$PUBLIC_URL"
  printf '  One-time setup token:    %s\n' "$(secret setup_token)"
  printf '  The token works once; it is invalid as soon as setup is complete.\n'
  [[ "$PUBLIC_URL" != "https://$(primary_ipv4)" ]] || printf '\n  %s No domain yet: the browser will warn about the temporary self-signed certificate.\n    Set the domain in the wizard (step "Domain and TLS") to get a trusted Let'\''s Encrypt certificate.\n' "$S_WARN"
  printf '\n  %s Store these two files OFF this server (password vault / sealed envelope):\n' "$S_WARN"
  printf '      %s/secrets/kek.b64               without it sealed audit data cannot be read\n' "$ULTRA_HOME"
  printf '      %s/secrets/backup_identity.txt   without it backups cannot be restored\n' "$ULTRA_HOME"
  printf '\n  Host CLI (break-glass): ultra status | ultra backup -r "reason" | ultra diag\n\n'
}

main() {
  parse_args "$@"
  printf 'RDL Ultra installer %s\n' "$INSTALLER_VERSION"
  [[ -z "$RESTORE_PKG" ]] || check_restore_package
  (( DRY_RUN || N_FAIL > 0 )) || read_restore_passphrase
  preflight
  if (( N_FAIL > 0 )); then
    printf '\n%s %d check(s) failed. Fix them and run the installer again.\n' "$S_FAIL" "$N_FAIL" >&2
    exit 2
  fi
  if (( DRY_RUN )); then print_plan; exit 0; fi
  if (( ! ASSUME_YES )) && [[ -t 0 ]]; then
    read -r -p $'\nProceed with the installation? [y/N] ' answer
    [[ "$answer" =~ ^[YyEe] ]] || { echo "aborted"; exit 1; }
  fi
  install_packages
  install_docker
  prepare_dirs
  # a migration restore takes the secrets from the package (restore_unpack); only missing ones are generated after it
  [[ -n "$RESTORE_PKG" ]] || bootstrap_secrets
  resolve_release
  pull_images
  if [[ -n "$RESTORE_PKG" ]]; then install_cli; restore_unpack; bootstrap_secrets; fi
  backup_keys
  install_cli
  render_config
  project_secrets
  start_stack
  [[ -z "$RESTORE_PKG" ]] || restore_import
  record_state
  summary
}

# sourcing the script (tests) defines the functions without running the installer
if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then main "$@"; fi
