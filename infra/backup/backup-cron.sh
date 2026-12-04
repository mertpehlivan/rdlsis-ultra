#!/bin/sh
# Nightly scheduler for backup.sh (no cron daemon in the image). BACKUP_AT = HH:MM UTC.
# Fallback path (K33); the agent runs the same backup.sh on demand (backup.run). backup.sh itself refuses to run
# without encryption and serialises concurrent runs with a lock file.
set -eu
AT=${BACKUP_AT:-02:30}
case "$AT" in
  [0-2][0-9]:[0-5][0-9]) ;;
  *) echo "[backup] BACKUP_AT must be HH:MM, got '$AT'" >&2; exit 2 ;;
esac
while true; do
  now=$(date -u +%s)
  target=$(date -u -d "$(date -u +%Y-%m-%d) $AT" +%s 2>/dev/null || date -u -D '%Y-%m-%d %H:%M' -d "$(date -u +%Y-%m-%d) $AT" +%s)
  [ "$target" -le "$now" ] && target=$((target + 86400))
  sleep $((target - now))
  if ! sh /scripts/backup.sh; then
    echo "[backup] FAILED at $(date -u)" >&2
    touch /backup/base/LAST_FAILED
  else
    rm -f /backup/base/LAST_FAILED
  fi
done
