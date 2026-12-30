# syntax=docker/dockerfile:1

# ---- dependencies ---------------------------------------------------------
# Java 25 is the current LTS and what pom.xml targets; see the note there on
# why this is not 26.
FROM eclipse-temurin:25-jdk-noble AS deps
WORKDIR /build

# Maven itself and everything the build downloads, about 1,260 files, as a
# layer of their own. The layer changes only with the wrapper, the POM or the
# base image, so every other build finds it in the layer cache and has
# nothing to ask Maven Central for (#432).
#
# In the layer, not in a cache mount: a mount is no part of a layer, so no
# layer cache carries it, and a CI runner starts with an empty one. That was
# every dependency downloaded again on every run, which Maven Central
# answers with 429 on a busy day.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw -B -q dependency:go-offline

# ---- build ----------------------------------------------------------------
FROM deps AS build

COPY src/ src/
# Tests run in their own CI job against a real Postgres. Repeating them here
# would need a database inside the image build for no extra signal.
RUN ./mvnw -B -q package -DskipTests

# Unpack the fat jar so the JVM sees dependencies and application classes as
# separate layers: dependencies change rarely, application classes every build.
# Without --launcher, extract writes application.jar plus lib/, a plain
# class path the JVM's AOT cache can use (nested jars cannot be cached).
RUN cp target/*.jar application.jar \
 && java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# ---- run ------------------------------------------------------------------
FROM eclipse-temurin:25-jre-noble AS runtime
WORKDIR /app

# The app runs as an unprivileged user (USER below). Everything in /app stays
# root-owned and read-only to it, so it writes nothing outside /tmp.
RUN groupadd --system --gid 1001 watchguru \
 && useradd --system --uid 1001 --gid watchguru --no-create-home watchguru

COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./

# Start-up time (#330). On Fly's shared CPU the JVM took about six minutes to
# start, nearly all of it loading, linking and verifying the same classes on
# every boot. A training run here records them in an AOT cache (JDK 25,
# JEP 483/514/515) that every start then maps instead of redoing the work: in
# a local measurement the class data alone cut a one-core start by about 40%.
#
# The training run only builds the Spring context and exits
# (spring.context.exit=onRefresh), with no database: Flyway, Hibernate's
# schema check and its JDBC metadata lookup are switched off for it, and the
# secrets are throwaway values of the right shape. It never serves a request.
# The GC is pinned so the cache always matches what runs: Serial is what the
# JVM would pick on one CPU anyway. If the cache ever does not fit (another
# JVM), the JVM says so in the log and starts normally, only slower.
# The heap is fixed so a builder with lots of RAM cannot switch off compressed
# pointers, which would make the cache unusable on Fly. No network: a bean
# that calls out during start-up fails the build instead of depending on it.
RUN --network=none WATCH_GURU_AUTH_AUDIENCES=training \
    WATCH_GURU_AUTH_SESSION_SECRET=training-only-not-a-secret-0123456789abcdef \
    WATCH_GURU_CREDENTIALS_SECRET=dHJhaW5pbmctb25seS1ub3QtYS1zZWNyZXQtMDEyMzQ1Ng== \
    java -XX:+UseSerialGC -Xmx1g -XX:AOTCacheOutput=app.aot \
        -Dspring.context.exit=onRefresh \
        -Dspring.flyway.enabled=false \
        -Dspring.jpa.hibernate.ddl-auto=none \
        -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
        -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
        -Dspring.datasource.url=jdbc:postgresql://127.0.0.1:1/training \
        -jar application.jar

USER watchguru:watchguru
EXPOSE 8080

# Container-aware heap sizing rather than a fixed -Xmx, so the same image
# behaves on a 512MB and a 4GB allocation. 60% and not more: classes, compiled
# code and threads need some 300MB beside the heap, and a heap that grows into
# them on Fly's 1GB is ended by the kernel, without a word in the log (#451).
# The AOT cache from the training run
# above; -XX:+UseSerialGC must match it.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=60 -XX:InitialRAMPercentage=50 -XX:+ExitOnOutOfMemoryError -XX:+UseSerialGC -XX:AOTCache=app.aot"

# Deliberately no HEALTHCHECK. The JRE image carries no curl or wget, and
# every sensible way to probe from inside would mean installing one just to
# call a URL the orchestrator can already reach. Point the platform's probe at
# /actuator/health, which is exposed and unauthenticated.

# What the container is given as its command goes to the JVM as options, before
# -jar. Fly's release command arrives that way (backend/fly.toml, [deploy]):
# it replaces the command, never the entrypoint. "watch-guru" is only $0.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS \"$@\" -jar application.jar", "watch-guru"]
