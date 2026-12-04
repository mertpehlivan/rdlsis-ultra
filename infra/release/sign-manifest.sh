#!/usr/bin/env bash
# Sign release files (release.json, SHA256SUMS, …) with the release key. Each FILE gets FILE.sigstore.json — the
# Sigstore bundle install.sh verifies with `cosign verify-blob --key cosign.pub --bundle FILE.sigstore.json FILE`.
#
#   COSIGN_PRIVATE_KEY=… COSIGN_PASSWORD=… infra/release/sign-manifest.sh [--key FILE] [--tlog true|false] \
#       [--pub-out cosign.pub] FILE…
#
# Every bundle is verified with the public key right after signing (and with the transparency log when --tlog true).
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

KEY='' TLOG=true PUB_OUT='' FILES=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --key) KEY=${2:?}; shift 2 ;;
    --tlog) TLOG=${2:?}; shift 2 ;;
    --pub-out) PUB_OUT=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    -*) die "unknown option $1" ;;
    *) FILES+=("$1"); shift ;;
  esac
done
need "$COSIGN_BIN"
[[ ${#FILES[@]} -gt 0 ]] || die "no file given"
set_tlog_mode "$TLOG"
KEYARG=$(cosign_key_arg "$KEY")
PUB=$(mktemp)
trap 'rm -f "$PUB"; [[ -z "$SIGNING_CONFIG_DIR" ]] || rm -rf "$SIGNING_CONFIG_DIR"' EXIT
cosign_public_key "$KEY" > "$PUB" || die "cannot derive the public key (wrong COSIGN_PASSWORD?)"
[[ -z "$PUB_OUT" ]] || cp "$PUB" "$PUB_OUT"

for f in "${FILES[@]}"; do
  [[ -s "$f" ]] || die "$f is missing or empty"
  case "$f" in *.json) need jq; jq -e . "$f" >/dev/null || die "$f is not valid JSON" ;; esac
  log "sign-blob $f (tlog=$TLOG)"
  rm -f "$f.sigstore.json"
  "$COSIGN_BIN" sign-blob --yes --key "$KEYARG" "${SIGN_ARGS[@]}" --bundle "$f.sigstore.json" "$f" >/dev/null
  "$COSIGN_BIN" verify-blob --key "$PUB" "${VERIFY_ARGS[@]}" --bundle "$f.sigstore.json" "$f" >/dev/null 2>&1 \
    || die "$f.sigstore.json does not verify with the public key"
  note "$f.sigstore.json verified (sha256 $(sha256_of "$f" | cut -c1-16)…)"
done
