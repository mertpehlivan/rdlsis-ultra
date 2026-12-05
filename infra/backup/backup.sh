#!/bin/sh
# Full backup: physical base backup (PITR anchor together with the archived WAL), a logical dump (portable), the
# object store, and a manifest. Runs in the backup image (postgres tools + age + openssl) as uid 0 / gid 70 without
# any capability (root only to read the root-owned object store; writes go through group 70 on the backup dirs):
# from the `backup` service (nightly, K33 fallback) or as a one-off container started by the agent (backup.run).
#
# Encryption is mandatory: every artefact is encrypted with age (X25519, authenticated ChaCha20-Poly1305) to the
# recipients in BACKUP_AGE_RECIPIENTS_FILE, and MANIFEST.sha256 is authenticated with HMAC-SHA256
# (BACKUP_HMAC_KEY_FILE, 64 hex chars) in MANIFEST.sha256.hmac. The backup container holds only the public
# recipient; the decryption identity stays in /opt/rdlultra/secrets (and, per the setup checklist, off the host).
# A run that does not complete leaves <dest>/FAILED, so it is never treated as a valid backup (BUG-108).
#
# Inputs: PGHOST PGUSER PGDATABASE, PGPASSWORD or PGPASSWORD_FILE, BACKUP_AGE_RECIPIENTS_FILE,
#         BACKUP_HMAC_KEY_FILE, BACKUP_RETENTION_DAYS (35). Development only: BACKUP_ALLOW_PLAINTEXT=1.
set -eu
# a failing stage anywhere in a pipeline (tar | age, pg_dump | age) fails the backup
# shellcheck disable=SC3040 # busybox ash (backup image) supports pipefail
set -o pipefail
# group read for the API (group_add 70, read-only status page); never world-readable
umask 027

if [ -z "${PGPASSWORD:-}" ] && [ -n "${PGPASSWORD_FILE:-}" ]; then
  PGPASSWORD=$(cat "$PGPASSWORD_FILE"); export PGPASSWORD
fi
RECIPIENTS=${BACKUP_AGE_RECIPIENTS_FILE:-}
HMAC_KEY_FILE=${BACKUP_HMAC_KEY_FILE:-}
ENCRYPT=1
if [ -z "$RECIPIENTS" ] || [ ! -s "$RECIPIENTS" ] || [ -z "$HMAC_KEY_FILE" ] || [ ! -s "$HMAC_KEY_FILE" ]; then
  if [ "${BACKUP_ALLOW_PLAINTEXT:-}" = 1 ]; then
    ENCRYPT=0
    echo "[backup] WARNING: plaintext backup (BACKUP_ALLOW_PLAINTEXT=1, development only)" >&2
  else
    echo "[backup] refusing to run: BACKUP_AGE_RECIPIENTS_FILE and BACKUP_HMAC_KEY_FILE must point to non-empty files" >&2
    exit 2
  fi
fi
if [ "$ENCRYPT" = 1 ]; then
  command -v age >/dev/null || { echo "[backup] age not found (use the rdlultra backup image)" >&2; exit 2; }
fi

mkdir -p /backup/base
# one backup at a time (agent job and nightly scheduler may overlap)
exec 9>/backup/base/.lock
if ! flock -n 9; then
  echo "[backup] another backup is running" >&2
  exit 75
fi

TS=$(date -u +%Y%m%dT%H%M%SZ)
DEST=/backup/base/$TS
mkdir "$DEST"
DONE=0
# shellcheck disable=SC2154 # rc is assigned inside the trap string
trap 'rc=$?; if [ "$DONE" != 1 ]; then echo "backup.sh exit code $rc at $(date -u +%FT%TZ)" > "$DEST/FAILED"; fi' EXIT
log() { echo "[backup $TS] $*"; }

# writes stdin to $1(.age)
seal() {
  if [ "$ENCRYPT" = 1 ]; then age -R "$RECIPIENTS" -o "$1.age"; else cat > "$1"; fi
}

log "base backup"
# start of the base backup: WAL archived before it is not needed for this backup (see the WAL pruning below)
START=$(date -u +%s)
pg_basebackup -D "$DEST/pgdata" -Ft -z -X stream -c fast -l "rdlultra-$TS"
# pg_basebackup creates the directory 0700; group 70 (API status page, read-only) may list the encrypted files
chmod 0750 "$DEST/pgdata"
if [ "$ENCRYPT" = 1 ]; then
  # pg_basebackup cannot stream two tar files into a pipe; encrypt right after it and remove the plaintext
  for f in "$DEST"/pgdata/*; do
    [ -f "$f" ] || continue
    age -R "$RECIPIENTS" -o "$f.age" "$f" && rm -f "$f"
  done
fi

log "logical dump"
pg_dump -Fc -Z 6 | seal "$DEST/rdlultra.dump"
psql -Atc "select version, description from flyway_schema_history where success order by installed_rank desc limit 1" \
  > "$DEST/schema-version.txt" 2>/dev/null || echo "unknown|" > "$DEST/schema-version.txt"

if [ -d /s3data ]; then
  log "object store"
  tar -C /s3data -czf - . | seal "$DEST/objects.tar.gz"
fi

log "manifest"
# shellcheck disable=SC2094 # MANIFEST.sha256 is excluded from the find
(cd "$DEST" && find . -type f ! -name MANIFEST.sha256 ! -name MANIFEST.sha256.hmac ! -name FAILED -exec sha256sum {} \; | sort -k2 > MANIFEST.sha256)
if [ "$ENCRYPT" = 1 ]; then
  KEYHEX=$(tr -d ' \n\r' < "$HMAC_KEY_FILE")
  MAC=$(openssl dgst -sha256 -mac HMAC -macopt "hexkey:$KEYHEX" < "$DEST/MANIFEST.sha256" | awk '{print $NF}')
  unset KEYHEX
  echo "hmac-sha256 $MAC" > "$DEST/MANIFEST.sha256.hmac"
fi
DONE=1
echo "$TS" > /backup/base/LATEST.tmp && mv /backup/base/LATEST.tmp /backup/base/LATEST

log "retention (${BACKUP_RETENTION_DAYS:-35} days)"
find /backup/base -mindepth 1 -maxdepth 1 -type d -name '????????T??????Z' -mtime "+${BACKUP_RETENTION_DAYS:-35}" -exec rm -rf {} +
# The directory's mtime is set to the *start* of the base backup: segments archived while it ran (and right after
# it) are needed for point-in-time recovery from it, so they must survive the pruning below.
touch -d "@$START" "$DEST"
# WAL archived before the start of the oldest kept *successful* base backup is no longer needed for PITR
OLDEST=$(for d in $(find /backup/base -mindepth 1 -maxdepth 1 -type d -name '????????T??????Z' | sort); do
  [ -f "$d/FAILED" ] || { echo "$d"; break; }; done)
if [ -n "$OLDEST" ] && [ -d /backup/wal ]; then
  find /backup/wal -type f ! -newer "$OLDEST" -delete
fi
log "done"
