# syntax=docker/dockerfile:1

# ---- build ----------------------------------------------------------------
# Java 25 is the current LTS and what pom.xml targets; see the note there on
# why this is not 26.
FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /build

# Copy the wrapper and POM first so dependency resolution is cached separately
# from the sources. A source-only change then skips the whole download.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline

COPY src/ src/
# Tests run in their own CI job against a real Postgres. Repeating them here
# would need a database inside the image build for no extra signal.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q package -DskipTests

# Unpack the fat jar so the JVM sees dependencies and application classes as
# separate layers: dependencies change rarely, application classes every build.
# Without --launcher, extract writes application.jar plus lib/, a plain
# class path the JVM's AOT cache can use (nested jars cannot be cached).
RUN cp target/*.jar application.jar \
 && java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# ---- run ------------------------------------------------------------------
FROM eclipse-temurin:25-jre-noble AS runtime
WORKDIR /app

# Never root. At run time the image writes nothing outside /tmp; /app is the
# user's only so the build's training run below can write the AOT cache.
RUN groupadd --system --gid 1001 watchguru \
 && useradd --system --uid 1001 --gid watchguru --no-create-home watchguru \
 && chown watchguru:watchguru /app
USER watchguru:watchguru

COPY --from=build --chown=watchguru:watchguru /build/extracted/dependencies/ ./
COPY --from=build --chown=watchguru:watchguru /build/extracted/spring-boot-loader/ ./
COPY --from=build --chown=watchguru:watchguru /build/extracted/snapshot-dependencies/ ./
COPY --from=build --chown=watchguru:watchguru /build/extracted/application/ ./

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
RUN WATCH_GURU_AUTH_AUDIENCES=training \
    WATCH_GURU_AUTH_SESSION_SECRET=training-only-not-a-secret-0123456789abcdef \
    WATCH_GURU_CREDENTIALS_SECRET=dHJhaW5pbmctb25seS1ub3QtYS1zZWNyZXQtMDEyMzQ1Ng== \
    java -XX:+UseSerialGC -XX:AOTCacheOutput=app.aot \
        -Dspring.context.exit=onRefresh \
        -Dspring.flyway.enabled=false \
        -Dspring.jpa.hibernate.ddl-auto=none \
        -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
        -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
        -Dspring.datasource.url=jdbc:postgresql://127.0.0.1:1/training \
        -jar application.jar

EXPOSE 8080

# Container-aware heap sizing rather than a fixed -Xmx, so the same image
# behaves on a 512MB and a 4GB allocation. The AOT cache from the training run
# above; -XX:+UseSerialGC must match it.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:InitialRAMPercentage=50 -XX:+ExitOnOutOfMemoryError -XX:+UseSerialGC -XX:AOTCache=app.aot"

# Deliberately no HEALTHCHECK. The JRE image carries no curl or wget, and
# every sensible way to probe from inside would mean installing one just to
# call a URL the orchestrator can already reach. Point the platform's probe at
# /actuator/health, which is exposed and unauthenticated.

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar application.jar"]
