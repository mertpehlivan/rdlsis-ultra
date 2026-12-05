#!/bin/sh
# Integration test: real docker-socket-proxy with infra/socket-proxy/haproxy.cfg.template, Go test client in a
# container on the same throw-away network. Touches nothing but its own "ultra-it-*" resources.
#   agent/scripts/integration.sh            (from the repository root; needs Docker)
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
NET=ultra-it-net
PROXY=ultra-it-proxy
VOL=ultra-it-vol
GO_IMAGE=${GO_IMAGE:-golang:1.27-alpine}
IMG=${ULTRA_IT_IMAGE:-alpine:3.22}
PROXY_IMAGE=${PROXY_IMAGE:-tecnativa/docker-socket-proxy:latest}
SOCK=${DOCKER_SOCK:-/var/run/docker.sock}

cleanup() {
  docker rm -f "$PROXY" >/dev/null 2>&1 || true
  docker ps -aq --filter label=net.rdlultra.job=it | xargs -r docker rm -f >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
  docker volume rm "$VOL" >/dev/null 2>&1 || true
  docker volume ls -q --filter label=net.rdlultra.job=it | xargs -r docker volume rm >/dev/null 2>&1 || true
}
trap cleanup EXIT
cleanup

docker network create "$NET" >/dev/null
docker volume create "$VOL" >/dev/null
docker pull -q "$IMG" >/dev/null
# same hardening as in compose.prod.yaml
docker run -d --name "$PROXY" --network "$NET" --read-only --tmpfs /tmp --tmpfs /run --tmpfs /var/lib/haproxy \
  --cap-drop ALL --security-opt no-new-privileges:true -e LOG_LEVEL=warning \
  -v "$SOCK:/var/run/docker.sock:ro" \
  -v "$ROOT/infra/socket-proxy/haproxy.cfg.template:/usr/local/etc/haproxy/haproxy.cfg.template:ro" \
  "$PROXY_IMAGE" >/dev/null
sleep 2
docker logs "$PROXY" 2>&1 | grep -iE 'alert|error' && { echo "proxy config rejected" >&2; exit 1; }

docker run --rm --network "$NET" -v "$ROOT/agent:/src" -v ultra-gocache:/root/.cache -w /src \
  -e ULTRA_IT_DOCKER_HOST="tcp://$PROXY:2375" -e ULTRA_IT_IMAGE="$IMG" -e ULTRA_IT_VOLUME="$VOL" \
  "$GO_IMAGE" go test -count=1 -tags integration -v ./internal/docker/ 2>&1
n=$(docker volume ls -q --filter label=net.rdlultra.kept-before-restore=it | wc -l)
[ "$n" -ge 1 ] || { echo "labelled volume was not created through the proxy" >&2; exit 1; }
echo "labelled volume(s) created through the proxy: $n"
