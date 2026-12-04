#!/usr/bin/env bash
# Build the air-gapped installation bundle for one architecture (install.sh --offline-bundle FILE).
#
#   infra/release/make-offline-bundle.sh --manifest release.json --arch amd64 --out-dir dist \
#       [--cosign-dir DIR | --no-cosign] [--trusted-root trusted_root.json] [--keep-images]
#
# Bundle (gzip-compressed tar, plain files only, release.json written last):
#   images.tar                  `docker save` of all 9 pinned images for linux/<arch>, tagged as in the manifest
#   cosign-linux-<arch>         the cosign binary install.sh pins (COSIGN_VERSION + COSIGN_SHA256_<arch>)
#   trusted_root.json           optional: Sigstore trusted root, lets cosign check the transparency-log proof offline
#   release.json(.sigstore.json) the signed release manifest (identical to the online one)
# plus rdlultra-<version>-offline-linux-<arch>.tar.gz.sha256 next to it.
#
# Needs a Docker daemon with the containerd image store: its `docker save` keeps the registry's original manifests
# and blobs, so a loaded image's id equals the signed configDigest (classic store target) or manifestDigest
# (containerd store target). The classic store re-generates manifests and would break that check.
# --cosign-dir DIR takes cosign-linux-<arch> from DIR; otherwise it is downloaded from the sigstore/cosign GitHub
# release. Either way it must match the checksum pinned in install.sh. --no-cosign is for hosts that already have
# the pinned cosign (/opt/rdlultra/bin/cosign), e.g. offline upgrades.
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

MANIFEST='' ARCH='' OUT_DIR='' COSIGN_DIR='' NO_COSIGN=0 TRUSTED_ROOT='' KEEP=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --manifest) MANIFEST=${2:?}; shift 2 ;;
    --arch) ARCH=${2:?}; shift 2 ;;
    --out-dir) OUT_DIR=${2:?}; shift 2 ;;
    --cosign-dir) COSIGN_DIR=${2:?}; shift 2 ;;
    --no-cosign) NO_COSIGN=1; shift ;;
    --trusted-root) TRUSTED_ROOT=${2:?}; shift 2 ;;
    --keep-images) KEEP=1; shift ;;
    -h|--help) sed -n '2,21p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need docker jq tar gzip sha256sum
[[ "$ARCH" == amd64 || "$ARCH" == arm64 ]] || die "--arch must be amd64 or arm64"
[[ -s "$MANIFEST" && -s "$MANIFEST.sigstore.json" ]] || die "--manifest FILE and FILE.sigstore.json are required"
[[ -n "$OUT_DIR" ]] || die "--out-dir is required"
[[ "$(jq -r .schema "$MANIFEST")" == "$RELEASE_SCHEMA" ]] || die "$MANIFEST is not a $RELEASE_SCHEMA manifest"
VERSION=$(jq -r .version "$MANIFEST")
is_semver "$VERSION" || die "bad version in $MANIFEST"
[[ -z "$TRUSTED_ROOT" || -s "$TRUSTED_ROOT" ]] || die "--trusted-root $TRUSTED_ROOT is missing"
grep -q 'io.containerd.snapshotter' <<< "$(docker info --format '{{json .DriverStatus}}')" \
  || die "the Docker daemon uses the classic image store; enable the containerd image store (daemon.json: {\"features\": {\"containerd-snapshotter\": true}})"

mkdir -p "$OUT_DIR"
OUT_DIR=$(cd "$OUT_DIR" && pwd)
NAME=rdlultra-$VERSION-offline-linux-$ARCH.tar.gz
STAGE=$(mktemp -d "$OUT_DIR/.bundle-$ARCH.XXXXXX")
TAGS=()
cleanup() {
  rm -rf "$STAGE"
  if (( ! KEEP )) && [[ ${#TAGS[@]} -gt 0 ]]; then docker image rm "${TAGS[@]}" >/dev/null 2>&1 || true; fi
}
trap cleanup EXIT

# ------------------------------------------------------------------------------------------------ images
log "pull ${#OUR_IMAGES[@]}+${#THIRD_PARTY[@]} images for linux/$ARCH by digest"
for key in "${OUR_IMAGES[@]}" "${THIRD_PARTY[@]}"; do
  entry=$(jq -c --arg k "$key" '.images[$k] // .thirdParty[$k] // empty' "$MANIFEST")
  [[ -n "$entry" ]] || die "manifest lacks $key"
  ref=$(jq -r .ref <<< "$entry") digest=$(jq -r .digest <<< "$entry") tag=$(jq -r '.tag // empty' <<< "$entry")
  is_digest "$digest" && [[ -n "$ref" && -n "$tag" ]] || die "manifest entry for $key needs ref, digest and tag"
  jq -e --arg a "$ARCH" '.platforms[$a].configDigest' <<< "$entry" >/dev/null || die "manifest has no linux/$ARCH data for $key"
  docker pull -q --platform "linux/$ARCH" "$ref@$digest" >/dev/null || die "cannot pull $ref@$digest"
  docker tag "$ref@$digest" "$tag"
  TAGS+=("$tag")
  note "$key: $tag ← $ref@$digest"
done
save_args=()
if grep -q -- '--platform' <<< "$(docker save --help 2>/dev/null)"; then save_args=(--platform "linux/$ARCH"); fi
log "docker save → images.tar"
docker save "${save_args[@]}" -o "$STAGE/images.tar" "${TAGS[@]}"
# every tag must be in the archive (docker-archive manifest.json; Docker Hub names may be stored fully qualified)
repotags=$(tar -xOf "$STAGE/images.tar" manifest.json | jq -r '.[].RepoTags[]?' | sed -E 's#^docker\.io/(library/)?##')
for tag in "${TAGS[@]}"; do
  grep -qxF "${tag#docker.io/}" <<< "$repotags" || die "images.tar does not contain $tag"
done

# ------------------------------------------------------------------------------------------------ cosign binary
if (( ! NO_COSIGN )); then
  cv=$(install_const COSIGN_VERSION)
  want=$(install_const "COSIGN_SHA256_$ARCH")
  [[ -n "$cv" && -n "$want" ]] || die "cannot read COSIGN_VERSION / COSIGN_SHA256_$ARCH from $INSTALL_SH"
  if [[ -n "$COSIGN_DIR" ]]; then
    cp "$COSIGN_DIR/cosign-linux-$ARCH" "$STAGE/cosign-linux-$ARCH" || die "no cosign-linux-$ARCH in $COSIGN_DIR"
  else
    need curl
    curl -fsSL --retry 3 -o "$STAGE/cosign-linux-$ARCH" "https://github.com/sigstore/cosign/releases/download/$cv/cosign-linux-$ARCH"
  fi
  got=$(sha256_of "$STAGE/cosign-linux-$ARCH")
  [[ "$got" == "$want" ]] || die "cosign-linux-$ARCH checksum $got does not match install.sh ($cv: $want)"
  chmod 0755 "$STAGE/cosign-linux-$ARCH"
  note "cosign $cv for $ARCH (sha256 pinned by install.sh)"
fi

# ------------------------------------------------------------------------------------------------ archive
cp "$MANIFEST" "$STAGE/release.json"
cp "$MANIFEST.sigstore.json" "$STAGE/release.json.sigstore.json"
[[ -z "$TRUSTED_ROOT" ]] || cp "$TRUSTED_ROOT" "$STAGE/trusted_root.json"
ENTRIES=(images.tar)
(( NO_COSIGN )) || ENTRIES+=("cosign-linux-$ARCH")
[[ -z "$TRUSTED_ROOT" ]] || ENTRIES+=(trusted_root.json)
ENTRIES+=(release.json.sigstore.json release.json)   # release.json last (see README: older installers)
GZ=(gzip -6)
if command -v pigz >/dev/null 2>&1; then GZ=(pigz -6); fi
log "archive $NAME"
tar -C "$STAGE" --owner=0 --group=0 --numeric-owner --mode=u=rwX,go=rX -cf - "${ENTRIES[@]}" | "${GZ[@]}" > "$OUT_DIR/$NAME.tmp"
mv -f "$OUT_DIR/$NAME.tmp" "$OUT_DIR/$NAME"
( cd "$OUT_DIR" && sha256sum "$NAME" > "$NAME.sha256" )
size=$(stat -c %s "$OUT_DIR/$NAME")
note "$(awk -v b="$size" 'BEGIN { printf "%.1f MB", b / 1000000 }'), sha256 $(cut -c1-16 < "$OUT_DIR/$NAME.sha256")…"
(( size < 2147483648 )) || note "warning: larger than 2 GiB — too big for a GitHub release asset; distribute it another way"
printf '%s\n' "$OUT_DIR/$NAME"
