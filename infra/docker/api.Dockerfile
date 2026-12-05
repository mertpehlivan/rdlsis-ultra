# RDL Ultra API image. Build context: repository root (the jar packages ../../catalog).
#   docker build -f infra/docker/api.Dockerfile -t rdlultra/api:<version> .
# Runtime: fixed non-root uid 10001, read-only root filesystem (compose: tmpfs /tmp), secrets as a Spring config
# tree at /run/secrets/ultra (SPRING_CONFIG_IMPORT=configtree:/run/secrets/ultra/; file name = property name).

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY apps/api/pom.xml apps/api/pom.xml
RUN mvn -B -q -f apps/api/pom.xml dependency:go-offline
COPY catalog catalog
# K28 heartbeat schema shared with the agent and the fleet board (packed into the jar)
COPY agent/internal/heartbeat/schema agent/internal/heartbeat/schema
COPY apps/api/src apps/api/src
RUN mvn -B -q -f apps/api/pom.xml -DskipTests package \
 && cp apps/api/target/rdlultra-api-*.jar /app.jar \
 && java -Djarmode=tools -jar /app.jar extract --layers --launcher --destination /layers

FROM eclipse-temurin:21-jre-alpine
# no curl: the health check uses busybox wget
RUN addgroup -S -g 10001 ultra && adduser -S -D -H -u 10001 -G ultra ultra  && install -d -o 10001 -g 10001 -m 0700 /var/lib/rdlultra/erasure-ledger
WORKDIR /app
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
USER 10001:10001
ENV SPRING_PROFILES_ACTIVE=prod \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Dfile.encoding=UTF-8 -Djava.io.tmpdir=/tmp"
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
