# RDL Ultra web (Next.js) image. Build context: repository root (pnpm workspace).
#   docker build -f infra/docker/web.Dockerfile --build-arg API_URL=http://api:8080 -t rdlultra/web:<version> .
# API_URL is baked into the rewrites at build time (next.config.ts). The runtime is Next's standalone output
# (server.js + traced files only, no dev dependencies, no package manager), run as a fixed non-root uid on a
# read-only root filesystem; compose mounts tmpfs at /app/apps/web/.next/cache and .next/server/route-cache.

FROM node:24-alpine AS deps
RUN corepack enable
WORKDIR /src
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
COPY apps/web/package.json apps/web/package.json
COPY packages/i18n/package.json packages/i18n/package.json
RUN pnpm install --frozen-lockfile

FROM deps AS build
ARG API_URL=http://api:8080
ENV API_URL=${API_URL} NEXT_TELEMETRY_DISABLED=1 NEXT_OUTPUT=standalone
COPY packages packages
COPY apps/web apps/web
RUN pnpm --filter web build \
 && test -f apps/web/.next/standalone/apps/web/server.js

FROM node:24-alpine
RUN addgroup -S -g 10001 ultra && adduser -S -D -H -u 10001 -G ultra ultra
WORKDIR /app
# HOSTNAME: the standalone server binds to $HOSTNAME, which Docker sets to the container id — listen on all
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
# owned by root, read-only for the service user; static assets are not part of the standalone trace
COPY --from=build /src/apps/web/.next/standalone ./
COPY --from=build /src/apps/web/.next/static ./apps/web/.next/static
# Runtime writes (compose mounts tmpfs here): .next/cache (image/fetch cache) and .next/server/route-cache (ISR
# output of revalidated pages). They must NOT exist in the image: Docker creates a missing tmpfs mount point with
# mode 1777, but gives a tmpfs over an existing directory mode 0755 root, which the service user cannot write.
RUN rm -rf apps/web/.next/cache apps/web/.next/server/route-cache
USER 10001:10001
WORKDIR /app/apps/web
EXPOSE 3000
HEALTHCHECK --interval=15s --timeout=5s --start-period=30s --retries=5 \
  CMD wget -q -O /dev/null http://127.0.0.1:3000/robots.txt || exit 1
CMD ["node", "server.js"]
