# Base images pinned by multi-arch index digest (amd64+arm64), checked against the Docker Hub registry 2026-12-23
# (ai-task-board#428); same digests as casino/backend. Re-pin deliberately: update tag and digest together.
FROM eclipse-temurin:21-jdk-alpine@sha256:c07bb82e004a166b5d3d63b84ad70e2e822f228505e2e0c0b8dfdc2890d22f13 AS build
WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties gradle.lockfile settings-gradle.lockfile ./
COPY gradle ./gradle
COPY config ./config
COPY src ./src
RUN ./gradlew bootJar --no-daemon

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime-base
RUN apk upgrade --no-cache && addgroup -S appgroup && adduser -S appuser -G appgroup
WORKDIR /app
USER appuser
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]

FROM runtime-base AS runtime-prebuilt
COPY build/libs/*.jar /app/app.jar

FROM runtime-base AS runtime
COPY --from=build /workspace/build/libs/*.jar /app/app.jar
