# RDL Ultra backup image: PostgreSQL client/server tools of the same major as the database, plus age (authenticated
# encryption of every backup artefact), openssl (manifest HMAC; reading legacy AES-CBC backups) and rclone (offsite
# copies to S3-compatible storage or SFTP, O4), curl (release manifests for update.check) and the Docker CLI with the
# compose plugin (O5: the update's short-lived helper runs `docker compose up` through docker-socket-proxy; the image
# never gets the Docker socket itself).
# Used by the `backup` service (nightly fallback, K33) and by the agent's one-off backup/verify/restore/offsite
# containers.
#   docker build -f infra/docker/backup.Dockerfile --build-arg POSTGRES_IMAGE=postgres@sha256:<digest> \
#     -t ghcr.io/rdlultra/backup:<version> .
# POSTGRES_IMAGE must be the exact digest the stack pins (prod.env POSTGRES_IMAGE).
ARG POSTGRES_IMAGE=postgres:17-alpine
FROM ${POSTGRES_IMAGE}
# rclone: official release archive, pinned by version and SHA-256 (from the release's signed SHA256SUMS)
ARG RCLONE_VERSION=1.76.0
ARG RCLONE_SHA256_AMD64=b00f00b3266c3764413afe599d3ec316f6f43b3e0ea8a0bc1d186d2133e46df7
ARG RCLONE_SHA256_ARM64=ee169016675e23a69d77240565133ff7dbc9b33d16fa8f7053d4af39f1eaeb78
ARG TARGETARCH=amd64
RUN set -eu; \
    case "$TARGETARCH" in \
      amd64) sum=$RCLONE_SHA256_AMD64 ;; \
      arm64) sum=$RCLONE_SHA256_ARM64 ;; \
      *) echo "unsupported architecture $TARGETARCH" >&2; exit 1 ;; \
    esac; \
    apk add --no-cache age openssl curl docker-cli docker-cli-compose; \
    wget -qO /tmp/rclone.zip "https://github.com/rclone/rclone/releases/download/v${RCLONE_VERSION}/rclone-v${RCLONE_VERSION}-linux-${TARGETARCH}.zip"; \
    echo "$sum  /tmp/rclone.zip" | sha256sum -c -; \
    unzip -q /tmp/rclone.zip -d /tmp/rclone; \
    install -m 0755 "/tmp/rclone/rclone-v${RCLONE_VERSION}-linux-${TARGETARCH}/rclone" /usr/local/bin/rclone; \
    rm -rf /tmp/rclone /tmp/rclone.zip; \
    age --version && openssl version && rclone version | head -n 1 && docker compose version
COPY infra/backup/ /scripts/
# Runs as the postgres uid (70) in compose and in agent jobs; no entrypoint magic needed.
USER 70:70
ENTRYPOINT []
CMD ["/bin/sh", "/scripts/backup-cron.sh"]
