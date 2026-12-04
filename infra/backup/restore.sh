#!/bin/sh
# Point-in-time restore of the production stack from a base backup + archived WAL (break-glass path; the agent's
# backup.restore replaces it in O4).
#   restore.sh <backup-ts|latest> ["2026-11-05 14:30:00+00"]
# Run on the host as root (installed layout: /opt/rdlultra/config/backup/restore.sh; repository: infra/backup/).
# Stops api/web/backup/postgres, keeps the current database volume under a new name (never deletes it), streams
# the decrypted base backup straight into the volume (plaintext never touches the disk), replays WAL up to the
# target time (or to the end), restores the object store, then starts everything again.
set -eu
umask 077
SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=infra/backup/lib.sh
. "$SCRIPT_DIR/lib.sh"
cd "$SCRIPT_DIR/.."
ultra_layout

TS=${1:?usage: restore.sh <backup-ts|latest> [target-time]}
[ "$TS" = latest ] && TS=$(tr -d ' \n\r' < "$BACKUP_DIR/base/LATEST")
validate_backup_id "$TS"
TARGET=${2:-}
[ -z "$TARGET" ] || validate_target_time "$TARGET"
SRC="$BACKUP_DIR/base/$TS"
[ -d "$SRC" ] || die "no backup $SRC"
SRC_ABS=$(realpath "$SRC")
FORMAT=$(backup_format "$SRC")
PROJECT=$ULTRA_PROJECT

echo "verifying backup $TS ($FORMAT)"
verify_backup "$SRC"
[ "$FORMAT" != legacy ] || [ -n "${BACKUP_PASSPHRASE:-}" ] || die "legacy AES-CBC backup: export BACKUP_PASSPHRASE first"
DECRYPT=$(decrypt_cmd "$FORMAT")
IDMOUNT=$(identity_mount "$FORMAT")

# Helper containers use the backup image (already on the host, also offline) as root without network.
tools() { docker run --rm --network none --user 0:0 --entrypoint /bin/sh "$@"; }

# extract <volume> <artefact without .age/.enc> <dir inside the volume>
extract() {
  # shellcheck disable=SC2086 # IDMOUNT is a fixed "-v path:path:ro" pair or empty
  docker run --rm --network none --user 0:0 --entrypoint /bin/sh \
    -e ART="$2" -e DIR="$3" -e BACKUP_PASSPHRASE \
    -v "$1":/data -v "$SRC_ABS":/src:ro $IDMOUNT "$TOOLS_IMAGE" \
    -c "set -eo pipefail; mkdir -p \"/data\$DIR\"; $DECRYPT | tar -xzf - -C \"/data\$DIR\""
}

START=$(date +%s)
$COMPOSE stop web api backup postgres

OLD="${PROJECT}_pgdata_before_restore_$(date -u +%Y%m%dT%H%M%SZ)"
echo "keeping current volume as $OLD"
docker volume create --label net.rdlultra.managed=true --label "net.rdlultra.kept-before-restore=$TS" "$OLD" >/dev/null
tools -v "${PROJECT}_pgdata":/from -v "$OLD":/to "$TOOLS_IMAGE" -c 'cp -a /from/. /to/'
tools -v "${PROJECT}_pgdata":/data "$TOOLS_IMAGE" -c 'rm -rf /data/* /data/.[!.]* 2>/dev/null || true'

extract "${PROJECT}_pgdata" pgdata/base.tar.gz ""
extract "${PROJECT}_pgdata" pgdata/pg_wal.tar.gz /pg_wal
# recovery settings; TARGET travels as an environment value, never as shell text
tools -i -e TARGET="$TARGET" -v "${PROJECT}_pgdata":/data "$TOOLS_IMAGE" -s <<'EOS'
set -eu
touch /data/recovery.signal
echo "restore_command = 'cp /backup/wal/%f %p'" >> /data/postgresql.auto.conf
if [ -n "$TARGET" ]; then printf "recovery_target_time = '%s'\n" "$TARGET" >> /data/postgresql.auto.conf; fi
echo "recovery_target_action = 'promote'" >> /data/postgresql.auto.conf
chown -R 70:70 /data
EOS

if ls "$SRC"/objects.tar.gz* >/dev/null 2>&1; then
  tools -v "${PROJECT}_s3data":/data "$TOOLS_IMAGE" -c 'rm -rf /data/* /data/.[!.]* 2>/dev/null || true'
  extract "${PROJECT}_s3data" objects.tar.gz ""
fi

$COMPOSE up -d postgres
echo "waiting for recovery to finish"
DEADLINE=$(( $(date +%s) + ${RESTORE_TIMEOUT:-3600} ))
until $COMPOSE exec -T postgres psql -U rdlultra -d rdlultra -Atc "select not pg_is_in_recovery()" 2>/dev/null | grep -q t; do
  PGSTATE=$(docker inspect -f '{{.State.Status}}' "$($COMPOSE ps -aq postgres | head -n1)" 2>/dev/null || echo missing)
  if [ "$(date +%s)" -gt "$DEADLINE" ] || [ "$PGSTATE" = exited ] || [ "$PGSTATE" = restarting ] || [ "$PGSTATE" = dead ]; then
    $COMPOSE logs --tail 30 postgres >&2 || true
    die "recovery did not finish (target before the end of backup $TS, or WAL missing?); the previous data is in volume $OLD"
  fi
  sleep 2
done
$COMPOSE exec -T postgres sh -c "sed -i '/^restore_command\|^recovery_target/d' \$PGDATA/postgresql.auto.conf"
$COMPOSE up -d
echo "restore finished in $(( $(date +%s) - START ))s; previous data kept in volume $OLD"
