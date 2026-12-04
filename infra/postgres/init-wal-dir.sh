#!/bin/sh
# Runs once on first database initialisation: prepares the WAL archive directory.
set -eu
mkdir -p /backup/wal /backup/base
chown -R postgres:postgres /backup/wal /backup/base 2>/dev/null || true
# allow pg_basebackup from the backup container (same Docker network, password auth)
echo "host replication rdlultra all scram-sha-256" >> "$PGDATA/pg_hba.conf"
