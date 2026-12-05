#!/usr/bin/env bash
# Shared helpers for the release scripts in infra/release (sourced, never executed).
# Requirements: bash 4+, jq, coreutils; registry lookups use `docker buildx imagetools`.
# shellcheck disable=SC2034 # constants are used by the scripts that source this file

RELEASE_SCHEMA=rdlultra.release/v1
# Our images (install.sh resolve_release: .images.<key>) and third-party images (.thirdParty.<key>), in install.sh order.
OUR_IMAGES=(api web agent backup migrate)
THIRD_PARTY=(postgres valkey seaweedfs caddy socketProxy)
# Vendor-side images built and signed with the release but NOT part of the institution bundle (not in the release
# manifest, not in the offline bundle): the K28 fleet board (fleet/README.md).
VENDOR_IMAGES=(fleet)
RELEASE_ARCHES=(amd64 arm64)
CHANNELS=(stable lts)

RELEASE_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO_ROOT=$(cd "$RELEASE_DIR/../.." && pwd)
INSTALL_SH=$REPO_ROOT/infra/install/install.sh

log()  { printf '==> %s\n' "$*" >&2; }
note() { printf '    %s\n' "$*" >&2; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
need() { local c; for c in "$@"; do command -v "$c" >/dev/null 2>&1 || die "'$c' is required"; done; }

# ------------------------------------------------------------------------------------------------ versions
is_semver() { [[ "$1" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; }
# semver_cmp a b → prints -1, 0 or 1
semver_cmp() {
  local IFS=. i
  local -a a b
  read -r -a a <<< "$1"; read -r -a b <<< "$2"
  for i in 0 1 2; do
    if (( a[i] < b[i] )); then echo -1; return; fi
    if (( a[i] > b[i] )); then echo 1; return; fi
  done
  echo 0
}
# N-1 rule (kurulum-yonetimi.md §6): an installation may move directly from the previous minor (any patch) or from
# an earlier patch of the same minor. X.0.0 cannot be derived (the last minor of X-1 is unknown) and must be given.
default_min_from() {
  local IFS=. major minor patch
  read -r major minor patch <<< "$1"
  : "$patch"
  if (( minor > 0 )); then printf '%s.%s.0' "$major" "$((minor - 1))"; else return 1; fi
}
is_channel() { local c; for c in "${CHANNELS[@]}"; do [[ "$1" == "$c" ]] && return 0; done; return 1; }

# ------------------------------------------------------------------------------------------------ install.sh contract
# value of a top-level NAME=value constant in install.sh (single source of truth for the cosign pin)
install_const() { sed -n "s/^$1=//p" "$INSTALL_SH" | head -n1; }

# ------------------------------------------------------------------------------------------------ registry
is_digest() { [[ "$1" =~ ^sha256:[0-9a-f]{64}$ ]]; }
# strip tag and digest from an image reference (keeps a registry port: host:5000/x:tag → host:5000/x)
ref_repo() {
  local r=${1%%@*} last
  last=${r##*/}
  if [[ "$last" == *:* ]]; then r=${r%:*}; fi
  printf '%s' "$r"
}
# raw manifest/index JSON for a reference
raw_manifest() { docker buildx imagetools inspect --raw "$1"; }
# digest of the top-level manifest/index a reference points to
ref_digest() {
  local d
  d=$(docker buildx imagetools inspect --format '{{json .Manifest}}' "$1" | jq -r '.digest // empty') || return 1
  is_digest "$d" || return 1
  printf '%s' "$d"
}
# platforms_json REPO DIGEST → {"amd64":{"manifestDigest":…,"configDigest":…},"arm64":{…}} for the linux platforms of
# RELEASE_ARCHES that the image provides (attestation manifests are skipped). The per-platform values are what a
# loaded offline image is checked against (configDigest: classic image store; manifestDigest: containerd store).
platforms_json() {
  local repo=$1 digest=$2 raw mt out='{}' arch m cfg
  raw=$(raw_manifest "$repo@$digest") || return 1
  mt=$(jq -r '.mediaType // empty' <<< "$raw")
  case "$mt" in
    application/vnd.oci.image.index.v1+json|application/vnd.docker.distribution.manifest.list.v2+json)
      for arch in "${RELEASE_ARCHES[@]}"; do
        m=$(jq -r --arg a "$arch" '[.manifests[] | select(.platform.os == "linux" and .platform.architecture == $a
              and ((.platform.variant // "") | test("^(|v8)$")))][0].digest // empty' <<< "$raw")
        [[ -n "$m" ]] || continue
        cfg=$(raw_manifest "$repo@$m" | jq -r '.config.digest // empty') || return 1
        is_digest "$cfg" || return 1
        out=$(jq -c --arg a "$arch" --arg m "$m" --arg c "$cfg" '. + {($a): {manifestDigest: $m, configDigest: $c}}' <<< "$out")
      done ;;
    *)
      # single-platform image: the architecture comes from its config
      cfg=$(jq -r '.config.digest // empty' <<< "$raw")
      arch=$(docker buildx imagetools inspect --format '{{json .Image}}' "$repo@$digest" | jq -r '.architecture // empty')
      is_digest "$cfg" && [[ -n "$arch" ]] || return 1
      out=$(jq -c --arg a "$arch" --arg m "$digest" --arg c "$cfg" '{($a): {manifestDigest: $m, configDigest: $c}}' <<< '{}') ;;
  esac
  printf '%s' "$out"
}

# ------------------------------------------------------------------------------------------------ cosign
COSIGN_BIN=${COSIGN_BIN:-cosign}
# cosign --key argument: an explicit file, else the private key in $COSIGN_PRIVATE_KEY (GitHub secret)
cosign_key_arg() {
  if [[ -n "${1:-}" ]]; then printf '%s' "$1"
  elif [[ -n "${COSIGN_PRIVATE_KEY:-}" ]]; then printf 'env://COSIGN_PRIVATE_KEY'
  else die "no signing key: pass --key FILE or set COSIGN_PRIVATE_KEY (and COSIGN_PASSWORD)"; fi
}
# signing-config arguments. tlog=true: cosign's default (public-good Rekor, recorded in the transparency log).
# tlog=false: a signing config without transparency-log/timestamp services (private/air-gapped pipelines; installs
# then need ULTRA_COSIGN_IGNORE_TLOG=1). cosign v3 rejects the older --tlog-upload=false.
SIGN_ARGS=() VERIFY_ARGS=() SIGNING_CONFIG_DIR=''
set_tlog_mode() { # true|false → SIGN_ARGS, VERIFY_ARGS
  case "$1" in
    true) SIGN_ARGS=() VERIFY_ARGS=() ;;
    false)
      if [[ -z "$SIGNING_CONFIG_DIR" ]]; then
        SIGNING_CONFIG_DIR=$(mktemp -d)
        # shellcheck disable=SC2064 # expand now: the directory name is fixed
        trap "rm -rf '$SIGNING_CONFIG_DIR'" EXIT
        "$COSIGN_BIN" signing-config create --out "$SIGNING_CONFIG_DIR/signing-config.json" >/dev/null \
          || die "cosign signing-config create failed"
      fi
      SIGN_ARGS=(--signing-config "$SIGNING_CONFIG_DIR/signing-config.json")
      VERIFY_ARGS=(--insecure-ignore-tlog=true) ;;
    *) die "--tlog must be true or false (got '$1')" ;;
  esac
}
# public key (PEM) for the signing key
cosign_public_key() { "$COSIGN_BIN" public-key --key "$(cosign_key_arg "${1:-}")"; }
sha256_of() { sha256sum "$1" | awk '{print $1}'; }
