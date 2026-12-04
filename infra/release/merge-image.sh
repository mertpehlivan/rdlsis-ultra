#!/usr/bin/env bash
# Join per-platform digests (build-image.sh) into one multi-arch index, tag it and print the index digest.
#
#   infra/release/merge-image.sh --repo ghcr.io/acme/rdlultra-agent --version 1.4.0 \
#       --digest sha256:… --digest sha256:… [--tag EXTRA]… [--builder NAME] [--digest-out FILE]
#
# Tags: <version> and <major>.<minor> (convenience only — installations always run images by digest). The index
# keeps the BuildKit SBOM/provenance attestation manifests of every platform.
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

REPO='' VERSION='' BUILDER='' DIGEST_OUT=''
DIGESTS=() EXTRA=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --repo) REPO=${2:?}; shift 2 ;;
    --version) VERSION=${2:?}; shift 2 ;;
    --digest) DIGESTS+=("${2:?}"); shift 2 ;;
    --tag) EXTRA+=("${2:?}"); shift 2 ;;
    --builder) BUILDER=${2:?}; shift 2 ;;
    --digest-out) DIGEST_OUT=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,8p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need docker jq
[[ -n "$REPO" ]] || die "--repo is required"
is_semver "$VERSION" || die "--version must be X.Y.Z"
[[ ${#DIGESTS[@]} -gt 0 ]] || die "at least one --digest is required"
SOURCES=() TAGS=(-t "$REPO:$VERSION" -t "$REPO:${VERSION%.*}")
for d in "${DIGESTS[@]}"; do is_digest "$d" || die "bad digest $d"; SOURCES+=("$REPO@$d"); done
for t in "${EXTRA[@]}"; do TAGS+=(-t "$REPO:$t"); done

log "index $REPO:$VERSION from ${#DIGESTS[@]} platform image(s)"
docker buildx imagetools create ${BUILDER:+--builder "$BUILDER"} "${TAGS[@]}" "${SOURCES[@]}" >&2
DIGEST=$(ref_digest "$REPO:$VERSION") || die "cannot resolve $REPO:$VERSION after push"
PLATS=$(platforms_json "$REPO" "$DIGEST") || die "cannot read platforms of $REPO@$DIGEST"
note "platforms: $(jq -r 'keys | join(", ")' <<< "$PLATS")"
[[ -z "$DIGEST_OUT" ]] || printf '%s\n' "$DIGEST" > "$DIGEST_OUT"
printf '%s\n' "$DIGEST"
