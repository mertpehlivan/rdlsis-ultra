#!/usr/bin/env bash
# Build ONE image for ONE platform and push it by digest only (no tag). merge-image.sh later joins the per-platform
# digests into the multi-arch index that is tagged, signed and listed in the release manifest.
#
#   infra/release/build-image.sh --name agent --platform linux/amd64 --repo ghcr.io/acme/rdlultra-agent \
#       --version 1.4.0 [--revision SHA] [--source URL] [--build-arg K=V]… [--builder NAME] [--digest-out FILE]
#
# Uses infra/docker/<name>.Dockerfile with the repository root as context. Every image gets an SBOM and a max-mode
# SLSA provenance attestation (BuildKit), stored next to the image in the registry. Needs a docker-container (or
# remote) buildx builder: the plain docker driver cannot push by digest.
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

NAME='' PLATFORM='' REPO='' VERSION='' REVISION='' SOURCE='' BUILDER='' DIGEST_OUT=''
BUILD_ARGS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --name) NAME=${2:?}; shift 2 ;;
    --platform) PLATFORM=${2:?}; shift 2 ;;
    --repo) REPO=${2:?}; shift 2 ;;
    --version) VERSION=${2:?}; shift 2 ;;
    --revision) REVISION=${2:?}; shift 2 ;;
    --source) SOURCE=${2:?}; shift 2 ;;
    --build-arg) BUILD_ARGS+=(--build-arg "${2:?}"); shift 2 ;;
    --builder) BUILDER=${2:?}; shift 2 ;;
    --digest-out) DIGEST_OUT=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,11p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need docker jq
[[ " ${OUR_IMAGES[*]} ${VENDOR_IMAGES[*]} " == *" $NAME "* ]] || die "--name must be one of: ${OUR_IMAGES[*]} ${VENDOR_IMAGES[*]}"
[[ "$PLATFORM" =~ ^linux/(amd64|arm64)$ ]] || die "--platform must be linux/amd64 or linux/arm64"
[[ -n "$REPO" && "$REPO" != *@* ]] || die "--repo REGISTRY/PATH is required (no tag/digest)"
is_semver "$VERSION" || die "--version must be X.Y.Z"
DOCKERFILE=$REPO_ROOT/infra/docker/$NAME.Dockerfile
[[ -f "$DOCKERFILE" ]] || die "missing $DOCKERFILE"
# the agent and the fleet board embed their version; every other image ignores an unused build arg
[[ "$NAME" != agent && "$NAME" != fleet ]] || BUILD_ARGS+=(--build-arg "VERSION=$VERSION")

META=$(mktemp)
trap 'rm -f "$META"' EXIT
LABELS=(--label "org.opencontainers.image.title=rdlultra-$NAME" --label "org.opencontainers.image.version=$VERSION"
        --label "org.opencontainers.image.vendor=RDL Ultra")
[[ -z "$REVISION" ]] || LABELS+=(--label "org.opencontainers.image.revision=$REVISION")
[[ -z "$SOURCE" ]] || LABELS+=(--label "org.opencontainers.image.source=$SOURCE")

log "build $NAME for $PLATFORM → $REPO (by digest)"
docker buildx build ${BUILDER:+--builder "$BUILDER"} \
  --platform "$PLATFORM" \
  --file "$DOCKERFILE" \
  "${BUILD_ARGS[@]}" "${LABELS[@]}" \
  --sbom=true --provenance=mode=max \
  --output "type=image,name=$REPO,push-by-digest=true,name-canonical=true,push=true" \
  --metadata-file "$META" \
  "$REPO_ROOT" >&2

DIGEST=$(jq -r '."containerimage.digest" // empty' "$META")
is_digest "$DIGEST" || die "build produced no digest (metadata: $(cat "$META"))"
[[ -z "$DIGEST_OUT" ]] || printf '%s\n' "$DIGEST" > "$DIGEST_OUT"
log "$NAME $PLATFORM: $REPO@$DIGEST"
printf '%s\n' "$DIGEST"
