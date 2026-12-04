#!/usr/bin/env bash
# Write the distributable install.sh with the release public key embedded (ULTRA_COSIGN_PUBKEY), plus its checksum
# file in the format the documented one-liner checks (`sha256sum -c install.sh.sha256`).
#
#   infra/release/embed-pubkey.sh --key cosign.pub [--in infra/install/install.sh] --out dist/install.sh
#
# The repository copy keeps ULTRA_COSIGN_PUBKEY='' (or a committed key). If it already embeds a key that differs
# from --key, the release stops: an installer must never silently start trusting a different key.
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

KEY='' IN=$INSTALL_SH OUT=''
while [[ $# -gt 0 ]]; do
  case "$1" in
    --key) KEY=${2:?}; shift 2 ;;
    --in) IN=${2:?}; shift 2 ;;
    --out) OUT=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,8p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need awk sha256sum
if [[ ! -r "$KEY" ]] || ! grep -q 'BEGIN PUBLIC KEY' "$KEY"; then die "--key must be a PEM public key (cosign.pub)"; fi
[[ -n "$OUT" ]] || die "--out is required"
! grep -q "'" "$KEY" || die "unexpected quote character in $KEY"
[[ $(grep -c '^ULTRA_COSIGN_PUBKEY=' "$IN") == 1 ]] || die "$IN must contain exactly one ULTRA_COSIGN_PUBKEY= line"

embedded() { bash -c '. "$1" >/dev/null 2>&1; printf "%s" "$ULTRA_COSIGN_PUBKEY"' _ "$1"; }
WANT=$(cat "$KEY")
CURRENT=$(embedded "$IN")
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
if [[ -z "$CURRENT" ]]; then
  grep -qx "ULTRA_COSIGN_PUBKEY=''" "$IN" || die "expected the line ULTRA_COSIGN_PUBKEY='' in $IN"
  KEY_PEM=$WANT awk '$0 == "ULTRA_COSIGN_PUBKEY=\047\047" { print "ULTRA_COSIGN_PUBKEY=\047" ENVIRON["KEY_PEM"] "\047"; next }
                     { print }' "$IN" > "$tmp"
elif [[ "$CURRENT" == "$WANT" ]]; then
  cp "$IN" "$tmp"
else
  die "$IN already embeds a different public key — rotate deliberately (infra/release/README.md, 'Key rotation')"
fi
bash -n "$tmp" || die "embedding produced invalid shell"
[[ "$(embedded "$tmp")" == "$WANT" ]] || die "the embedded key does not round-trip"
install -m 0755 "$tmp" "$OUT"
( cd "$(dirname "$OUT")" && sha256sum "$(basename "$OUT")" > "$(basename "$OUT").sha256" )
log "wrote $OUT (key sha256 $(sha256_of "$KEY" | cut -c1-16)…) and $(basename "$OUT").sha256"
