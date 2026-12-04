# RDL Ultra backup image: PostgreSQL client/server tools of the same major as the database, plus age (authenticated
# encryption of every backup artefact) and openssl (manifest HMAC; reading legacy AES-CBC backups).
# Used by the `backup` service (nightly fallback, K33) and by the agent's one-off backup/verify containers.
#   docker build -f infra/docker/backup.Dockerfile -t ghcr.io/rdlultra/backup:<version> .
ARG POSTGRES_IMAGE=postgres:17-alpine
FROM ${POSTGRES_IMAGE}
RUN apk add --no-cache age openssl \
 && age --version && openssl version
COPY infra/backup/ /scripts/
# Runs as the postgres uid (70) in compose and in agent jobs; no entrypoint magic needed.
USER 70:70
ENTRYPOINT []
CMD ["/bin/sh", "/scripts/backup-cron.sh"]
