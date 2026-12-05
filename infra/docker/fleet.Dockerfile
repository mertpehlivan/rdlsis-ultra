# RDL Ultra fleet board (K28, vendor side, view only): static Go binary on an empty (scratch) base.
#   docker build -f infra/docker/fleet.Dockerfile --build-arg VERSION=0.2.0 -t ghcr.io/rdlultra/rdlultra-fleet:0.2.0 .
# Build context = repository root. The board shares agent/internal/heartbeat (schema + signature) with the agent;
# it is NOT part of the institution bundle (release manifest / offline bundle) — see fleet/README.md.
FROM golang:1.27-alpine AS build
WORKDIR /src
COPY agent/go.mod ./
RUN go mod download
COPY agent/ ./
ARG VERSION=dev
RUN CGO_ENABLED=0 GOFLAGS=-trimpath go build -ldflags "-s -w -X rdlultra.net/agent/internal/version.Version=${VERSION}" \
      -o /out/ultra-fleet ./cmd/ultra-fleet \
 && /out/ultra-fleet version \
 && mkdir -p /out/data

FROM scratch
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /out/ultra-fleet /usr/local/bin/ultra-fleet
# data directory (index, labels, history); mount a volume here
COPY --from=build --chown=65532:65532 /out/data /var/lib/ultra-fleet
USER 65532:65532
ENV FLEET_LISTEN=:8090 FLEET_DATA=/var/lib/ultra-fleet FLEET_OPERATOR_FILE=/run/secrets/fleet_operator.json
EXPOSE 8090
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 CMD ["/usr/local/bin/ultra-fleet", "healthcheck"]
ENTRYPOINT ["/usr/local/bin/ultra-fleet"]
CMD ["serve"]
