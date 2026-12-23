# Build context: virtual-sports/football (multi-project Gradle root).
# Base images pinned by multi-arch index digest (amd64+arm64), same digests as casino/backend/Dockerfile
# (re-pin deliberately: update tag and digest together).
FROM eclipse-temurin:21-jdk-alpine@sha256:c07bb82e004a166b5d3d63b84ad70e2e822f228505e2e0c0b8dfdc2890d22f13 AS build
WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties settings-gradle.lockfile ./
COPY gradle ./gradle
COPY config ./config
COPY buildSrc/build.gradle.kts ./buildSrc/
COPY buildSrc/src ./buildSrc/src/
COPY engine/backend/gradle.lockfile ./engine/backend/gradle.lockfile
COPY sportsbook/backend/gradle.lockfile ./sportsbook/backend/gradle.lockfile
COPY engine/backend/src ./engine/backend/src
COPY sportsbook/backend/src ./sportsbook/backend/src
RUN ./gradlew :sportsbook:bootJar --no-daemon

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime-base
RUN apk upgrade --no-cache && addgroup -S appgroup && adduser -S appuser -G appgroup
WORKDIR /app
RUN mkdir -p /app/logs /app/heapdump && chown -R appuser:appgroup /app \
    && chmod 700 /app/logs /app/heapdump
USER appuser
EXPOSE 8082
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-XX:+ExitOnOutOfMemoryError", \
    "-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath=/app/heapdump/heapdump.hprof", \
    "-Xlog:gc*:file=/app/logs/gc.log:time,uptime,level,tags:filecount=3,filesize=10M", \
    "-jar", "/app/app.jar"]

FROM runtime-base AS runtime-prebuilt
COPY sportsbook/backend/build/libs/*.jar /app/app.jar

FROM runtime-base AS runtime
COPY --from=build /workspace/sportsbook/backend/build/libs/*.jar /app/app.jar
