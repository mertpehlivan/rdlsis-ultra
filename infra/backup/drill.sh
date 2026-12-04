#!/bin/sh
# Restore drill (PLAN F8: RPO ≤ 15 min, RTO ≤ 2 h). Verifies a backup (checksums + manifest HMAC), restores its
# logical dump into a throw-away PostgreSQL container, checks it, and prints the timing. Production is not touched.
# The dump is decrypted inside the container straight into pg_restore: no plaintext file is ever written.
#   drill.sh [backup-ts]
set -eu
umask 077
SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=infra/backup/lib.sh
. "$SCRIPT_DIR/lib.sh"
cd "$SCRIPT_DIR/.."
ultra_layout

TS=${1:-$(tr -d ' \n\r' < "$BACKUP_DIR/base/LATEST")}
validate_backup_id "$TS"
SRC="$BACKUP_DIR/base/$TS"
[ -d "$SRC" ] || die "no backup $SRC"
SRC_ABS=$(realpath "$SRC")
FORMAT=$(backup_format "$SRC")
NAME=rdlultra-drill-$$
START=$(date +%s)

verify_backup "$SRC"
[ "$FORMAT" != legacy ] || [ -n "${BACKUP_PASSPHRASE:-}" ] || die "legacy AES-CBC backup: export BACKUP_PASSPHRASE first"
DECRYPT=$(decrypt_cmd "$FORMAT")
IDMOUNT=$(identity_mount "$FORMAT")

# shellcheck disable=SC2086 # IDMOUNT is a fixed "-v path:path:ro" pair or empty
docker run -d --name "$NAME" --network none --label net.rdlultra.managed=true --entrypoint docker-entrypoint.sh \
  -e POSTGRES_PASSWORD=drill -e POSTGRES_DB=rdlultra -e POSTGRES_USER=rdlultra \
  -v "$SRC_ABS":/src:ro $IDMOUNT "$TOOLS_IMAGE" postgres >/dev/null
# -v: the tools image declares VOLUME /var/lib/postgresql/data; remove that anonymous volume with the container
trap 'docker rm -f -v "$NAME" >/dev/null 2>&1' EXIT
# TCP, not the socket: the entrypoint's temporary init server (socket only, before the database exists) must
# not count as ready
until docker exec "$NAME" pg_isready -h 127.0.0.1 -U rdlultra -d rdlultra >/dev/null 2>&1; do sleep 1; done
docker exec "$NAME" psql -U rdlultra -d rdlultra -qc "create extension if not exists ltree; create extension if not exists pg_trgm" >/dev/null
docker exec -u 0 -e ART=rdlultra.dump -e BACKUP_PASSPHRASE "$NAME" sh -c \
  "set -eo pipefail; $DECRYPT | pg_restore -U rdlultra -d rdlultra --no-owner --exit-on-error"

q() { docker exec "$NAME" psql -U rdlultra -d rdlultra -Atc "$1"; }
echo "schema version : $(q 'select version from flyway_schema_history where success order by installed_rank desc limit 1')"
echo "expected       : $(cut -d'|' -f1 "$SRC/schema-version.txt" 2>/dev/null)"
echo "institutions   : $(q 'select count(*) from institution_settings')"
echo "people         : $(q 'select count(*) from person where deleted_at is null')"
echo "publications   : $(q 'select count(*) from publication where deleted_at is null')"
echo "records        : $(q 'select count(*) from cv_record where deleted_at is null')"
echo "audit events   : $(q 'select count(*) from audit_event')"
LAST=$(q "select max(occurred_at) from audit_event")
echo "last write     : $LAST  (RPO evidence: compare with the time of the backup $TS)"
echo "drill RTO      : $(( $(date +%s) - START ))s for the logical restore"
