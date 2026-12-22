# Build context: virtual-sports/football (multi-project Gradle root).
FROM eclipse-temurin:21-jdk-alpine AS build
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

FROM eclipse-temurin:21-jre-alpine AS runtime-base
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
