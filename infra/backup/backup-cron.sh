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
# PID 1: without a handler SIGTERM is ignored and every stop (restore, update) waits for the 60 s kill. A stop
# interrupts the sleep at once; a running backup.sh is allowed to finish (until the stop timeout).
stop=0 pid=''
trap 'stop=1; if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || true; fi' TERM INT
while [ "$stop" = 0 ]; do
  now=$(date -u +%s)
  target=$(date -u -d "$(date -u +%Y-%m-%d) $AT" +%s 2>/dev/null || date -u -D '%Y-%m-%d %H:%M' -d "$(date -u +%Y-%m-%d) $AT" +%s)
  [ "$target" -le "$now" ] && target=$((target + 86400))
  sleep $((target - now)) &
  pid=$!
  wait "$pid" || true
  pid=''
  [ "$stop" = 0 ] || break
  if ! sh /scripts/backup.sh; then
    echo "[backup] FAILED at $(date -u)" >&2
    touch /backup/base/LAST_FAILED
  else
    rm -f /backup/base/LAST_FAILED
  fi
done
