# RDL Ultra host agent (K32): static Go binary on an empty (scratch) base + CA certificates, < 20 MB.
#   docker build -f infra/docker/agent.Dockerfile --build-arg VERSION=0.2.0 -t ghcr.io/rdlultra/agent:0.2.0 .
# Build context = repository root: the image also carries the deployment templates (infra/compose.prod.yaml,
# caddy/Caddyfile.tmpl + config/settings.env.tmpl — rendered by config.apply, update and `config bootstrap` —,
# maintenance page, socket-proxy policy, backup scripts) so the installer and later config.render use exactly the
# templates of the release they verified.
#
# Runs as root inside the container, deliberately: it must read root-owned 0600 secrets, write the root-owned
# /opt/rdlultra tree, write FAILED markers into backup directories owned by the postgres uid, and create the
# root-only unix socket used by the host `ultra` CLI. Compose drops every capability except DAC_OVERRIDE, sets
# no-new-privileges and a read-only root filesystem, and the container has no Docker socket (only the proxy).
FROM golang:1.27-alpine AS build
WORKDIR /src
COPY agent/go.mod ./
RUN go mod download
COPY agent/ ./
ARG VERSION=dev
RUN CGO_ENABLED=0 GOFLAGS=-trimpath go build -ldflags "-s -w -X rdlultra.net/agent/internal/version.Version=${VERSION}" \
      -o /out/ultra-agent ./cmd/ultra-agent \
 && /out/ultra-agent version

# scratch instead of distroless: nothing but the binary, CA roots (registry/release checks in O5) and templates;
# no shell, no package manager, no dependency on an extra base-image registry.
FROM scratch
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /out/ultra-agent /usr/local/bin/ultra-agent
COPY infra/compose.prod.yaml /usr/share/rdlultra/templates/compose.prod.yaml
COPY infra/caddy/ /usr/share/rdlultra/templates/caddy/
COPY infra/config/ /usr/share/rdlultra/templates/config/
COPY infra/socket-proxy/ /usr/share/rdlultra/templates/socket-proxy/
COPY infra/backup/ /usr/share/rdlultra/templates/backup/
COPY infra/postgres/ /usr/share/rdlultra/templates/postgres/
COPY infra/upgrade/ /usr/share/rdlultra/templates/upgrade/
USER 0:0
EXPOSE 7701
HEALTHCHECK --interval=15s --timeout=5s --start-period=20s --retries=3 CMD ["/usr/local/bin/ultra-agent", "healthcheck"]
ENTRYPOINT ["/usr/local/bin/ultra-agent"]
CMD ["serve"]
