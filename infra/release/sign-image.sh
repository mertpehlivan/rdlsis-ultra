#!/usr/bin/env bash
# Sign image digests with the release key (what install.sh verifies: `cosign verify --key cosign.pub REF@DIGEST`),
# optionally add a keyless (GitHub OIDC / Fulcio) signature, then verify each signature with the public key.
#
#   COSIGN_PRIVATE_KEY=… COSIGN_PASSWORD=… infra/release/sign-image.sh [--key FILE] [--tlog true|false] [--keyless] \
#       REGISTRY/REPO@sha256:… …
#
# --tlog true (default): signatures are recorded in the public Rekor transparency log (install.sh default).
# --tlog false: no transparency log (private pipelines); installations then need ULTRA_COSIGN_IGNORE_TLOG=1.
# --keyless: second, identity-based signature (needs `id-token: write` in GitHub Actions; always uses Rekor). The
#            installer does not need it; it lets third parties verify "built by this repository's workflow".
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

KEY='' TLOG=true KEYLESS=0 REFS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --key) KEY=${2:?}; shift 2 ;;
    --tlog) TLOG=${2:?}; shift 2 ;;
    --keyless) KEYLESS=1; shift ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    -*) die "unknown option $1" ;;
    *) REFS+=("$1"); shift ;;
  esac
done
need "$COSIGN_BIN"
[[ ${#REFS[@]} -gt 0 ]] || die "no image given"
set_tlog_mode "$TLOG"
KEYARG=$(cosign_key_arg "$KEY")
PUB=$(mktemp)
trap 'rm -f "$PUB"; [[ -z "$SIGNING_CONFIG_DIR" ]] || rm -rf "$SIGNING_CONFIG_DIR"' EXIT
cosign_public_key "$KEY" > "$PUB" || die "cannot derive the public key (wrong COSIGN_PASSWORD?)"

for ref in "${REFS[@]}"; do
  if [[ "$ref" != *@sha256:* ]] || ! is_digest "${ref##*@}"; then die "sign by digest only: $ref"; fi
  mode=key; (( ! KEYLESS )) || mode='key + keyless'
  log "sign $ref ($mode; tlog=$TLOG)"
  "$COSIGN_BIN" sign --yes --key "$KEYARG" "${SIGN_ARGS[@]}" "$ref" >&2
  if (( KEYLESS )); then "$COSIGN_BIN" sign --yes "$ref" >&2; fi
  "$COSIGN_BIN" verify --key "$PUB" "${VERIFY_ARGS[@]}" "$ref" >/dev/null 2>&1 \
    || die "the new signature on $ref does not verify with the public key"
  note "verified with the public key (sha256 $(sha256_of "$PUB" | cut -c1-16)…)"
done
