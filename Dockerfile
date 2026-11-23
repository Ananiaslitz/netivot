FROM gradle:8.14-jdk21 AS builder
WORKDIR /app
COPY build.gradle.kts settings.gradle.kts gradle.properties ./
COPY ktor-sec-contracts/build.gradle.kts ktor-sec-contracts/
COPY ktor-sec-sdk/build.gradle.kts ktor-sec-sdk/
COPY ktor-sec-core/build.gradle.kts ktor-sec-core/
COPY ktor-sec-cli/build.gradle.kts ktor-sec-cli/
COPY ktor-sec-server/build.gradle.kts ktor-sec-server/
COPY ktor-sec-contracts/src ktor-sec-contracts/src
COPY ktor-sec-core/src ktor-sec-core/src
COPY ktor-sec-server/src ktor-sec-server/src
RUN gradle :ktor-sec-server:installDist --no-daemon

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S -g 1000 sec && adduser -S -u 1000 -G sec sec
COPY --from=builder --chown=sec:sec /app/ktor-sec-server/build/install/ktor-sec-server ./
USER sec
EXPOSE 8080
ENTRYPOINT ["./bin/ktor-sec-server"]
