#!/usr/bin/env bash
# Resolve the third-party images of the stack to immutable digests (release manifest .thirdParty).
#
#   infra/release/resolve-third-party.sh [--compose FILE] [--image key=ref:tag]… [-o third-party.json]
#
# The image names and tags come from the defaults in infra/compose.prod.yaml (e.g. ${POSTGRES_IMAGE:-postgres:17-alpine}),
# so the compose file stays the single place where a third-party version is chosen. --image overrides one entry.
# Output: {"postgres": {"ref": "postgres", "sourceTag": "17-alpine", "digest": "sha256:…",
#                       "platforms": {"amd64": {"manifestDigest": …, "configDigest": …}, "arm64": {…}}}, …}
# Needs registry access (docker buildx imagetools) and jq.
set -Eeuo pipefail
# shellcheck source=infra/release/lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

COMPOSE=$REPO_ROOT/infra/compose.prod.yaml OUT=-
declare -A OVERRIDE=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --compose) COMPOSE=${2:?}; shift 2 ;;
    --image) OVERRIDE[${2%%=*}]=${2#*=}; shift 2 ;;
    -o|--out) OUT=${2:?}; shift 2 ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done
need jq docker

declare -A ENVVAR=([postgres]=POSTGRES_IMAGE [valkey]=VALKEY_IMAGE [seaweedfs]=SEAWEEDFS_IMAGE [caddy]=CADDY_IMAGE
                   [socketProxy]=SOCKET_PROXY_IMAGE)
json='{}'
for key in "${THIRD_PARTY[@]}"; do
  src=${OVERRIDE[$key]:-}
  if [[ -z "$src" ]]; then
    src=$(sed -n "s/.*image: \${${ENVVAR[$key]}:-\([^}]*\)}.*/\1/p" "$COMPOSE" | head -n1)
    [[ -n "$src" ]] || die "no default for \${${ENVVAR[$key]}} in $COMPOSE"
  fi
  repo=$(ref_repo "$src")
  tag=${src#"$repo"}; tag=${tag#:}; tag=${tag%%@*}
  [[ "$tag" != latest && -n "$tag" ]] || note "warning: $key uses '${tag:-latest}' — the release pins whatever it points to today"
  digest=$(ref_digest "$src") || die "cannot resolve $src"
  plats=$(platforms_json "$repo" "$digest") || die "cannot read platforms of $repo@$digest"
  for a in "${RELEASE_ARCHES[@]}"; do
    jq -e --arg a "$a" 'has($a)' <<< "$plats" >/dev/null || die "$src has no linux/$a image"
  done
  json=$(jq -c --arg k "$key" --arg r "$repo" --arg t "$tag" --arg d "$digest" --argjson p "$plats" \
    '. + {($k): {ref: $r, sourceTag: $t, digest: $d, platforms: $p}}' <<< "$json")
  log "$key: $repo:$tag → $digest"
done
if [[ "$OUT" == - ]]; then jq . <<< "$json"; else jq . <<< "$json" > "$OUT"; fi
