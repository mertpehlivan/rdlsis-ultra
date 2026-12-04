#!/usr/bin/env bash
# shellcheck disable=SC2015 # "have deps || install" one-liner
# Installer tests that need no Docker daemon. Run inside a throw-away Ubuntu 24.04 container:
#   docker run --rm -v "$PWD/infra/install:/inst:ro" ubuntu:24.04 bash /inst/tests/installer-test.sh
# Covers: secret files (0600 from creation, write-ahead, never regenerated), tar path safety (offline bundle /
# --restore), the --restore stub, release-manifest signature verification with the pinned cosign binary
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
out=$(bash /inst/install.sh --restore good.tar 2>&1); rc=$?
check "--restore validates and stops (exit 3, O7 notice)" bash -c "[ $rc = 3 ] && grep -q 'phase O7' <<< \"\$1\"" _ "$out"
out=$(bash /inst/install.sh --restore link.tar 2>&1)
check "--restore reports an unsafe package" grep -q 'package rejected' <<< "$out"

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
             agent: {ref: "ghcr.io/rdlultra/agent", digest: $d}, backup: {ref: "ghcr.io/rdlultra/backup", digest: $d}},
    thirdParty: {postgres: {ref: "postgres", digest: $d}, valkey: {ref: "valkey/valkey", digest: $d},
                 seaweedfs: {ref: "chrislusf/seaweedfs", digest: $d}, caddy: {ref: "caddy", digest: $d},
                 socketProxy: {ref: "tecnativa/docker-socket-proxy", digest: $d}}}' > release.json
  # test signature without a transparency-log upload (no entry is written to the public Rekor instance)
  COSIGN_PASSWORD='' "$COSIGN" sign-blob --yes --key rel.key --tlog-upload=false --bundle release.json.sigstore.json release.json >/dev/null 2>&1 \
    || COSIGN_PASSWORD='' "$COSIGN" sign-blob --yes --key rel.key --use-signing-config=false --tlog-upload=false --bundle release.json.sigstore.json release.json >/dev/null 2>&1
  check "test manifest signed" [ -s release.json.sigstore.json ]

  export ULTRA_COSIGN_IGNORE_TLOG=1
  run_resolve() { bash -c "source /inst/install.sh; trap - ERR; ULTRA_HOME=$ULTRA_HOME; TLOG_FLAG=(--insecure-ignore-tlog=true); COSIGN_KEY=$1; RELEASE_MANIFEST=$2; REGISTRY=${3:-}; resolve_release; echo \"API=\${IMG[api]} PG=\${IMG[postgres]} V=\$ULTRA_VERSION\"" 2>&1; }
  out=$(run_resolve "$W/rel.pub" "$W/release.json")
  check "valid signature accepted" grep -q "API=ghcr.io/rdlultra/api@$d PG=postgres@$d V=0.2.0" <<< "$out"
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

echo "--- preflight with a real DNS name (dry run)"
printf -- '-----BEGIN PUBLIC KEY-----\nMFkw\n-----END PUBLIC KEY-----\n' > k.pub
out=$(bash /inst/install.sh --dry-run --domain example.com --email ops@example.com --cosign-key k.pub --release-manifest "$W/release.json" 2>&1)
echo "$out" | grep -E 'DNS|ACME|Summary|✗' | sed 's/^/      /'
check "DNS mismatch is a warning, not a failure" grep -q 'DNS: example.com →' <<< "$out"
check "plan printed" grep -q 'Plan (nothing has been changed)' <<< "$out"

echo
echo "installer tests: $PASS passed, $FAILN failed"
[ "$FAILN" = 0 ]
