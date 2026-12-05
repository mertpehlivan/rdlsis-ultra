#!/bin/sh
# shellcheck disable=SC2015,SC2016 # test one-liners; single-quoted snippets run inside containers
# End-to-end smoke test of the agent on a real Docker daemon, using infra/compose.prod.yaml (project "ultrae2e")
# with the services that need no API/web image: postgres, valkey, s3, docker-socket-proxy, ultra-agent.
# Exercises: socket-proxy policy with the real agent, bind-to-ops-network, HMAC over the CLI socket, status,
# services, redacted logs, backup.run (age + HMAC + pg_restore --list), backup.verify, restart allow-list,
# maintenance flag, diag bundle without secrets, and crash recovery (agent SIGKILLed during a backup).
#
#   docker build -f infra/docker/agent.Dockerfile  -t rdlultra/agent:e2e .
#   docker build -f infra/docker/backup.Dockerfile -t rdlultra/backup:e2e .
#   agent/scripts/e2e.sh            (from the repository root; on Windows run with MSYS_NO_PATHCONV=1)
#
# It uses /opt/rdlultra on the Docker host (inside the Docker Desktop VM on Windows/macOS) and refuses to run if a
# real installation is present there. Everything it creates is removed at the end (KEEP=1 keeps it).
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
ROOT_MOUNT=$( (cd "$ROOT" && pwd -W 2>/dev/null) || echo "$ROOT")
P=ultrae2e
H=/opt/rdlultra
AGENT_IMAGE=${AGENT_IMAGE:-rdlultra/agent:e2e}
BACKUP_IMAGE=${BACKUP_IMAGE:-rdlultra/backup:e2e}
ENVF="$ROOT/agent/scripts/.e2e.env"
PASS=0 FAILN=0
ok() { echo "PASS $1"; PASS=$((PASS + 1)); }
no() { echo "FAIL $1"; FAILN=$((FAILN + 1)); }
check() { n=$1; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else no "$n"; fi; }

cat > "$ENVF" <<EOF
ULTRA_PROJECT=$P
ULTRA_HOME=$H
ULTRA_VERSION=0.2.0
PUBLIC_BASE_URL=https://e2e.invalid
SITE_ADDRESS=https://localhost
TLS_ARG=internal
AGENT_IMAGE=$AGENT_IMAGE
BACKUP_IMAGE=$BACKUP_IMAGE
EOF
compose() { docker compose -p "$P" -f "$ROOT_MOUNT/infra/compose.prod.yaml" --env-file "$ROOT_MOUNT/agent/scripts/.e2e.env" "$@"; }
helper() { docker run --rm -i --user 0:0 --entrypoint sh -v "$H:/h" -v "$ROOT_MOUNT/infra:/infra:ro" "$BACKUP_IMAGE" -s; }
cli() { docker exec "$P-ultra-agent-1" /usr/local/bin/ultra-agent ultra "$@"; }

cleanup() {
  [ "${KEEP:-0}" = 1 ] && { echo "KEEP=1: leaving project $P and $H"; return; }
  compose down -v --remove-orphans >/dev/null 2>&1 || true
  docker ps -aq --filter label=net.rdlultra.managed=true --filter name=rdlultra-job- | xargs -r docker rm -f >/dev/null 2>&1 || true
  helper <<'EOS' >/dev/null 2>&1 || true
[ -f /h/.e2e ] && find /h -mindepth 1 -delete
EOS
  rm -f "$ENVF"
}
trap cleanup EXIT

echo "--- prepare $H on the Docker host (mirrors install.sh: dirs, secrets, per-service projections, templates)"
helper <<'EOS'
set -eu
if [ -f /h/config/install-state ]; then echo "a real installation exists in /opt/rdlultra — refusing" >&2; exit 1; fi
umask 077
touch /h/.e2e
mkdir -p /h/secrets/runtime /h/agent /h/config/caddy/state /h/config/caddy/maintenance /h/config/backup /h/config/postgres /h/config/socket-proxy
chmod 700 /h/secrets /h/agent; chmod 755 /h /h/config /h/config/caddy /h/config/caddy/state /h/config/backup /h/config/postgres /h/config/socket-proxy
mkdir -p /h/backups/base /h/backups/wal; chown -R 70:70 /h/backups; chmod 750 /h/backups; chmod 770 /h/backups/base /h/backups/wal
s() { [ -s "/h/secrets/$1" ] || printf '%s' "$2" > "/h/secrets/$1"; }
s db_password "$(head -c 24 /dev/urandom | base64 | tr -dc A-Za-z0-9)"
s valkey_password "$(head -c 24 /dev/urandom | base64 | tr -dc A-Za-z0-9)"
s agent_hmac.key "$(head -c 32 /dev/urandom | base64)"
s backup_hmac.key "$(openssl rand -hex 32)"
[ -s /h/secrets/backup_identity.txt ] || age-keygen 2>/dev/null > /h/secrets/backup_identity.txt
age-keygen -y /h/secrets/backup_identity.txt > /h/secrets/backup_recipients.txt
proj() { d=/h/secrets/runtime/$1; owner=$2; shift 2; mkdir -p "$d"; chmod 700 "$d"
  for kv in "$@"; do printf '%s' "${kv#*=}" > "$d/${kv%%=*}"; done; chown -R "$owner" "$d"; chmod 400 "$d"/*; chmod 500 "$d"; }
proj postgres 70:70 "POSTGRES_PASSWORD=$(cat /h/secrets/db_password)"
proj valkey 999:1000 "valkey.conf=requirepass $(cat /h/secrets/valkey_password)"
proj s3 0:0 's3.json={"identities":[{"name":"e2e","credentials":[{"accessKey":"E2EACCESSKEY","secretKey":"e2esecret"}],"actions":["Admin"]}]}'
proj backup 0:0 "PGPASSWORD=$(cat /h/secrets/db_password)" "backup_recipients.txt=$(cat /h/secrets/backup_recipients.txt)" "backup_hmac.key=$(cat /h/secrets/backup_hmac.key)"
proj restore 70:70 "backup_identity.txt=$(cat /h/secrets/backup_identity.txt)" "backup_hmac.key=$(cat /h/secrets/backup_hmac.key)"
cp /infra/caddy/maintenance/index.html /h/config/caddy/maintenance/
cp /infra/socket-proxy/haproxy.cfg.template /h/config/socket-proxy/; cp /infra/backup/*.sh /h/config/backup/
cp /infra/postgres/init-wal-dir.sh /h/config/postgres/
chmod 644 /h/config/caddy/maintenance/index.html /h/config/socket-proxy/* /h/config/backup/* /h/config/postgres/*
echo "ultra-e2e-$(cat /proc/sys/kernel/random/uuid)" > /h/config/installation-id
EOS

echo "--- render caddy/Caddyfile + settings keys of ultra.env + settings.json (ultra config bootstrap, as install.sh)"
docker run --rm --user 0:0 -v "$H/config:/c" "$AGENT_IMAGE" config bootstrap --templates /usr/share/rdlultra/templates --config-dir /c --server-ip 127.0.0.1
docker run --rm --network none -v "$H/config/caddy:/etc/caddy:ro" caddy:2-alpine caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null 2>&1 \
  && ok "bootstrap Caddyfile valid (caddy validate)" || no "bootstrap Caddyfile invalid"

echo "--- start postgres, valkey, s3, docker-socket-proxy, ultra-agent"
compose up -d postgres valkey s3 docker-socket-proxy ultra-agent
i=0
until [ "$(docker inspect -f '{{.State.Health.Status}}' "$P-ultra-agent-1" 2>/dev/null)" = healthy ] \
   && [ "$(docker inspect -f '{{.State.Health.Status}}' "$P-postgres-1" 2>/dev/null)" = healthy ] \
   && [ "$(docker inspect -f '{{.State.Health.Status}}' "$P-valkey-1" 2>/dev/null)" = healthy ]; do
  i=$((i + 1)); [ $i -lt 60 ] || { compose ps; compose logs --tail 30; exit 1; }; sleep 2
done
ok "stack healthy (postgres user 70 + read-only, valkey with password file, agent)"
docker logs "$P-ultra-agent-1" 2>&1 | grep -q '"tcp":"[0-9.]*:7701"' && ok "agent bound to its ops-network address" || no "agent bind address"

echo "--- network exposure"
check "unsigned request from the ops network → 401" sh -c "docker run --rm --network ${P}_ops curlimages/curl:latest -s -o /dev/null -w '%{http_code}' http://ultra-agent:7701/v1/status | grep -qx 401"
check "health without auth → 200" sh -c "docker run --rm --network ${P}_ops curlimages/curl:latest -s http://ultra-agent:7701/v1/health | grep -q ok"
check "agent not reachable from the docker-proxy network" sh -c "! docker run --rm --network ${P}_dockerproxy curlimages/curl:latest -s -m 5 http://ultra-agent:7701/v1/health"

echo "--- CLI over the root-only socket (HMAC-signed)"
out=$(cli status); echo "$out" | sed 's/^/      /' | head -n 14
check "status lists postgres" sh -c "echo \"\$1\" | grep -q '^postgres'" _ "$out"
check "services" sh -c "docker exec $P-ultra-agent-1 /usr/local/bin/ultra-agent ultra services | grep -q valkey"
check "config.current: bootstrap settings, server address" sh -c "docker exec $P-ultra-agent-1 /usr/local/bin/ultra-agent ultra config | grep -q '\"source\": \"bootstrap\"' && docker exec $P-ultra-agent-1 /usr/local/bin/ultra-agent ultra config | grep -q 127.0.0.1"
docker exec "$P-postgres-1" psql -U rdlultra -d rdlultra -qc "create table person(id bigserial primary key, email text, tc text);
  insert into person(email, tc) select 'user'||g||'@uni.edu.tr', lpad(g::text, 11, '1') from generate_series(1, 400000) g;
  create table flyway_schema_history(installed_rank int, version text, description text, success bool);
  insert into flyway_schema_history values (1, '42', 'e2e', true);" >/dev/null
docker exec "$P-postgres-1" sh -c 'echo "LOG: login user=ayse@uni.edu.tr password=hunter2 tc=12345678901" > /proc/1/fd/1'
logs=$(cli logs postgres -n 50)
check "service logs are redacted" sh -c "echo \"\$1\" | grep -q 'password=\[REDACTED\]' && ! echo \"\$1\" | grep -q hunter2 && ! echo \"\$1\" | grep -q 'ayse@'" _ "$logs"

echo "--- backup.run (age + HMAC + pg_restore --list through the proxy)"
if cli backup -r "e2e backup" > /tmp/ultra-e2e-backup.log 2>&1; then ok "backup.run SUCCEEDED"; else no "backup.run"; tail -n 25 /tmp/ultra-e2e-backup.log; fi
grep -E 'TOC entries|finished' /tmp/ultra-e2e-backup.log | sed 's/^/      /'
bl=$(cli --json backups)
check "backup listed valid, encrypted with age, manifest authenticated" sh -c "echo \"\$1\" | grep -q '\"status\": \"valid\"' && echo \"\$1\" | grep -q '\"encryption\": \"age\"' && echo \"\$1\" | grep -q '\"manifestAuthenticated\": true'" _ "$bl"
check "no plaintext dump on disk" sh -c "docker run --rm -v $H:/h:ro --entrypoint sh $BACKUP_IMAGE -c '! find /h/backups/base -name rdlultra.dump -o -name base.tar.gz | grep -q .'"
check "backup.verify latest" cli verify latest
check "no job containers left" sh -c "! docker ps -aq --filter name=rdlultra-job- | grep -q ."

echo "--- restart allow-list, maintenance, diag"
check "restart valkey" cli restart valkey -r "e2e restart"
check "restart postgres refused" sh -c "! docker exec $P-ultra-agent-1 /usr/local/bin/ultra-agent ultra restart postgres -r 'should be refused'"
check "maintenance on writes the flag" sh -c "docker exec $P-ultra-agent-1 /usr/local/bin/ultra-agent ultra maintenance on -r 'e2e maintenance' && docker run --rm -v $H:/h:ro alpine test -f /h/config/caddy/state/maintenance.on"
check "maintenance off removes it" sh -c "docker exec $P-ultra-agent-1 /usr/local/bin/ultra-agent ultra maintenance off -r 'e2e maintenance' && docker run --rm -v $H:/h:ro alpine sh -c '! test -e /h/config/caddy/state/maintenance.on'"
check "diag bundle" cli diag -o "$H/agent/e2e-diag.zip"
check "diag bundle contains no secrets" docker run --rm -v "$H:/h:ro" --user 0:0 --entrypoint sh "$BACKUP_IMAGE" -c '
  cd /tmp && unzip -q /h/agent/e2e-diag.zip -d d && ls d d/logs >&2 &&
  for s in db_password valkey_password agent_hmac.key backup_hmac.key; do ! grep -rqF "$(cat /h/secrets/$s)" d || exit 1; done &&
  ! grep -rq "AGE-SECRET-KEY" d && ! grep -rq hunter2 d && ! grep -rq "ayse@" d'

echo "--- crash recovery: SIGKILL the agent during a backup"
docker exec -d "$P-ultra-agent-1" /usr/local/bin/ultra-agent ultra backup -r "e2e crash test"
i=0; until docker ps -q --filter name=rdlultra-job- | grep -q .; do i=$((i + 1)); [ $i -lt 100 ] || break; sleep 0.2; done
docker kill -s KILL "$P-ultra-agent-1" >/dev/null
docker start "$P-ultra-agent-1" >/dev/null
i=0; until [ "$(docker inspect -f '{{.State.Health.Status}}' "$P-ultra-agent-1")" = healthy ]; do i=$((i + 1)); [ $i -lt 60 ] || break; sleep 1; done
sleep 3
jobs=$(cli --json jobs)
check "interrupted backup job is FAILED/interrupted" sh -c "echo \"\$1\" | grep -q '\"state\": \"FAILED\"'" _ "$jobs"
check "job container of the killed run removed" sh -c "! docker ps -aq --filter name=rdlultra-job- | grep -q ."
check "lock released after recovery" sh -c "docker exec $P-ultra-agent-1 /usr/local/bin/ultra-agent ultra lock | grep -q '\"lock\": null'"
bl=$(cli --json backups)
check "partial backup is not listed as valid" sh -c "[ \$(echo \"\$1\" | grep -c '\"status\": \"valid\"') -le 1 ]" _ "$bl"
echo "$bl" | grep -E '"(id|status)"' | paste - - | sed 's/^/      /'
check "a new backup works after recovery" cli backup -r "after recovery"

echo
echo "e2e: $PASS passed, $FAILN failed"
[ "$FAILN" = 0 ]
