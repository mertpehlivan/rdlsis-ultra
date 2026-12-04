#!/bin/sh
# shellcheck disable=SC2034,SC2016 # variables are used by the sourcing scripts; snippets are expanded in containers
# Shared helpers for the host-side backup scripts (restore.sh, drill.sh, upgrade.sh). Sourced, not executed.
# Works with both layouts: installed (/opt/rdlultra/config/compose.yaml + ultra.env + secrets/) and a repository
# checkout (infra/compose.prod.yaml + infra/.env, legacy).

ULTRA_HOME=${ULTRA_HOME:-/opt/rdlultra}
ULTRA_PROJECT=${ULTRA_PROJECT:-rdlultra}

ultra_layout() { # sets COMPOSE ENV_FILE BACKUP_DIR LAYOUT; run from infra/ for the legacy layout
  if [ -f "$ULTRA_HOME/config/compose.yaml" ] && [ -f "$ULTRA_HOME/config/ultra.env" ]; then
    LAYOUT=installed
    ENV_FILE=$ULTRA_HOME/config/ultra.env
    COMPOSE="docker compose -p $ULTRA_PROJECT -f $ULTRA_HOME/config/compose.yaml --env-file $ENV_FILE"
    BACKUP_DIR=${BACKUP_DIR:-$ULTRA_HOME/backups}
  else
    LAYOUT=legacy
    ENV_FILE=.env
    COMPOSE="docker compose -f compose.prod.yaml --env-file $ENV_FILE"
    BACKUP_DIR=${BACKUP_DIR:-./backups}
  fi
  IDENTITY_FILE=${BACKUP_IDENTITY_FILE:-$ULTRA_HOME/secrets/backup_identity.txt}
  HMAC_KEY_FILE=${BACKUP_HMAC_KEY_FILE:-$ULTRA_HOME/secrets/backup_hmac.key}
  TOOLS_IMAGE=${BACKUP_IMAGE:-$(sed -n 's/^BACKUP_IMAGE=//p' "$ENV_FILE" 2>/dev/null | tail -n 1)}
  [ -n "$TOOLS_IMAGE" ] || TOOLS_IMAGE=postgres:17-alpine
}

env_value() { sed -n "s/^$1=//p" "$ENV_FILE" 2>/dev/null | tail -n 1; }

die() { echo "error: $*" >&2; exit 2; }

# validate_backup_id <id>: only timestamp ids, so nothing user-supplied reaches a path or a shell string unchecked
validate_backup_id() {
  printf '%s' "$1" | grep -Eq '^[0-9]{8}T[0-9]{6}Z$' || die "invalid backup id '$1' (expected YYYYMMDDTHHMMSSZ)"
}

# validate_target_time <t>: strict "YYYY-MM-DD HH:MM:SS[.ffffff]±HH[:MM]|Z"
validate_target_time() {
  printf '%s' "$1" | grep -Eq '^[0-9]{4}-[0-1][0-9]-[0-3][0-9] [0-2][0-9]:[0-5][0-9]:[0-5][0-9](\.[0-9]{1,6})?([+-][0-1][0-9](:?[0-5][0-9])?|Z)$' \
    || die "invalid target time '$1' (expected e.g. \"2026-11-05 14:30:00+00\")"
}

# backup_format <dir>: age | legacy | plain
backup_format() {
  if [ -f "$1/pgdata/base.tar.gz.age" ]; then echo age
  elif [ -f "$1/pgdata/base.tar.gz.enc" ]; then echo legacy
  else echo plain; fi
}

# verify_backup <dir>: refuses FAILED runs, checks every checksum and the manifest HMAC (mandatory for age backups)
verify_backup() {
  _d=$1
  [ -f "$_d/FAILED" ] && [ "${FORCE_FAILED:-}" != 1 ] && die "backup $_d is marked FAILED: $(cat "$_d/FAILED")"
  [ -f "$_d/MANIFEST.sha256" ] || die "backup $_d has no manifest (incomplete)"
  (cd "$_d" && sha256sum -c MANIFEST.sha256 --quiet) || die "checksum verification failed for $_d"
  if [ -f "$_d/MANIFEST.sha256.hmac" ]; then
    [ -r "$HMAC_KEY_FILE" ] || die "cannot read the manifest HMAC key $HMAC_KEY_FILE (run as root)"
    _want=$(awk '{print $2}' "$_d/MANIFEST.sha256.hmac")
    _got=$(openssl dgst -sha256 -mac HMAC -macopt "hexkey:$(tr -d ' \n\r' < "$HMAC_KEY_FILE")" < "$_d/MANIFEST.sha256" | awk '{print $NF}')
    [ "$_want" = "$_got" ] || die "manifest HMAC mismatch for $_d (manifest altered or wrong key)"
  elif [ "$(backup_format "$_d")" = age ]; then
    die "age backup without MANIFEST.sha256.hmac: refusing (possible tampering)"
  else
    echo "warning: legacy backup without manifest authentication" >&2
  fi
}

# decrypt_cmd <format>: shell snippet (for use inside the tools container) that writes the plaintext of "$ART"
# to stdout. The plaintext only ever exists in a pipe, never as a file.
decrypt_cmd() {
  case $1 in
    age) echo 'age -d -i /run/ultra-id "/src/$ART.age"' ;;
    legacy) echo 'openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -pass env:BACKUP_PASSPHRASE -in "/src/$ART.enc"' ;;
    plain) echo 'cat "/src/$ART"' ;;
  esac
}

# identity_mount <format>: docker -v argument for the age identity (age backups only)
identity_mount() {
  if [ "$1" = age ]; then
    [ -r "$IDENTITY_FILE" ] || die "cannot read the backup identity $IDENTITY_FILE (run as root; restore it from your offline copy if this is a new host)"
    printf '%s' "-v $IDENTITY_FILE:/run/ultra-id:ro"
  fi
}
