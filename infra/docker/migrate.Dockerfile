# RDL Ultra rdl-sis import image (O9): tools/migrate-rdlsis on a JRE, plus the PostgreSQL tools of the stack's major
# version (an uploaded pg_dump is restored into a temporary server inside the job container) and Ultra's catalogue.
# Used only by the agent's one-off import containers (import.source / import.plan / import.migrate); never a service.
#   docker build -f infra/docker/migrate.Dockerfile --build-arg POSTGRES_IMAGE=postgres@sha256:<digest> \
#     -t ghcr.io/rdlultra/migrate:<version> .
# POSTGRES_IMAGE must be the exact digest the stack pins (prod.env POSTGRES_IMAGE), as for the backup image.
ARG POSTGRES_IMAGE=postgres:17-alpine

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY tools/migrate-rdlsis/pom.xml tools/migrate-rdlsis/pom.xml
RUN mvn -B -q -f tools/migrate-rdlsis/pom.xml dependency:go-offline
COPY tools/migrate-rdlsis/src/main tools/migrate-rdlsis/src/main
# the tests need the rdl-sis checkout and Docker; CI runs them in the "migrate tool" job before the image is built
RUN mvn -B -q -f tools/migrate-rdlsis/pom.xml -DskipTests package \
 && mkdir -p /out/lib \
 && cp tools/migrate-rdlsis/target/migrate-rdlsis-*.jar /out/migrate-rdlsis.jar \
 && cp tools/migrate-rdlsis/target/lib/*.jar /out/lib/

FROM ${POSTGRES_IMAGE}
RUN apk add --no-cache openjdk21-jre-headless \
 && java -version
COPY --from=build /out/ /opt/migrate/
COPY catalog/ /opt/migrate/catalog/
# JVM options live in the launcher: JAVA_TOOL_OPTIONS would print a "Picked up …" line into every job log
RUN install -d /opt/migrate/bin \
 && printf '%s\n' '#!/bin/sh' \
      'exec java -XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError -Dfile.encoding=UTF-8 -Djava.io.tmpdir=/tmp -jar /opt/migrate/migrate-rdlsis.jar "$@"' \
      > /opt/migrate/bin/migrate-rdlsis \
 && chmod 0755 /opt/migrate/bin/migrate-rdlsis
ENV ULTRA_CATALOG_DIR=/opt/migrate/catalog \
    HOME=/tmp
# The agent runs it as 70:0 (postgres uid, gid 0 for the root-owned session directory), read-only root, tmpfs /tmp.
USER 70:70
ENTRYPOINT ["/opt/migrate/bin/migrate-rdlsis"]
CMD ["help"]
