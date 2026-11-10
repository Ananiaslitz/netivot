FROM gradle:8.14-jdk21 AS builder
WORKDIR /app
COPY build.gradle.kts settings.gradle.kts gradle.properties ./
COPY src ./src
RUN gradle installDist --no-daemon

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S sec && adduser -S sec -G sec
COPY --from=builder --chown=sec:sec /app/build/install/ktor-sec ./
USER sec
EXPOSE 8080
ENTRYPOINT ["./bin/ktor-sec"]
