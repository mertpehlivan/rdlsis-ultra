#!/usr/bin/env bash
# Lay out the static release site that install.sh downloads from (ULTRA_RELEASES_URL, default https://get.rdlultra.net):
#
#   <site>/install.sh, install.sh.sha256, cosign.pub
#   <site>/releases/<version>.json + .sigstore.json      (install.sh --version X.Y.Z)
#   <site>/channels/<channel>.json + .sigstore.json      (install.sh --channel stable|lts; byte-identical copy)
#
#   infra/release/stage-site.sh --manifest release.json --installer dist/install.sh --pub cosign.pub --out site/
#
# Publishing the directory (any static HTTPS host) is a separate, deliberate step: see README.md "Release site".
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

MANIFEST='' INSTALLER='' PUB='' OUT=''
while [[ $# -gt 0 ]]; do
  case "$1" in
    --manifest) MANIFEST=${2:?}; shift 2 ;;
    --installer) INSTALLER=${2:?}; shift 2 ;;
    --pub) PUB=${2:?}; shift 2 ;;
    --out) OUT=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need jq sha256sum
[[ -s "$MANIFEST" && -s "$MANIFEST.sigstore.json" ]] || die "--manifest FILE and FILE.sigstore.json are required"
[[ -s "$INSTALLER" && -s "$INSTALLER.sha256" ]] || die "--installer FILE and FILE.sha256 are required (embed-pubkey.sh)"
[[ -s "$PUB" ]] || die "--pub cosign.pub is required"
[[ -n "$OUT" ]] || die "--out is required"
VERSION=$(jq -r .version "$MANIFEST") CHANNEL=$(jq -r .channel "$MANIFEST")
if ! is_semver "$VERSION" || ! is_channel "$CHANNEL"; then die "bad version/channel in $MANIFEST"; fi

mkdir -p "$OUT/releases" "$OUT/channels"
cp "$MANIFEST" "$OUT/releases/$VERSION.json"
cp "$MANIFEST.sigstore.json" "$OUT/releases/$VERSION.json.sigstore.json"
cp "$MANIFEST" "$OUT/channels/$CHANNEL.json"
cp "$MANIFEST.sigstore.json" "$OUT/channels/$CHANNEL.json.sigstore.json"
cp "$INSTALLER" "$OUT/install.sh"
( cd "$OUT" && sha256sum install.sh > install.sh.sha256 )
cp "$PUB" "$OUT/cosign.pub"
log "site staged in $OUT (releases/$VERSION.json, channels/$CHANNEL.json)"
