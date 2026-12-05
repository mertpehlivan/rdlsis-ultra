#!/usr/bin/env bash
# Produce the release manifest (schema rdlultra.release/v1) that install.sh and the agent consume.
#
#   infra/release/make-manifest.sh --version 1.4.0 --channel stable \
#       --image api=ghcr.io/acme/rdlultra-api@sha256:… --image web=… --image agent=… --image backup=… --image migrate=… \
#       --third-party third-party.json [--min-from 1.3.0] [--changelog-dir CHANGELOG] [--arches amd64,arm64] \
#       [--public-key cosign.pub] [--tlog true|false] [--installer install.sh] \
#       [--source-repository owner/repo] [--source-commit SHA] [--source-tag v1.4.0] [--run-url URL] \
#       [--released-at 2026-12-04T10:00:00Z] -o release.json
#
# Release notes come from CHANGELOG/<version>.{tr,en,az}.md (all three required, non-empty) and optional migration
# notes from CHANGELOG/<version>.migration.{tr,en,az}.md (none or all three). minFromVersion (N-1 rule) defaults to
# <major>.<minor-1>.0; for X.0.0 it must be given with --min-from or CHANGELOG/<version>.min-from.
# Per-platform manifest/config digests are read from the registry (docker buildx imagetools); the offline bundle
# and install.sh check loaded image ids against them.
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

VERSION='' CHANNEL='' MIN_FROM='' THIRD='' CHANGELOG_DIR=$REPO_ROOT/CHANGELOG OUT='' PUBKEY='' TLOG=true INSTALLER=''
SRC_REPO='' SRC_COMMIT='' SRC_TAG='' RUN_URL='' RELEASED_AT='' ARCHES_CSV=$(IFS=,; echo "${RELEASE_ARCHES[*]}")
declare -A IMAGE=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --version) VERSION=${2:?}; shift 2 ;;
    --channel) CHANNEL=${2:?}; shift 2 ;;
    --min-from) MIN_FROM=${2:?}; shift 2 ;;
    --image) IMAGE[${2%%=*}]=${2#*=}; shift 2 ;;
    --third-party) THIRD=${2:?}; shift 2 ;;
    --changelog-dir) CHANGELOG_DIR=${2:?}; shift 2 ;;
    --arches) ARCHES_CSV=${2:?}; shift 2 ;;
    --public-key) PUBKEY=${2:?}; shift 2 ;;
    --tlog) TLOG=${2:?}; shift 2 ;;
    --installer) INSTALLER=${2:?}; shift 2 ;;
    --source-repository) SRC_REPO=${2:?}; shift 2 ;;
    --source-commit) SRC_COMMIT=${2:?}; shift 2 ;;
    --source-tag) SRC_TAG=${2:?}; shift 2 ;;
    --run-url) RUN_URL=${2:?}; shift 2 ;;
    --released-at) RELEASED_AT=${2:?}; shift 2 ;;
    -o|--out) OUT=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,17p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need jq docker sha256sum

# ------------------------------------------------------------------------------------------------ validation
is_semver "$VERSION" || die "--version must be X.Y.Z (got '$VERSION')"
is_channel "$CHANNEL" || die "--channel must be one of: ${CHANNELS[*]}"
[[ "$TLOG" == true || "$TLOG" == false ]] || die "--tlog must be true or false"
[[ -n "$OUT" ]] || die "-o FILE is required"
[[ -r "$THIRD" ]] || die "--third-party FILE (resolve-third-party.sh output) is required"
IFS=, read -r -a ARCHES <<< "$ARCHES_CSV"
for a in "${ARCHES[@]}"; do [[ "$a" == amd64 || "$a" == arm64 ]] || die "unsupported arch $a"; done

if [[ -z "$MIN_FROM" && -s "$CHANGELOG_DIR/$VERSION.min-from" ]]; then MIN_FROM=$(tr -d '[:space:]' < "$CHANGELOG_DIR/$VERSION.min-from"); fi
if [[ -z "$MIN_FROM" ]]; then
  MIN_FROM=$(default_min_from "$VERSION") \
    || die "$VERSION starts a new major: give the oldest version that may upgrade to it (--min-from or $CHANGELOG_DIR/$VERSION.min-from)"
fi
is_semver "$MIN_FROM" || die "minFromVersion '$MIN_FROM' is not X.Y.Z"
[[ "$(semver_cmp "$MIN_FROM" "$VERSION")" == -1 ]] || die "minFromVersion $MIN_FROM must be lower than $VERSION"

read_note() { # file → contents; enforces UTF-8 text, non-empty, ≤ 64 KiB
  local f=$1
  [[ -s "$f" ]] || die "missing or empty: $f"
  (( $(wc -c < "$f") <= 65536 )) || die "$f is larger than 64 KiB"
  iconv -f UTF-8 -t UTF-8 "$f" >/dev/null 2>&1 || ! command -v iconv >/dev/null || die "$f is not valid UTF-8"
  cat "$f"
}
CHANGELOG=$(jq -n --arg tr "$(read_note "$CHANGELOG_DIR/$VERSION.tr.md")" --arg en "$(read_note "$CHANGELOG_DIR/$VERSION.en.md")" \
  --arg az "$(read_note "$CHANGELOG_DIR/$VERSION.az.md")" '{tr: $tr, en: $en, az: $az}')
MIG_PRESENT=0
for l in tr en az; do [[ ! -e "$CHANGELOG_DIR/$VERSION.migration.$l.md" ]] || MIG_PRESENT=$((MIG_PRESENT + 1)); done
case $MIG_PRESENT in
  0) MIGRATION='{"tr":"","en":"","az":""}' ;;
  3) MIGRATION=$(jq -n --arg tr "$(read_note "$CHANGELOG_DIR/$VERSION.migration.tr.md")" \
       --arg en "$(read_note "$CHANGELOG_DIR/$VERSION.migration.en.md")" \
       --arg az "$(read_note "$CHANGELOG_DIR/$VERSION.migration.az.md")" '{tr: $tr, en: $en, az: $az}') ;;
  *) die "migration notes must exist in all three languages ($CHANGELOG_DIR/$VERSION.migration.{tr,en,az}.md) or not at all" ;;
esac

# ------------------------------------------------------------------------------------------------ images
check_arches() { # label platforms-json
  local a
  for a in "${ARCHES[@]}"; do jq -e --arg a "$a" 'has($a)' <<< "$2" >/dev/null || die "$1 has no linux/$a image"; done
}
IMAGES='{}'
for key in "${OUR_IMAGES[@]}"; do
  src=${IMAGE[$key]:-}
  [[ -n "$src" ]] || die "--image $key=REPO@sha256:… is required"
  repo=${src%@*} digest=${src##*@}
  if [[ "$src" != *@* || -z "$repo" ]] || ! is_digest "$digest"; then die "--image $key must be REPO@sha256:<64 hex> (got '$src')"; fi
  [[ "$repo" == "$(ref_repo "$repo")" ]] || die "--image $key: repository must not carry a tag ($repo)"
  plats=$(platforms_json "$repo" "$digest") || die "cannot read $repo@$digest from the registry"
  check_arches "$key" "$plats"
  IMAGES=$(jq -c --arg k "$key" --arg r "$repo" --arg d "$digest" --arg t "$repo:$VERSION" --argjson p "$plats" \
    '. + {($k): {ref: $r, digest: $d, tag: $t, platforms: $p}}' <<< "$IMAGES")
  log "$key: $repo@$digest ($(jq -r 'keys | join(", ")' <<< "$plats"))"
done
THIRD_JSON='{}'
for key in "${THIRD_PARTY[@]}"; do
  entry=$(jq -c --arg k "$key" '.[$k] // empty' "$THIRD")
  [[ -n "$entry" ]] || die "$THIRD lacks $key"
  is_digest "$(jq -r .digest <<< "$entry")" || die "$THIRD: bad digest for $key"
  [[ -n "$(jq -r '.ref // empty' <<< "$entry")" ]] || die "$THIRD: no ref for $key"
  check_arches "$key" "$(jq -c '.platforms // {}' <<< "$entry")"
  # offline bundles load third-party images under a release-scoped tag, so an institution's own tags are untouched
  THIRD_JSON=$(jq -c --arg k "$key" --arg v "$VERSION" --argjson e "$entry" \
    '. + {($k): ($e + {tag: ($e.ref + ":rdlultra-" + $v)})}' <<< "$THIRD_JSON")
done

# ------------------------------------------------------------------------------------------------ manifest
SIGNING=$(jq -n --arg cv "$(install_const COSIGN_VERSION)" --argjson tlog "$TLOG" '{cosignVersion: $cv, transparencyLog: $tlog}')
if [[ -n "$PUBKEY" ]]; then
  grep -q 'BEGIN PUBLIC KEY' "$PUBKEY" || die "$PUBKEY is not a PEM public key"
  SIGNING=$(jq -c --arg s "$(sha256_of "$PUBKEY")" '. + {publicKeySha256: $s}' <<< "$SIGNING")
fi
INSTALLER_JSON=null
if [[ -n "$INSTALLER" ]]; then
  INSTALLER_JSON=$(jq -n --arg v "$(sed -n 's/^INSTALLER_VERSION=//p' "$INSTALLER" | head -n1)" --arg s "$(sha256_of "$INSTALLER")" \
    '{version: $v, sha256: $s}')
fi
PLATFORMS=$(printf '%s\n' "${ARCHES[@]}" | jq -R '"linux/" + .' | jq -s -c .)
jq -n \
  --arg schema "$RELEASE_SCHEMA" --arg version "$VERSION" --arg channel "$CHANNEL" --arg minFrom "$MIN_FROM" \
  --arg releasedAt "${RELEASED_AT:-$(date -u +%Y-%m-%dT%H:%M:%SZ)}" \
  --arg srcRepo "$SRC_REPO" --arg srcCommit "$SRC_COMMIT" --arg srcTag "$SRC_TAG" --arg runUrl "$RUN_URL" \
  --argjson platforms "$PLATFORMS" --argjson images "$IMAGES" --argjson thirdParty "$THIRD_JSON" \
  --argjson changelog "$CHANGELOG" --argjson migration "$MIGRATION" --argjson signing "$SIGNING" \
  --argjson installer "$INSTALLER_JSON" \
  '{schema: $schema, version: $version, channel: $channel, minFromVersion: $minFrom, releasedAt: $releasedAt,
    source: ({repository: $srcRepo, commit: $srcCommit, tag: $srcTag, workflowRun: $runUrl} | with_entries(select(.value != ""))),
    platforms: $platforms, images: $images, thirdParty: $thirdParty,
    changelog: $changelog, migrationNotes: $migration, signing: $signing}
   + (if $installer == null then {} else {installer: $installer} end)' > "$OUT"
log "wrote $OUT ($VERSION, $CHANNEL, minFromVersion $MIN_FROM)"
