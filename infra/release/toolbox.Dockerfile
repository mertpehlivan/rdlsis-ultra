# Release toolbox: the tools the infra/release scripts need (bash, jq, GNU tar, docker CLI + buildx, cosign) in one
# image, so the scripts run the same on a Linux CI runner, macOS or Windows (Docker Desktop).
#   docker build -f infra/release/toolbox.Dockerfile -t rdlultra-release-toolbox infra/release
#   docker run --rm -it -v /var/run/docker.sock:/var/run/docker.sock -v "$PWD:/repo" -w /repo rdlultra-release-toolbox bash
# cosign comes from the official sigstore image of the version install.sh pins (COSIGN_VERSION).
FROM ghcr.io/sigstore/cosign/cosign:v3.1.4@sha256:0f06154836d2de34f887a5c273506d52ca43edaa1d9e53e6510fa78a48f69c2d AS cosign
FROM alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f
RUN apk add --no-cache bash coreutils curl docker-cli docker-cli-buildx gzip jq tar
COPY --from=cosign /ko-app/cosign /usr/local/bin/cosign
RUN cosign version >/dev/null && jq --version && docker buildx version
