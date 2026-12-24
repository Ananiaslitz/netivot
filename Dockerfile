FROM gradle:8.14-jdk21 AS builder
WORKDIR /app
COPY build.gradle.kts settings.gradle.kts gradle.properties ./
COPY netivot-contracts/build.gradle.kts netivot-contracts/
COPY netivot-sdk/build.gradle.kts netivot-sdk/
COPY netivot-core/build.gradle.kts netivot-core/
COPY netivot-cli/build.gradle.kts netivot-cli/
COPY netivot-server/build.gradle.kts netivot-server/
COPY netivot-contracts/src netivot-contracts/src
COPY netivot-sdk/src netivot-sdk/src
COPY netivot-core/src netivot-core/src
COPY netivot-cli/src netivot-cli/src
COPY netivot-server/src netivot-server/src
RUN gradle :netivot-server:installDist --no-daemon

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN groupadd -r -g 1000 sec && useradd -r -u 1000 -g sec sec
COPY --from=builder --chown=sec:sec /app/netivot-server/build/install/netivot-server ./
USER sec
EXPOSE 8080
ENTRYPOINT ["./bin/netivot-server"]
