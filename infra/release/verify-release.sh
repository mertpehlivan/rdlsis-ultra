#!/usr/bin/env bash
# Verify a release exactly the way install.sh does before it starts anything (K29), without installing.
#
#   infra/release/verify-release.sh --key cosign.pub --manifest release.json            # local manifest + .sigstore.json
#   infra/release/verify-release.sh --installer install.sh --url https://get.example.org --channel stable
#   infra/release/verify-release.sh --key cosign.pub --offline-bundle rdlultra-1.4.0-offline-linux-amd64.tar.gz [--load]
#
# Options
#   --key FILE            release public key (cosign.pub)
#   --installer FILE      take the key embedded in a distributable install.sh (and check it is the same as --key)
#   --manifest FILE       signed manifest (FILE + FILE.sigstore.json)
#   --url BASE            download like install.sh: BASE/channels/<channel>.json or BASE/releases/<version>.json
#   --channel stable|lts  with --url (default stable)
#   --version X.Y.Z       expected version (install.sh --version)
#   --registry HOST/PATH  verify our images through a mirror (install.sh --registry), e.g. after `cosign copy`
#   --offline-bundle FILE check an air-gapped bundle (install.sh --offline-bundle); --load also runs `docker load`
#                         and compares every image id with the signed manifest, as install.sh does
#   --arch amd64|arm64    architecture of the bundle (default: from the bundle, else this machine)
#   --checksums FILE      verify FILE.sigstore.json and every listed file present next to FILE (SHA256SUMS)
#   --check-third-party   also resolve every third-party digest in its registry (install.sh pulls them)
#   --skip-images         do not contact the registry for image signatures (manifest checks only)
#   --ignore-tlog         releases signed without the transparency log (same as ULTRA_COSIGN_IGNORE_TLOG=1)
#   --install-sh FILE     installer whose pinned cosign checksums apply (default: infra/install/install.sh)
# Needs cosign (COSIGN_BIN), jq, tar, sha256sum; docker for --load / --check-third-party. Exit 0 only if every check passed.
# shellcheck disable=SC2015 # "check && ok … || bad …": ok/bad/die only print (or exit) and never fail
set -Euo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

KEY='' INSTALLER='' MANIFEST_IN='' URL='' CHANNEL=stable VERSION_PIN='' REGISTRY='' BUNDLE='' LOAD=0 ARCH=''
CHECKSUMS='' CHECK_THIRD=0 SKIP_IMAGES=0 IGNORE_TLOG=${ULTRA_COSIGN_IGNORE_TLOG:-0}
while [[ $# -gt 0 ]]; do
  case "$1" in
    --key) KEY=${2:?}; shift 2 ;;
    --installer) INSTALLER=${2:?}; shift 2 ;;
    --manifest) MANIFEST_IN=${2:?}; shift 2 ;;
    --url) URL=${2%/}; shift 2 ;;
    --channel) CHANNEL=${2:?}; shift 2 ;;
    --version) VERSION_PIN=${2:?}; shift 2 ;;
    --registry) REGISTRY=${2%/}; shift 2 ;;
    --offline-bundle) BUNDLE=${2:?}; shift 2 ;;
    --load) LOAD=1; shift ;;
    --arch) ARCH=${2:?}; shift 2 ;;
    --checksums) CHECKSUMS=${2:?}; shift 2 ;;
    --check-third-party) CHECK_THIRD=1; shift ;;
    --skip-images) SKIP_IMAGES=1; shift ;;
    --ignore-tlog) IGNORE_TLOG=1; shift ;;
    --install-sh) INSTALL_SH=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need "$COSIGN_BIN" jq tar sha256sum

N_FAIL=0 N_WARN=0
ok()   { printf '  [ok] %s\n' "$1"; }
bad()  { printf '  [XX] %s\n' "$1"; N_FAIL=$((N_FAIL + 1)); }
warn() { printf '  [!!] %s\n' "$1"; N_WARN=$((N_WARN + 1)); }
step() { printf '\n==> %s\n' "$1"; }
WORK=$(mktemp -d)
LOADED=()
cleanup() {
  rm -rf "$WORK"
  if [[ ${#LOADED[@]} -gt 0 ]]; then docker image rm "${LOADED[@]}" >/dev/null 2>&1 || true; fi
}
trap cleanup EXIT

TLOG_FLAG=()
[[ "$IGNORE_TLOG" != 1 ]] || TLOG_FLAG=(--insecure-ignore-tlog=true)

# ------------------------------------------------------------------------------------------------ key
step "Release key"
if [[ -n "$INSTALLER" ]]; then
  emb=$(bash -c '. "$1" >/dev/null 2>&1; printf "%s" "$ULTRA_COSIGN_PUBKEY"' _ "$INSTALLER")
  if [[ "$emb" == *'BEGIN PUBLIC KEY'* ]]; then
    printf '%s\n' "$emb" > "$WORK/installer.pub"
    ok "key embedded in $(basename "$INSTALLER") (sha256 $(sha256_of "$WORK/installer.pub" | cut -c1-16)…)"
    if [[ -f "$INSTALLER.sha256" ]]; then
      if (cd "$(dirname "$INSTALLER")" && sha256sum -c --status "$(basename "$INSTALLER").sha256"); then ok "$(basename "$INSTALLER").sha256 matches"
      else bad "$(basename "$INSTALLER").sha256 does not match"; fi
    fi
    if [[ -n "$KEY" ]]; then
      if [[ "$(cat "$KEY")" == "$emb" ]]; then ok "embedded key equals --key"; else bad "embedded key differs from --key"; fi
    fi
    KEY=$WORK/installer.pub
  else
    bad "$INSTALLER embeds no public key (ULTRA_COSIGN_PUBKEY is empty)"
  fi
fi
[[ -n "$KEY" && -r "$KEY" ]] && grep -q 'BEGIN PUBLIC KEY' "$KEY" || die "a PEM public key is required (--key or --installer)"
ok "using $KEY"

# ------------------------------------------------------------------------------------------------ manifest checks
verify_manifest() { # file label extra-cosign-args… — the checks of install.sh resolve_release
  local m=$1 label=$2 out key ref digest v; shift 2
  if out=$("$COSIGN_BIN" verify-blob --key "$KEY" --bundle "$m.sigstore.json" "$@" "${TLOG_FLAG[@]}" "$m" 2>&1); then
    ok "$label: manifest signature valid"
  else
    bad "$label: manifest signature is NOT valid ($(printf '%s' "$out" | tail -n1))"; return
  fi
  [[ "$(jq -r .schema "$m")" == "$RELEASE_SCHEMA" ]] && ok "$label: schema $RELEASE_SCHEMA" || bad "$label: unknown schema"
  v=$(jq -r .version "$m")
  if is_semver "$v"; then ok "$label: version $v"; else bad "$label: invalid version '$v'"; fi
  [[ -z "$VERSION_PIN" || "$VERSION_PIN" == "$v" ]] || bad "$label: manifest is for $v, not $VERSION_PIN"
  if is_channel "$(jq -r '.channel // ""' "$m")"; then ok "$label: channel $(jq -r .channel "$m")"; else bad "$label: channel must be stable|lts"; fi
  local mf; mf=$(jq -r '.minFromVersion // ""' "$m")
  if is_semver "$mf" && is_semver "$v" && [[ "$(semver_cmp "$mf" "$v")" == -1 ]]; then ok "$label: minFromVersion $mf (N-1 rule)"
  else bad "$label: minFromVersion '$mf' must be X.Y.Z lower than the version"; fi
  local l missing=''
  for l in tr en az; do [[ -n "$(jq -r --arg l "$l" '.changelog[$l] // ""' "$m")" ]] || missing+=" $l"; done
  [[ -z "$missing" ]] && ok "$label: changelog tr/en/az" || bad "$label: changelog missing:$missing"
  for key in "${OUR_IMAGES[@]}"; do
    ref=$(jq -r --arg k "$key" '.images[$k].ref // empty' "$m"); digest=$(jq -r --arg k "$key" '.images[$k].digest // empty' "$m")
    [[ -n "$ref" ]] && is_digest "$digest" || bad "$label: release manifest lacks a digest for $key"
  done
  for key in "${THIRD_PARTY[@]}"; do
    ref=$(jq -r --arg k "$key" '.thirdParty[$k].ref // empty' "$m"); digest=$(jq -r --arg k "$key" '.thirdParty[$k].digest // empty' "$m")
    [[ -n "$ref" ]] && is_digest "$digest" || bad "$label: release manifest lacks a digest for $key"
  done
}

# install.sh: our images by (optionally mirrored) repository + digest, verified with cosign verify --key
verify_images() { # manifest
  local m=$1 key ref digest
  for key in "${OUR_IMAGES[@]}"; do
    ref=$(jq -r --arg k "$key" '.images[$k].ref // empty' "$m"); digest=$(jq -r --arg k "$key" '.images[$k].digest // empty' "$m")
    [[ -n "$ref" ]] && is_digest "$digest" || continue
    [[ -z "$REGISTRY" ]] || ref="$REGISTRY/${ref##*/}"
    ref=$(ref_repo "$ref")
    if "$COSIGN_BIN" verify --key "$KEY" "${TLOG_FLAG[@]}" "$ref@$digest" >/dev/null 2>&1; then ok "$key: signature valid ($ref@${digest:0:19}…)"
    else bad "$key: signature verification FAILED for $ref@$digest"; fi
  done
  (( CHECK_THIRD )) || return 0
  need docker
  for key in "${THIRD_PARTY[@]}"; do
    ref=$(jq -r --arg k "$key" '.thirdParty[$k].ref // empty' "$m"); digest=$(jq -r --arg k "$key" '.thirdParty[$k].digest // empty' "$m")
    if [[ "$(ref_digest "${ref%%@*}@$digest" 2>/dev/null)" == "$digest" ]]; then ok "$key: ${ref%%@*}@${digest:0:19}… resolvable"
    else bad "$key: ${ref%%@*}@$digest not found in its registry"; fi
  done
}

# ------------------------------------------------------------------------------------------------ online / local manifest
if [[ -n "$MANIFEST_IN" || -n "$URL" ]]; then
  step "Release manifest"
  M=$WORK/release.json
  if [[ -n "$MANIFEST_IN" ]]; then
    cp "$MANIFEST_IN" "$M" && cp "$MANIFEST_IN.sigstore.json" "$M.sigstore.json" || die "need $MANIFEST_IN and $MANIFEST_IN.sigstore.json"
  else
    need curl
    is_channel "$CHANNEL" || die "--channel must be stable or lts"
    path="channels/$CHANNEL.json"; [[ -z "$VERSION_PIN" ]] || path="releases/$VERSION_PIN.json"
    curl -fsSL -o "$M" "$URL/$path" && curl -fsSL -o "$M.sigstore.json" "$URL/$path.sigstore.json" || die "cannot download $URL/$path"
    ok "downloaded $URL/$path"
  fi
  verify_manifest "$M" manifest
  if (( ! SKIP_IMAGES )) && (( N_FAIL == 0 )); then step "Image signatures"; verify_images "$M"; fi
fi

# ------------------------------------------------------------------------------------------------ offline bundle
if [[ -n "$BUNDLE" ]]; then
  step "Offline bundle $(basename "$BUNDLE")"
  # shellcheck disable=SC1090 # the installer under test (default infra/install/install.sh)
  if why=$( ( . "$INSTALL_SH">/dev/null 2>&1; trap - ERR; tar_entries_safe "$BUNDLE" ) ); then ok "archive structure is safe (install.sh tar_entries_safe)"
  else bad "bundle rejected: $why"; fi
  entries=$(tar -tf "$BUNDLE" 2>/dev/null || true)
  for e in release.json release.json.sigstore.json images.tar; do
    grep -qxF "$e" <<< "$entries" && ok "contains $e" || bad "missing $e"
  done
  if [[ -z "$ARCH" ]]; then ARCH=$(grep -oE '^cosign-linux-(amd64|arm64)$' <<< "$entries" | sed 's/cosign-linux-//' | head -n1); fi
  if [[ -z "$ARCH" ]]; then ARCH=$(grep -oE 'linux-(amd64|arm64)' <<< "$(basename "$BUNDLE")" | sed 's/linux-//' | head -n1); fi
  if [[ -z "$ARCH" ]]; then case "$(uname -m)" in aarch64|arm64) ARCH=arm64 ;; *) ARCH=amd64 ;; esac; fi
  ok "architecture: $ARCH"
  B=$WORK/bundle; mkdir -p "$B"
  if (( N_FAIL == 0 )) && tar -xf "$BUNDLE" -C "$B" --no-same-owner --no-same-permissions; then
    extra=(--offline=true)
    [[ ! -s "$B/trusted_root.json" ]] || extra+=(--trusted-root "$B/trusted_root.json")
    verify_manifest "$B/release.json" bundle "${extra[@]}"
    if [[ -f "$B/cosign-linux-$ARCH" ]]; then
      want=$(sed -n "s/^COSIGN_SHA256_$ARCH=//p" "$INSTALL_SH" | head -n1)
      [[ "$(sha256_of "$B/cosign-linux-$ARCH")" == "$want" ]] && ok "cosign-linux-$ARCH matches the checksum pinned in install.sh" \
        || bad "cosign-linux-$ARCH does not match the checksum pinned in install.sh"
    else
      warn "no cosign-linux-$ARCH: only hosts that already have the pinned cosign can install from this bundle"
    fi
    if jq -r '.[].RepoTags[]?' < <(tar -xOf "$B/images.tar" manifest.json 2>/dev/null) | sed -E 's#^docker\.io/(library/)?##' > "$WORK/tags"; then
      for key in "${OUR_IMAGES[@]}" "${THIRD_PARTY[@]}"; do
        tag=$(jq -r --arg k "$key" '(.images[$k] // .thirdParty[$k]).tag // empty' "$B/release.json")
        [[ -n "$tag" ]] && grep -qxF "${tag#docker.io/}" "$WORK/tags" && ok "images.tar has $key ($tag)" || bad "images.tar lacks $key (${tag:-no tag in manifest})"
      done
    else
      bad "images.tar has no manifest.json (not a docker save archive)"
    fi
    if (( LOAD )) && (( N_FAIL == 0 )); then
      need docker
      step "docker load + image ids (install.sh pull_images, offline branch)"
      docker load -q -i "$B/images.tar" >/dev/null || bad "docker load failed"
      for key in "${OUR_IMAGES[@]}" "${THIRD_PARTY[@]}"; do
        e=$(jq -c --arg k "$key" '.images[$k] // .thirdParty[$k]' "$B/release.json")
        tag=$(jq -r .tag <<< "$e")
        LOADED+=("$tag")
        got=$(docker image inspect -f '{{.Id}}' "$tag" 2>/dev/null || true)
        # same accepted set as install.sh: configDigest (classic store) or manifest/index digest (containerd store)
        if jq -e --arg a "$ARCH" --arg g "$got" '$g != "" and ($g == .platforms[$a].configDigest or $g == .platforms[$a].manifestDigest
              or $g == .digest or $g == .configDigest)' <<< "$e" >/dev/null; then ok "$key: id $got matches the signed manifest"
        else bad "$key: image $tag id '${got:-none}' does not match the signed manifest"; fi
      done
    fi
  fi
fi

# ------------------------------------------------------------------------------------------------ checksums
if [[ -n "$CHECKSUMS" ]]; then
  step "Checksums $(basename "$CHECKSUMS")"
  if "$COSIGN_BIN" verify-blob --key "$KEY" --bundle "$CHECKSUMS.sigstore.json" "${TLOG_FLAG[@]}" "$CHECKSUMS" >/dev/null 2>&1; then ok "signature valid"
  else bad "signature on $CHECKSUMS is NOT valid"; fi
  dir=$(dirname "$CHECKSUMS")
  while read -r sum file; do
    file=${file#\*}
    if [[ ! -f "$dir/$file" ]]; then warn "$file listed but not present (skipped)"; continue; fi
    [[ "$(sha256_of "$dir/$file")" == "$sum" ]] && ok "$file" || bad "$file: checksum mismatch"
  done < "$CHECKSUMS"
fi

[[ -n "$MANIFEST_IN$URL$BUNDLE$CHECKSUMS" ]] || die "nothing to verify: give --manifest, --url, --offline-bundle or --checksums"
printf '\n  Summary: %d problem(s), %d warning(s)\n' "$N_FAIL" "$N_WARN"
(( N_FAIL == 0 ))
