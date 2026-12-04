#!/bin/sh
# Version upgrade (PLAN K15) — break-glass fallback until the agent's update.run (O5, K33):
# pre-backup → migration rehearsal on a copy → upgrade → health gate → rollback.
#   upgrade.sh <new-version> [--dry-run]
# Installed layout (/opt/rdlultra): images are pinned by digest, so the new digests must be given explicitly,
# copied from the signed release manifest (K29 — never run an unverified image):
#   NEW_API_IMAGE=ghcr.io/rdlultra/api@sha256:… NEW_WEB_IMAGE=ghcr.io/rdlultra/web@sha256:… upgrade.sh 1.4.0
# Supported path: N-1 → N (same major, minor +0/+1). Older installations upgrade one minor at a time.
set -eu
umask 077
SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=infra/backup/lib.sh
. "$SCRIPT_DIR/../backup/lib.sh"
cd "$SCRIPT_DIR/.."
ultra_layout
NEW=${1:?usage: upgrade.sh <new-version> [--dry-run]}
DRY=${2:-}
printf '%s' "$NEW" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || die "version must be x.y.z"
CUR=$(env_value ULTRA_VERSION)
log() { echo "[upgrade $CUR → $NEW] $*"; }

if [ "$LAYOUT" = installed ]; then
  : "${NEW_API_IMAGE:?set NEW_API_IMAGE=<registry>/api@sha256:… from the signed release manifest}"
  : "${NEW_WEB_IMAGE:?set NEW_WEB_IMAGE=<registry>/web@sha256:… from the signed release manifest}"
  for ref in "$NEW_API_IMAGE" "$NEW_WEB_IMAGE"; do
    case "$ref" in *@sha256:*) ;; *) die "$ref is not pinned by digest" ;; esac
  done
  API_REF=$NEW_API_IMAGE WEB_REF=$NEW_WEB_IMAGE
else
  REGISTRY=$(env_value REGISTRY); REGISTRY=${REGISTRY:-rdlultra}
  API_REF="$REGISTRY/api:$NEW" WEB_REF="$REGISTRY/web:$NEW"
fi

# ---- 1. version window
major() { echo "$1" | cut -d. -f1; }
minor() { echo "$1" | cut -d. -f2; }
if [ "$(major "$NEW")" != "$(major "$CUR")" ] || [ $(( $(minor "$NEW") - $(minor "$CUR") )) -gt 1 ] \
   || [ $(( $(minor "$NEW") - $(minor "$CUR") )) -lt 0 ]; then
  echo "unsupported path $CUR → $NEW (only N-1 → N within a major; see release notes)" >&2
  exit 2
fi
# offline bundles: images loaded with `docker load` are used as they are (pinned by digest either way)
for ref in "$API_REF" "$WEB_REF"; do
  docker image inspect "$ref" >/dev/null 2>&1 || docker pull -q "$ref" >/dev/null || die "cannot pull $ref"
done

# ---- 2. pre-upgrade backup
log "pre-upgrade backup"
$COMPOSE exec -T backup sh /scripts/backup.sh
PRE=$(tr -d ' \n\r' < "$BACKUP_DIR/base/LATEST")
validate_backup_id "$PRE"
verify_backup "$BACKUP_DIR/base/$PRE"
log "backup $PRE"

# ---- 3. migration rehearsal on a copy of the database
log "rehearsing migrations on a copy"
NET=ultra-rehearsal-$$
WORK=$(mktemp -d "${ULTRA_HOME}/agent/rehearsal.XXXXXX" 2>/dev/null || mktemp -d)
chmod 700 "$WORK"
docker network create --internal --label net.rdlultra.managed=true "$NET" >/dev/null
cleanup() {
  docker rm -f -v "$NET-db" "$NET-kv" "$NET-api" >/dev/null 2>&1 || true   # -v: anonymous data volumes too
  docker network rm "$NET" >/dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap cleanup EXIT
SRC_ABS=$(realpath "$BACKUP_DIR/base/$PRE")
FORMAT=$(backup_format "$SRC_ABS")
DECRYPT=$(decrypt_cmd "$FORMAT")
IDMOUNT=$(identity_mount "$FORMAT")
# shellcheck disable=SC2086 # IDMOUNT is a fixed "-v path:path:ro" pair or empty
docker run -d --name "$NET-db" --network "$NET" --entrypoint docker-entrypoint.sh -e POSTGRES_PASSWORD=rehearsal \
  -e POSTGRES_USER=rdlultra -e POSTGRES_DB=rdlultra -v "$SRC_ABS":/src:ro $IDMOUNT "$TOOLS_IMAGE" postgres >/dev/null
# the pinned valkey image of this installation (present on the host, also offline)
KV_IMAGE=$(env_value VALKEY_IMAGE); KV_IMAGE=${KV_IMAGE:-valkey/valkey:8-alpine}
docker run -d --name "$NET-kv" --network "$NET" "$KV_IMAGE" >/dev/null
# TCP, not the socket: the entrypoint's temporary init server (socket only, before the database exists) must
# not count as ready
until docker exec "$NET-db" pg_isready -h 127.0.0.1 -U rdlultra -d rdlultra >/dev/null 2>&1; do sleep 1; done
docker exec -u 0 -e ART=rdlultra.dump -e BACKUP_PASSPHRASE "$NET-db" sh -c \
  "set -eo pipefail; $DECRYPT | pg_restore -U rdlultra -d rdlultra --no-owner --exit-on-error"
# secrets reach the rehearsal API as a Spring config tree (files), never as environment values
mkdir "$WORK/tree"
if [ "$LAYOUT" = installed ]; then
  cp "$ULTRA_HOME/secrets/kek.b64" "$WORK/tree/APP_KEK_BASE64"
else
  env_value APP_KEK_BASE64 > "$WORK/tree/APP_KEK_BASE64"
fi
printf rehearsal > "$WORK/tree/DB_PASSWORD"
chmod 755 "$WORK/tree"; chmod 444 "$WORK/tree"/*
docker run -d --name "$NET-api" --network "$NET" -v "$WORK/tree":/run/secrets/ultra:ro \
  -e SPRING_PROFILES_ACTIVE=prod -e SPRING_CONFIG_IMPORT=configtree:/run/secrets/ultra/ \
  -e DB_URL="jdbc:postgresql://$NET-db:5432/rdlultra" -e DB_USER=rdlultra \
  -e REDIS_HOST="$NET-kv" -e REDIS_PORT=6379 -e SMTP_HOST=localhost \
  -e MAIL_FROM=rehearsal@localhost -e PUBLIC_BASE_URL=https://rehearsal.invalid \
  -e MAW_BASE_URL= -e APP_SCHEDULING_ENABLED=false "$API_REF" >/dev/null
wait_healthy() { # container, timeout seconds
  i=0
  while [ $i -lt "$2" ]; do
    s=$(docker inspect -f '{{.State.Health.Status}}' "$1" 2>/dev/null || echo missing)
    [ "$s" = healthy ] && return 0
    [ "$s" = unhealthy ] && return 1
    sleep 3; i=$((i + 3))
  done
  return 1
}
if ! wait_healthy "$NET-api" 600; then
  docker logs --tail 200 "$NET-api" >&2
  echo "migration rehearsal FAILED — production untouched" >&2
  exit 3
fi
log "rehearsal ok: $(docker exec "$NET-db" psql -U rdlultra -d rdlultra -Atc 'select version from flyway_schema_history where success order by installed_rank desc limit 1')"
cleanup; trap - EXIT
[ "$DRY" = "--dry-run" ] && { log "dry run finished"; exit 0; }

# ---- 4. upgrade
log "upgrading"
cp -p "$ENV_FILE" "$ENV_FILE.pre-$NEW"
sed -i "s/^ULTRA_VERSION=.*/ULTRA_VERSION=$NEW/" "$ENV_FILE"
if [ "$LAYOUT" = installed ]; then
  sed -i "s|^API_IMAGE=.*|API_IMAGE=$API_REF|; s|^WEB_IMAGE=.*|WEB_IMAGE=$WEB_REF|" "$ENV_FILE"
fi
$COMPOSE up -d api web

# ---- 5. health gate
API=$($COMPOSE ps -q api)
WEB=$($COMPOSE ps -q web)
if wait_healthy "$API" 600 && wait_healthy "$WEB" 180; then
  log "healthy — upgrade complete (backup $PRE kept)"
  exit 0
fi

# ---- 6. rollback: schema migrations are forward-only, so the database returns to the pre-upgrade backup
log "health gate FAILED — rolling back to $CUR from backup $PRE"
$COMPOSE logs --tail 200 api >&2 || true
cp -p "$ENV_FILE.pre-$NEW" "$ENV_FILE"
sh "$SCRIPT_DIR/../backup/restore.sh" "$PRE"
log "rolled back to $CUR"
exit 4
