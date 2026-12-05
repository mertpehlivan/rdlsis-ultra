#!/usr/bin/env bash
# Local, throw-away rehearsal of the release pipeline. Nothing leaves this machine: images go to a private registry
# container, signatures use a throw-away key and no transparency log, nothing is pushed or published.
#
#   infra/release/local-dry-run.sh [--port 15123] [--version 0.9.0] [--arches amd64,arm64] [--bundle] [--keep]
#
# Steps: release toolbox image → registry:2 on 127.0.0.1:<port> → docker-container buildx builder → build agent and
# backup per platform by digest (build-image.sh) → multi-arch index (merge-image.sh) → stand-ins for api/web/third-
# party and the migration tool (copies of the agent/backup index; their real builds are not needed to exercise the
# pipeline) → sign
# (sign-image.sh) → installer with embedded key (embed-pubkey.sh) → manifest (make-manifest.sh) → sign
# (sign-manifest.sh) → verify-release.sh, plus negative checks (tampered manifest, wrong key, unsigned image).
# --bundle also builds an amd64 offline bundle without the cosign binary, verifies it with `docker load` and runs
# install.sh's own offline image-id check against it. resolve-third-party.sh is exercised against Docker Hub
# (metadata only). Everything is removed at the end unless --keep.
set -Eeuo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)

PORT=15123 VERSION=0.9.0 ARCHES=amd64,arm64 BUNDLE=0 KEEP=0 INSIDE=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --port) PORT=${2:?}; shift 2 ;;
    --version) VERSION=${2:?}; shift 2 ;;
    --arches) ARCHES=${2:?}; shift 2 ;;
    --bundle) BUNDLE=1; shift ;;
    --keep) KEEP=1; shift ;;
    --inside) INSIDE=1; shift ;;
    -h|--help) sed -n '2,15p' "$0"; exit 0 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
P=rdlrel-dryrun
REG=localhost:$PORT
PFX=$REG/rdlultra-

# ================================================================================================ inside the toolbox
if (( INSIDE )); then
  # shellcheck source=infra/release/lib.sh
  . "$HERE/lib.sh"
  W=/work
  R=$HERE
  mkdir -p "$W/keys" "$W/dist" "$W/digests" "$W/CHANGELOG"
  export COSIGN_PASSWORD
  COSIGN_PASSWORD=$(head -c 24 /dev/urandom | base64)
  step() { printf '\n######## %s\n' "$*"; }

  step "throw-away signing key"
  (cd "$W/keys" && cosign generate-key-pair --output-key-prefix dryrun >/dev/null 2>&1)
  ls -l "$W/keys"

  step "builder (docker-container, network of the registry container)"
  printf '[registry."%s"]\n  http = true\n' "$REG" > "$W/buildkitd.toml"
  docker buildx create --name "$P" --driver docker-container --driver-opt "network=container:$P-registry" \
    --buildkitd-config "$W/buildkitd.toml" --bootstrap >/dev/null 2>&1
  docker buildx ls | grep -A1 "^$P"

  step "resolve-third-party.sh (Docker Hub, metadata only)"
  "$R/resolve-third-party.sh" -o "$W/third-party.real.json"
  PG=$(jq -r '.postgres.ref + ":" + .postgres.sourceTag + "@" + .postgres.digest' "$W/third-party.real.json")

  IFS=, read -r -a ARCH_LIST <<< "$ARCHES"
  declare -A IDX=()
  for name in agent backup; do
    digs=()
    for a in "${ARCH_LIST[@]}"; do
      step "build-image.sh $name linux/$a"
      extra=()
      [[ "$name" != backup ]] || extra=(--build-arg "POSTGRES_IMAGE=$PG")
      d=$("$R/build-image.sh" --name "$name" --platform "linux/$a" --repo "$PFX$name" --version "$VERSION" \
            --revision dryrun --builder "$P" "${extra[@]}" --digest-out "$W/digests/$name-$a")
      digs+=(--digest "$d")
    done
    step "merge-image.sh $name"
    IDX[$name]=$("$R/merge-image.sh" --repo "$PFX$name" --version "$VERSION" "${digs[@]}")
  done

  step "stand-ins (registry-side copies, no build): api, web, migrate and the five third-party images"
  standin() { # target-repo source-digest-ref
    docker buildx imagetools create -t "$1:$VERSION" "$2" >/dev/null 2>&1
    ref_digest "$1:$VERSION"
  }
  IDX[api]=$(standin "${PFX}api" "${PFX}agent@${IDX[agent]}")
  IDX[web]=$(standin "${PFX}web" "${PFX}backup@${IDX[backup]}")
  IDX[migrate]=$(standin "${PFX}migrate" "${PFX}backup@${IDX[backup]}")
  third='{}'
  for k in "${THIRD_PARTY[@]}"; do
    src=${PFX}backup@${IDX[backup]}; [[ $k == postgres ]] || src=${PFX}agent@${IDX[agent]}
    d=$(standin "$REG/thirdparty-${k,,}" "$src")
    third=$(jq -c --arg k "$k" --arg r "$REG/thirdparty-${k,,}" --arg d "$d" --argjson p "$(platforms_json "$REG/thirdparty-${k,,}" "$d")" \
      '. + {($k): {ref: $r, sourceTag: "standin", digest: $d, platforms: $p}}' <<< "$third")
  done
  jq . <<< "$third" > "$W/third-party.json"
  for k in "${OUR_IMAGES[@]}"; do echo "  $k ${PFX}$k@${IDX[$k]}"; done

  step "sign-image.sh (key, no transparency log)"
  "$R/sign-image.sh" --key "$W/keys/dryrun.key" --tlog false \
    "${PFX}api@${IDX[api]}" "${PFX}web@${IDX[web]}" "${PFX}agent@${IDX[agent]}" "${PFX}backup@${IDX[backup]}"     "${PFX}migrate@${IDX[migrate]}"

  step "release notes (CHANGELOG/$VERSION.{tr,en,az}.md convention)"
  printf '# %s\n\n- Deneme sürümü (yerel prova).\n' "$VERSION" > "$W/CHANGELOG/$VERSION.tr.md"
  printf '# %s\n\n- Dry-run release (local rehearsal).\n' "$VERSION" > "$W/CHANGELOG/$VERSION.en.md"
  printf '# %s\n\n- Sınaq buraxılışı (yerli məşq).\n' "$VERSION" > "$W/CHANGELOG/$VERSION.az.md"

  step "embed-pubkey.sh → dist/install.sh"
  "$R/embed-pubkey.sh" --key "$W/keys/dryrun.pub" --out "$W/dist/install.sh"
  cat "$W/dist/install.sh.sha256"

  step "make-manifest.sh"
  "$R/make-manifest.sh" --version "$VERSION" --channel stable --changelog-dir "$W/CHANGELOG" --arches "$ARCHES" \
    --image "api=${PFX}api@${IDX[api]}" --image "web=${PFX}web@${IDX[web]}" \
    --image "agent=${PFX}agent@${IDX[agent]}" --image "backup=${PFX}backup@${IDX[backup]}"     --image "migrate=${PFX}migrate@${IDX[migrate]}" \
    --third-party "$W/third-party.json" --public-key "$W/keys/dryrun.pub" --tlog false \
    --installer "$W/dist/install.sh" --source-tag "v$VERSION" -o "$W/dist/release.json"
  jq '{schema, version, channel, minFromVersion, platforms, signing, installer,
       images: (.images | map_values({ref, digest, tag, platforms: (.platforms | keys)})),
       thirdParty: (.thirdParty | map_values({ref, digest, tag}))}' "$W/dist/release.json"

  step "sign-manifest.sh"
  "$R/sign-manifest.sh" --key "$W/keys/dryrun.key" --tlog false --pub-out "$W/dist/cosign.pub" "$W/dist/release.json"
  (cd "$W/dist" && sha256sum install.sh release.json release.json.sigstore.json cosign.pub > SHA256SUMS)
  "$R/sign-manifest.sh" --key "$W/keys/dryrun.key" --tlog false "$W/dist/SHA256SUMS"
  "$R/stage-site.sh" --manifest "$W/dist/release.json" --installer "$W/dist/install.sh" --pub "$W/dist/cosign.pub" --out "$W/site"
  (cd "$W/site" && find . -type f | sort)

  step "verify-release.sh (positive)"
  "$R/verify-release.sh" --installer "$W/dist/install.sh" --key "$W/keys/dryrun.pub" --manifest "$W/dist/release.json" \
    --version "$VERSION" --checksums "$W/dist/SHA256SUMS" --check-third-party --ignore-tlog

  step "verify-release.sh (negative: each must FAIL)"
  neg() { local label=$1; shift; if "$@" >"$W/neg.log" 2>&1; then echo "  UNEXPECTED PASS: $label"; tail -n 5 "$W/neg.log"; return 1
          else echo "  rejected as expected: $label — $(grep -m1 '\[XX\]' "$W/neg.log" | sed 's/^ *//')"; fi; }
  jq '.images.api.digest = .images.web.digest' "$W/dist/release.json" > "$W/tampered.json"
  cp "$W/dist/release.json.sigstore.json" "$W/tampered.json.sigstore.json"
  neg "tampered manifest" "$R/verify-release.sh" --key "$W/keys/dryrun.pub" --manifest "$W/tampered.json" --ignore-tlog
  (cd "$W/keys" && cosign generate-key-pair --output-key-prefix other >/dev/null 2>&1)
  neg "wrong key" "$R/verify-release.sh" --key "$W/keys/other.pub" --manifest "$W/dist/release.json" --ignore-tlog
  neg "signature without transparency log, verified with tlog required" \
    "$R/verify-release.sh" --key "$W/keys/dryrun.pub" --manifest "$W/dist/release.json"
  # an unsigned image: a fresh copy with a different digest (one more tag in the index annotations)
  docker buildx imagetools create --annotation "index:org.opencontainers.image.description=unsigned" \
    -t "${PFX}agent:unsigned" "${PFX}agent@${IDX[agent]}" >/dev/null 2>&1
  UNSIGNED=$(ref_digest "${PFX}agent:unsigned")
  jq --arg d "$UNSIGNED" '.images.agent.digest = $d' "$W/dist/release.json" > "$W/unsigned.json"
  "$R/sign-manifest.sh" --key "$W/keys/dryrun.key" --tlog false "$W/unsigned.json" >/dev/null 2>&1
  neg "manifest signed, image digest unsigned ($UNSIGNED)" \
    "$R/verify-release.sh" --key "$W/keys/dryrun.pub" --manifest "$W/unsigned.json" --ignore-tlog
  neg "installer embeds a different key than --key" \
    "$R/verify-release.sh" --installer "$W/dist/install.sh" --key "$W/keys/other.pub" --manifest "$W/dist/release.json" --ignore-tlog

  step "install.sh resolve_release against the signed manifest (sourced, as installer-test.sh does)"
  mkdir -p "$W/ultra/agent" "$W/ultra/bin" "$W/ultra/config"
  bash -c '. "$1"; trap - ERR; ULTRA_HOME=$2; TLOG_FLAG=(--insecure-ignore-tlog=true); COSIGN_KEY=$3; RELEASE_MANIFEST=$4
           install_cosign() { COSIGN=$(command -v cosign); }   # the pinned release binary is not downloaded here
           resolve_release; for k in api web agent backup migrate postgres; do echo "    IMG[$k]=${IMG[$k]}"; done' \
    _ "$W/dist/install.sh" "$W/ultra" "$W/keys/dryrun.pub" "$W/dist/release.json"

  if (( BUNDLE )); then
    step "make-offline-bundle.sh (amd64, without the cosign binary)"
    "$R/make-offline-bundle.sh" --manifest "$W/dist/release.json" --arch amd64 --out-dir "$W/dist" --no-cosign
    tar -tvf "$W/dist/rdlultra-$VERSION-offline-linux-amd64.tar.gz"
    step "verify-release.sh --offline-bundle --load"
    "$R/verify-release.sh" --key "$W/keys/dryrun.pub" --offline-bundle "$W/dist/rdlultra-$VERSION-offline-linux-amd64.tar.gz" \
      --load --ignore-tlog || true   # one expected warning: no cosign binary in this bundle
    step "install.sh pull_images (offline branch) against the bundle"
    bash -c '. "$1"; trap - ERR; ULTRA_HOME=$2; OFFLINE_BUNDLE=$3; TLOG_FLAG=(--insecure-ignore-tlog=true); COSIGN_KEY=$4
             install_cosign() { COSIGN=$(command -v cosign); }
             resolve_release; pull_images
             for k in "${!IMG[@]}"; do docker image rm "$(jq -r "(.images.$k // .thirdParty.$k).tag" "$MANIFEST")" >/dev/null 2>&1 || true; done' \
      _ "$W/dist/install.sh" "$W/ultra" "$W/dist/rdlultra-$VERSION-offline-linux-amd64.tar.gz" "$W/keys/dryrun.pub"
  fi
  step "done"
  exit 0
fi

# ================================================================================================ host side
command -v docker >/dev/null || { echo "docker is required" >&2; exit 1; }
hostpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1"; fi; }
export MSYS_NO_PATHCONV=1   # Git Bash on Windows: keep /work, /repo and the socket path as they are
WORK=$(mktemp -d "${TMPDIR:-/tmp}/$P.XXXXXX")
cleanup() {
  local rc=$?
  if (( KEEP )); then echo "kept: containers $P-registry/$P-toolbox, builder $P, work dir $WORK"; return; fi
  docker exec "$P-toolbox" docker buildx rm "$P" >/dev/null 2>&1 || true
  docker rm -f "$P-toolbox" "$P-registry" "buildx_buildkit_${P}0" >/dev/null 2>&1 || true
  docker volume rm "buildx_buildkit_${P}0_state" >/dev/null 2>&1 || true
  docker image rm "$P-toolbox:local" >/dev/null 2>&1 || true
  docker images -q --filter "reference=$REG/*" | sort -u | xargs -r docker image rm -f >/dev/null 2>&1 || true
  rm -rf "$WORK"
  echo "cleaned up (registry, builder, toolbox, throw-away keys, work dir); exit $rc"
}
trap cleanup EXIT

echo "######## release toolbox"
docker build -q -f "$(hostpath "$HERE/toolbox.Dockerfile")" -t "$P-toolbox:local" "$(hostpath "$HERE")" >/dev/null
echo "######## registry:2 on 127.0.0.1:$PORT"
docker run -d --name "$P-registry" -e "REGISTRY_HTTP_ADDR=:$PORT" -p "127.0.0.1:$PORT:$PORT" \
  registry:2@sha256:a3d8aaa63ed8681a604f1dea0aa03f100d5895b6a58ace528858a7b332415373 >/dev/null
docker run -d --name "$P-toolbox" --network "container:$P-registry" \
  -v /var/run/docker.sock:/var/run/docker.sock -v "$(hostpath "$REPO"):/repo:ro" -v "$(hostpath "$WORK"):/work" \
  --entrypoint sleep "$P-toolbox:local" infinity >/dev/null
args=(--port "$PORT" --version "$VERSION" --arches "$ARCHES")
(( ! BUNDLE )) || args+=(--bundle)
docker exec "$P-toolbox" bash /repo/infra/release/local-dry-run.sh --inside "${args[@]}"
