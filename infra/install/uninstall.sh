#!/usr/bin/env bash
# RDL Ultra — uninstaller (BUG-113 safeguard).
#
# Removes ONLY RDL Ultra's own resources: containers, networks and (on request) volumes of the compose project
# "rdlultra" carrying the label net.rdlultra.managed=true, plus the host CLI. It never calls
# `docker system prune` / `docker volume prune`, never touches other containers or volumes, and does not remove
# Docker itself.
#
# Default: stop and remove containers and networks; KEEP data volumes, backups, secrets and configuration, so that
# running install.sh again brings the same installation back.
#
#   --purge-data       also delete the database/object-store/cache volumes and config + agent state
#                      (asks to type the confirmation phrase)
#   --purge-secrets    also delete /opt/rdlultra/secrets (KEK and backup identity!) — separate confirmation
#   --purge-backups    also delete /opt/rdlultra/backups — separate confirmation
#   --remove-images    also delete the images referenced by /opt/rdlultra/config/ultra.env
#   --dry-run          only show what would be removed
#   --yes              do not ask for the default (non-destructive) removal; purges still need their phrase
#                      unless ULTRA_CONFIRM="<phrase>" is set in the environment
set -Eeuo pipefail
umask 077

ULTRA_HOME=/opt/rdlultra
PROJECT=rdlultra
LABEL=net.rdlultra.managed=true
PURGE_DATA=0 PURGE_SECRETS=0 PURGE_BACKUPS=0 REMOVE_IMAGES=0 DRY_RUN=0 ASSUME_YES=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --purge-data) PURGE_DATA=1 ;;
    --purge-secrets) PURGE_SECRETS=1 ;;
    --purge-backups) PURGE_BACKUPS=1 ;;
    --remove-images) REMOVE_IMAGES=1 ;;
    --dry-run) DRY_RUN=1 ;;
    --yes|-y) ASSUME_YES=1 ;;
    -h|--help) sed -n '2,/^set -Eeuo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

run() { if (( DRY_RUN )); then printf '  would run: %s\n' "$*"; else "$@"; fi; }

confirm_phrase() { # phrase what
  local phrase=$1 got=${ULTRA_CONFIRM:-}
  if (( DRY_RUN )); then return 0; fi
  if [[ -z "$got" ]]; then
    [[ -t 0 ]] || { echo "refusing: $2 needs confirmation; set ULTRA_CONFIRM=\"$phrase\"" >&2; exit 2; }
    printf '\n%s\nType "%s" to confirm: ' "$2" "$phrase"
    read -r got
  fi
  [[ "$got" == "$phrase" ]] || { echo "confirmation did not match — nothing purged" >&2; exit 2; }
}

[[ $EUID -eq 0 || $DRY_RUN -eq 1 ]] || { echo "run as root (sudo)" >&2; exit 2; }
command -v docker >/dev/null || { echo "docker not found; nothing to remove" >&2; exit 0; }
HOST=$(hostname -s 2>/dev/null || hostname)

# Only objects that are BOTH in the compose project and labelled as RDL Ultra are touched.
mapfile -t CONTAINERS < <(docker ps -aq --filter "label=com.docker.compose.project=$PROJECT" --filter "label=$LABEL")
mapfile -t JOBS < <(docker ps -aq --filter "label=$LABEL" --filter "name=^rdlultra-job-")
mapfile -t NETWORKS < <(docker network ls -q --filter "label=com.docker.compose.project=$PROJECT" --filter "label=$LABEL")
mapfile -t VOLUMES < <(docker volume ls -q --filter "label=com.docker.compose.project=$PROJECT" --filter "label=$LABEL")
IMAGES=()
[[ ! -f "$ULTRA_HOME/config/ultra.env" ]] || mapfile -t IMAGES < <(sed -n 's/^[A-Z_]*_IMAGE=//p' "$ULTRA_HOME/config/ultra.env")
mapfile -t KEPT < <(docker volume ls -q --filter "label=$LABEL" --filter "label=net.rdlultra.kept-before-restore")

echo "RDL Ultra uninstall on $HOST"
echo "  containers: ${#CONTAINERS[@]} (+${#JOBS[@]} job containers)   networks: ${#NETWORKS[@]}   volumes: ${#VOLUMES[@]} (+${#KEPT[@]} pre-restore copies)"
echo "  kept by default: volumes, $ULTRA_HOME/backups, $ULTRA_HOME/secrets, $ULTRA_HOME/config"

if (( ! ASSUME_YES && ! DRY_RUN )) && [[ -t 0 ]]; then
  read -r -p "Stop and remove RDL Ultra containers and networks? [y/N] " a
  [[ "$a" =~ ^[YyEe] ]] || { echo aborted; exit 1; }
fi

if (( PURGE_DATA )); then confirm_phrase "DELETE DATA $HOST" "This permanently deletes the RDL Ultra database, object store and configuration on $HOST."; fi
if (( PURGE_SECRETS )); then confirm_phrase "DELETE SECRETS $HOST" "This deletes the KEK and the backup identity. Without them existing backups and sealed audit data can NEVER be read again."; fi
if (( PURGE_BACKUPS )); then confirm_phrase "DELETE BACKUPS $HOST" "This deletes every backup in $ULTRA_HOME/backups."; fi

if [[ ${#CONTAINERS[@]} -gt 0 || ${#JOBS[@]} -gt 0 ]]; then
  run docker rm -f "${CONTAINERS[@]}" "${JOBS[@]}" >/dev/null
fi
for n in "${NETWORKS[@]}"; do run docker network rm "$n" >/dev/null || true; done
run rm -f /usr/local/bin/ultra
echo "  removed containers and networks"

if (( REMOVE_IMAGES )) && [[ ${#IMAGES[@]} -gt 0 ]]; then
  for img in "${IMAGES[@]}"; do run docker image rm "$img" >/dev/null 2>&1 || true; done
  echo "  removed RDL Ultra images"
fi
if (( PURGE_DATA )); then
  for v in "${VOLUMES[@]}" "${KEPT[@]}"; do run docker volume rm "$v" >/dev/null; done
  run rm -rf "$ULTRA_HOME/config" "$ULTRA_HOME/agent" "$ULTRA_HOME/bin"
  echo "  removed volumes, configuration and agent state"
fi
if (( PURGE_SECRETS )); then run rm -rf "$ULTRA_HOME/secrets"; echo "  removed secrets"; fi
if (( PURGE_BACKUPS )); then run rm -rf "$ULTRA_HOME/backups"; echo "  removed backups"; fi

if (( ! PURGE_BACKUPS )) && [[ -d "$ULTRA_HOME/backups" ]]; then
  echo "  backups kept in $ULTRA_HOME/backups"
fi
if (( ! PURGE_SECRETS )) && [[ -d "$ULTRA_HOME/secrets" ]]; then
  echo "  secrets kept in $ULTRA_HOME/secrets (needed to read the backups)"
fi
echo "done"
