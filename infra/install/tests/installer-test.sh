#!/usr/bin/env bash
# shellcheck disable=SC2015 # "have deps || install" one-liner
# Installer tests that need no Docker daemon. Run inside a throw-away Ubuntu 24.04 container:
#   docker run --rm -v "$PWD/infra/install:/inst:ro" ubuntu:24.04 bash /inst/tests/installer-test.sh
# Covers: secret files (0600 from creation, write-ahead, never regenerated), tar path safety (offline bundle /
# --restore), the --restore package check and passphrase input, release-manifest signature verification with the pinned cosign binary
# (valid / tampered / wrong key), and preflight with a real DNS name.
set -Euo pipefail
export LANG=C.UTF-8 DEBIAN_FRONTEND=noninteractive
PASS=0 FAILN=0
t_ok() { echo "PASS $1"; PASS=$((PASS + 1)); }
t_no() { echo "FAIL $1"; FAILN=$((FAILN + 1)); }
check() { local name=$1; shift; if "$@"; then t_ok "$name"; else t_no "$name"; fi; }

command -v jq >/dev/null && command -v openssl >/dev/null && command -v curl >/dev/null || { apt-get -o Acquire::Retries=5 update -qq >/dev/null; apt-get -o Acquire::Retries=5 install -y -qq curl jq openssl ca-certificates >/dev/null; }
command -v openssl >/dev/null || { echo "openssl missing (apt failed) — cannot run"; exit 2; }

# shellcheck source=infra/install/install.sh
source /inst/install.sh
set +e
trap - ERR   # the installer's ERR trap is for the installer, not for this harness
ULTRA_HOME=/opt/rdlultra-test
install -d -m 0700 "$ULTRA_HOME/secrets" "$ULTRA_HOME/agent"
install -d -m 0755 "$ULTRA_HOME/config" "$ULTRA_HOME/bin"

echo "--- secrets"
umask 000   # worst case: the installer must not depend on the caller's umask
( ensure_secret kek.b64 gen_b64_32 ) >/dev/null
umask 077
check "secret is 0600" [ "$(stat -c %a "$ULTRA_HOME/secrets/kek.b64")" = 600 ]
check "secret is 32 random bytes" [ "$(base64 -d "$ULTRA_HOME/secrets/kek.b64" | wc -c)" = 32 ]
first=$(cat "$ULTRA_HOME/secrets/kek.b64")
( ensure_secret kek.b64 gen_b64_32 ) >/dev/null
check "existing secret is never regenerated" [ "$(cat "$ULTRA_HOME/secrets/kek.b64")" = "$first" ]
check "no temp files left" [ -z "$(find "$ULTRA_HOME/secrets" -name '.*tmp*')" ]
check "refuses /tmp" bash -c 'source /inst/install.sh; set +e; ( write_secret /tmp/x y ) 2>/dev/null; rc=$?; [ "$rc" -ne 0 ] && [ ! -e /tmp/x ]'
( ensure_secret db_password gen_alnum_32 ) >/dev/null
check "alnum secret length 32" [ "$(wc -c < "$ULTRA_HOME/secrets/db_password")" = 32 ]
( ensure_secret s3_access_key gen_alnum_20_upper ) >/dev/null
check "s3 access key format" grep -Eq '^[A-Z0-9]{20}$' "$ULTRA_HOME/secrets/s3_access_key"

echo "--- tar safety"
W=$(mktemp -d); cd "$W" || exit 1
mkdir -p ok/sub && echo '{"schema":"rdlultra.migration/v1"}' > ok/manifest.json && echo x > ok/sub/a
tar -C ok -cf good.tar manifest.json sub
check "safe archive accepted" tar_entries_safe good.tar
tar -cf dotdot.tar --transform 's,^ok/sub/a,../../etc/evil,' ok/sub/a 2>/dev/null
check "'..' rejected" bash -c "source /inst/install.sh; ! tar_entries_safe $W/dotdot.tar >/dev/null"
ln -s /etc/shadow ok/link && tar -C ok -cf link.tar link manifest.json
check "symlink rejected" bash -c "source /inst/install.sh; ! tar_entries_safe $W/link.tar >/dev/null"
tar -cPf abs.tar /etc/hostname 2>/dev/null
check "absolute path rejected" bash -c "source /inst/install.sh; ! tar_entries_safe $W/abs.tar >/dev/null"
echo junk > notar.tar
check "non-tar rejected" bash -c "source /inst/install.sh; ! tar_entries_safe $W/notar.tar >/dev/null"

echo "--- --restore (O7 migration package: first look before anything is installed)"
printf '{
  "schema": "rdlultra.migration/v1",
  "createdAt": "2026-12-05T10:00:00Z",
  "source": {
    "installationId": "x",
    "version": "1.2.3",
    "domain": "eski.example.edu.tr"
  }
}
' > manifest.json
echo 00 > manifest.hmac; echo enc > secrets.enc
tar -cf pkg.ultra manifest.json manifest.hmac secrets.enc
FRESH=$(mktemp -d)
out=$(N_FAIL=0 RESTORE_PKG=$W/pkg.ultra; ULTRA_HOME=$FRESH check_restore_package; echo "PIN=$VERSION_PIN DOM=$RESTORE_DOMAIN FAIL=$N_FAIL")
check "--restore reads version and domain, pins the release to the package's version" grep -q 'PIN=1.2.3 DOM=eski.example.edu.tr FAIL=0' <<< "$out"
# a real package lists more than a pipe buffer of names: reading only the first entries must not die of SIGPIPE
# under the installer's errexit + pipefail (lab finding: exit 141)
mkdir -p "backup/20261205T100000Z"
for i in $(seq 1 1500); do : > "backup/20261205T100000Z/wal-segment-with-a-long-file-name-$i"; done
tar -cf big.ultra manifest.json manifest.hmac secrets.enc backup
check "--restore handles a package with a long listing (no SIGPIPE under errexit/pipefail)" bash -c \
  "source /inst/install.sh; set -Eeuo pipefail; N_FAIL=0 RESTORE_PKG=$W/big.ultra ULTRA_HOME=$FRESH; check_restore_package >/dev/null; [ \"\$RESTORE_VERSION\" = 1.2.3 ]"
cp big.ultra damaged.ultra   # one damaged header in the middle (tar lists up to it, then fails)
printf XXXXXXXX | dd of=damaged.ultra bs=1 seek=$((512 * 20 + 148)) conv=notrunc 2>/dev/null
out=$( (N_FAIL=0 RESTORE_PKG=$W/damaged.ultra; ULTRA_HOME=$FRESH check_restore_package) 2>&1; echo "RC=$?")
check "--restore refuses a damaged package with exit 5 before anything is installed" \
  bash -c 'grep -q "modified or is damaged" <<< "$1" && grep -q "RC=5" <<< "$1"' _ "$out"
rm -rf backup
out=$(N_FAIL=0 RESTORE_PKG=$W/pkg.ultra VERSION_PIN=1.4.0; ULTRA_HOME=$FRESH check_restore_package; echo "PIN=$VERSION_PIN FAIL=$N_FAIL")
check "--restore accepts a newer release of the same major version" grep -q 'PIN=1.4.0 FAIL=0' <<< "$out"
out=$(N_FAIL=0 RESTORE_PKG=$W/pkg.ultra VERSION_PIN=2.0.0; ULTRA_HOME=$FRESH check_restore_package; echo "FAIL=$N_FAIL")
check "--restore refuses another major version" bash -c 'grep -q "another major version" <<< "$1" && grep -q "FAIL=1" <<< "$1"' _ "$out"
out=$(N_FAIL=0 RESTORE_PKG=$W/pkg.ultra; check_restore_package; echo "FAIL=$N_FAIL")
check "--restore refuses a server that already has an installation" bash -c 'grep -q "already has an RDL Ultra installation" <<< "$1" && grep -q "FAIL=1" <<< "$1"' _ "$out"
out=$(N_FAIL=0 RESTORE_PKG=$W/good.tar; ULTRA_HOME=$FRESH check_restore_package; echo "FAIL=$N_FAIL")
check "--restore refuses an unexpected package layout" bash -c 'grep -q "unexpected layout" <<< "$1" && grep -q "FAIL=1" <<< "$1"' _ "$out"
out=$(N_FAIL=0 RESTORE_PKG=$W/link.tar; ULTRA_HOME=$FRESH check_restore_package 2>&1; echo "FAIL=$N_FAIL")
check "--restore reports an unsafe package" bash -c 'grep -q "package rejected" <<< "$1" && grep -q "FAIL=1" <<< "$1"' _ "$out"
( RESTORE_PKG=$W/pkg.ultra PASS_STDIN=1; read_restore_passphrase <<< "kurz" ) >/dev/null 2>&1; rc=$?
check "a passphrase shorter than 12 characters is refused before anything is installed" [ "$rc" = 2 ]
out=$(N_FAIL=0 RESTORE_PKG=$W/pkg.ultra PASS_STDIN=1; read_restore_passphrase <<< "uzun ve gizli parola"; echo "LEN=${#RESTORE_PASS}")
check "the passphrase is read once from standard input" grep -q 'LEN=20' <<< "$out"
( RESTORE_PKG=$W/pkg.ultra; read_restore_passphrase < /dev/null ) >/dev/null 2>&1; rc=$?
check "without a terminal the passphrase must come from a file or stdin" [ "$rc" = 2 ]

echo "--- release manifest signature (cosign $COSIGN_VERSION, pinned checksum)"
# optional pre-downloaded binary (slow links): still verified against the pinned checksum by install_cosign
[ ! -f /cosign-cache/cosign-linux-amd64 ] || install -m 0755 /cosign-cache/cosign-linux-amd64 "$ULTRA_HOME/bin/cosign"
SKIP_SIG=0
if ! ( install_cosign ); then
  # a truncated/slow download is refused by the pinned checksum (that refusal itself is the expected behaviour)
  echo "SKIP release-signature tests: cosign $COSIGN_VERSION not available with the pinned checksum"
  SKIP_SIG=1
fi
if [ "$SKIP_SIG" = 0 ]; then
  COSIGN=$ULTRA_HOME/bin/cosign
  check "cosign binary checksum pinned" [ -x "$COSIGN" ]
  COSIGN_PASSWORD='' "$COSIGN" generate-key-pair --output-key-prefix rel >/dev/null 2>&1
  COSIGN_PASSWORD='' "$COSIGN" generate-key-pair --output-key-prefix other >/dev/null 2>&1
  d=sha256:$(printf '%064d' 0)
  jq -n --arg d "$d" '{schema: "rdlultra.release/v1", version: "0.2.0", channel: "stable",
    images: {api: {ref: "ghcr.io/rdlultra/api", digest: $d}, web: {ref: "ghcr.io/rdlultra/web", digest: $d},
             agent: {ref: "ghcr.io/rdlultra/agent", digest: $d}, backup: {ref: "ghcr.io/rdlultra/backup", digest: $d},
             migrate: {ref: "ghcr.io/rdlultra/migrate", digest: $d}},
    thirdParty: {postgres: {ref: "postgres", digest: $d}, valkey: {ref: "valkey/valkey", digest: $d},
                 seaweedfs: {ref: "chrislusf/seaweedfs", digest: $d}, caddy: {ref: "caddy", digest: $d},
                 socketProxy: {ref: "tecnativa/docker-socket-proxy", digest: $d}}}' > release.json
  # test signature without a transparency-log upload (no entry is written to the public Rekor instance)
  COSIGN_PASSWORD='' "$COSIGN" sign-blob --yes --key rel.key --tlog-upload=false --bundle release.json.sigstore.json release.json >/dev/null 2>&1 \
    || COSIGN_PASSWORD='' "$COSIGN" sign-blob --yes --key rel.key --use-signing-config=false --tlog-upload=false --bundle release.json.sigstore.json release.json >/dev/null 2>&1
  check "test manifest signed" [ -s release.json.sigstore.json ]

  export ULTRA_COSIGN_IGNORE_TLOG=1
  run_resolve() { bash -c "source /inst/install.sh; trap - ERR; ULTRA_HOME=$ULTRA_HOME; TLOG_FLAG=(--insecure-ignore-tlog=true); COSIGN_KEY=$1; RELEASE_MANIFEST=$2; REGISTRY=${3:-}; resolve_release; echo \"API=\${IMG[api]} PG=\${IMG[postgres]} MIG=\${IMG[migrate]} V=\$ULTRA_VERSION\"" 2>&1; }
  out=$(run_resolve "$W/rel.pub" "$W/release.json")
  check "valid signature accepted" grep -q "API=ghcr.io/rdlultra/api@$d PG=postgres@$d MIG=ghcr.io/rdlultra/migrate@$d V=0.2.0" <<< "$out"
  out=$(run_resolve "$W/rel.pub" "$W/release.json" mirror.example.org/ultra)
  check "--registry rewrites only our images" grep -q "API=mirror.example.org/ultra/api@$d PG=postgres@$d" <<< "$out"
  out=$(run_resolve "$W/other.pub" "$W/release.json")
  check "wrong key rejected" grep -q 'signature is NOT valid' <<< "$out"
  cp release.json.sigstore.json tampered.json.sigstore.json
  jq '.version = "9.9.9"' release.json > tampered.json
  out=$(run_resolve "$W/rel.pub" "$W/tampered.json")
  check "tampered manifest rejected" grep -q 'signature is NOT valid' <<< "$out"
  echo "$out" | tail -n 2 | sed 's/^/      /'

fi

echo "--- configuration bootstrap (O3: ultra config bootstrap renders, re-runs keep the settings)"
env_sample=$'API_IMAGE=old\nDOMAIN=a.example.edu.tr\nPG_MEM_LIMIT=8g\nAPI_CPUS=4\nBACKUP_AT=03:00\nULTRA_VERSION=0.2.0\nNO_PROXY=x'
kept=$(grep -E "$SETTINGS_KEYS" <<< "$env_sample" | tr '\n' ' ')
check "settings keys carried over, pins not" [ "$kept" = "DOMAIN=a.example.edu.tr PG_MEM_LIMIT=8g API_CPUS=4 BACKUP_AT=03:00 NO_PROXY=x " ]
# Needs the agent binary and the release templates (optional mounts):
#   -v "$PWD/infra:/infra:ro" -v "<dir with the ultra-agent binary as ultra>:/inst-bin:ro"
if [[ -f /inst-bin/ultra && -f /infra/caddy/Caddyfile.tmpl ]]; then
  install -m 0755 /inst-bin/ultra /usr/local/bin/ultra
  C=$ULTRA_HOME/config
  install -d -m 0755 "$C/caddy/maintenance" "$C/backup" "$C/upgrade" "$C/postgres" "$C/socket-proxy"
  fetch_templates() { TEMPLATES=/infra; }
  primary_ipv4() { printf '203.0.113.10'; }
  declare -A IMG=([api]=reg/api@sha256:1 [web]=reg/web@sha256:1 [agent]=reg/agent@sha256:1 [backup]=reg/backup@sha256:1 [migrate]=reg/migrate@sha256:1
    [postgres]=pg@sha256:1 [valkey]=vk@sha256:1 [seaweedfs]=sw@sha256:1 [caddy]=caddy@sha256:1 [socketProxy]=sp@sha256:1)
  ULTRA_VERSION=0.3.0 CHANNEL=stable DOMAIN='' EMAIL='' HTTP_PROXY_URL=''
  out=$( (render_config && echo "PUBLIC_URL=$PUBLIC_URL") 2>&1); rc=$?
  check "bootstrap without a domain succeeds" [ "$rc" = 0 ]
  check "Caddyfile rendered from the template" grep -q '203.0.113.10' "$C/caddy/Caddyfile"
  check "ultra.env: SERVER_IP and internal TLS" bash -c "grep -q '^SERVER_IP=203.0.113.10$' $C/ultra.env && grep -q '^TLS_ARG=internal$' $C/ultra.env"
  check "settings.json written (bootstrap, version 0)" bash -c "jq -e '.source == \"bootstrap\" and .version == 0' $C/settings.json >/dev/null"
  check "public URL is the server address" grep -q '^PUBLIC_URL=https://203.0.113.10$' <<< "$out"
  check "ultra.env: migration tool image pinned (O9)" grep -q '^MIGRATE_IMAGE=reg/migrate@sha256:1$' "$C/ultra.env"
  check "no secrets in ultra.env" bash -c "! grep -E '^[A-Z_]+=' $C/ultra.env | grep -Eiq 'password|secret|token'"
  # the panel changed the domain later: simulate an applied settings.json; a re-run with other flags keeps it
  jq '.version = 4 | .source = "applied" | .settings.site.domain = "arastirma.example.edu.tr" | .settings.tls.mode = "acme"
      | .settings.tls.acmeEmail = "ops@example.edu.tr" | .settings.tls.acmeCa = "letsencrypt"' "$C/settings.json" > "$C/s.tmp" \
    && mv "$C/s.tmp" "$C/settings.json"
  IMG[api]=reg/api@sha256:2 DOMAIN=baska.example.edu.tr EMAIL=x@example.edu.tr
  out=$( (render_config && echo "PUBLIC_URL=$PUBLIC_URL") 2>&1); rc=$?
  check "re-run succeeds" [ "$rc" = 0 ]
  check "re-run: public URL follows the stored domain" grep -q '^PUBLIC_URL=https://arastirma.example.edu.tr$' <<< "$out"
  check "re-run: stored settings win, flags ignored with a warning" grep -q 'ignored' <<< "$out"
  check "re-run: domain from settings.json rendered" bash -c "grep -q '^DOMAIN=arastirma.example.edu.tr$' $C/ultra.env && grep -q 'arastirma.example.edu.tr' $C/caddy/Caddyfile"
  check "re-run: image pins refreshed" grep -q '^API_IMAGE=reg/api@sha256:2$' "$C/ultra.env"
  check "re-run: one line per settings key" [ "$(grep -c '^DOMAIN=' "$C/ultra.env")" = 1 ]
else
  echo "SKIP bootstrap render (mount the templates at /infra and the agent binary at /inst-bin/ultra)"
fi

echo "--- per-service secret projection (O6: rotation files only when they exist)"
{
  image_uid() { echo 1000:1000; }
  IMG[api]=reg/api IMG[web]=reg/web
  for f in db_password kek.b64 setup_token valkey_password agent_hmac.key public_internal_token s3_access_key s3_secret_key     backup_recipients.txt backup_hmac.key backup_identity.txt; do
    [ -s "$ULTRA_HOME/secrets/$f" ] || write_secret "$ULTRA_HOME/secrets/$f" "value-of-$f"
  done
  rt=$ULTRA_HOME/secrets/runtime/api
  project_secrets >/dev/null 2>&1 || echo "project_secrets failed"
  check "api: KEK projected, 0400, service-owned" bash -c "[ \"\$(stat -c '%a %u' $rt/APP_KEK_BASE64)\" = '400 1000' ]"
  check "api: no rotation files outside a rotation" bash -c "[ ! -e $rt/APP_KEK_NEXT_BASE64 ] && [ ! -e $rt/APP_KEK_HISTORY ] && [ ! -e $rt/ULTRA_AGENT_HMAC_KEY_NEXT ]"
  write_secret "$ULTRA_HOME/secrets/kek.next.b64" "bmV4dA=="
  write_secret "$ULTRA_HOME/secrets/kek_history.json" '{"schema":"rdlultra.kek-history/v1","entries":[]}'
  write_secret "$ULTRA_HOME/secrets/agent_hmac.next.key" "a2V5Mg=="
  project_secrets >/dev/null 2>&1 || echo "project_secrets failed"
  check "api: next KEK projected during a rotation" grep -qx 'bmV4dA==' "$rt/APP_KEK_NEXT_BASE64"
  check "api: KEK history projected" grep -q 'kek-history/v1' "$rt/APP_KEK_HISTORY"
  check "api: next agent key projected" grep -qx 'a2V5Mg==' "$rt/ULTRA_AGENT_HMAC_KEY_NEXT"
  check "api: rotation files 0400" bash -c "[ \"\$(stat -c %a $rt/APP_KEK_HISTORY)\" = 400 ]"
}

echo "--- preflight with a real DNS name (dry run)"
printf -- '-----BEGIN PUBLIC KEY-----\nMFkw\n-----END PUBLIC KEY-----\n' > k.pub
out=$(bash /inst/install.sh --dry-run --domain example.com --email ops@example.com --cosign-key k.pub --release-manifest "$W/release.json" 2>&1)
echo "$out" | grep -E 'DNS|ACME|Summary|✗' | sed 's/^/      /'
check "DNS mismatch is a warning, not a failure" grep -q 'DNS: example.com →' <<< "$out"
check "plan printed" grep -q 'Plan (nothing has been changed)' <<< "$out"

echo
echo "installer tests: $PASS passed, $FAILN failed"
[ "$FAILN" = 0 ]
