# Contributing to ktor-sec

Thank you for your interest in contributing to **ktor-sec**!

## Architecture Rules

- Strictly respect Clean Architecture boundaries: `domain` -> `application` -> `infrastructure` / `interfaces`.
- `domain` must stay free of web/database framework dependencies.
- Every new state machine rule or persistence invariant must include unit or Testcontainers integration tests.

## Running Tests

Using Docker (no local JDK required):

```bash
docker run --rm -v "${PWD}:/workspace" -w /workspace \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e DOCKER_API_VERSION=1.44 \
  -e JAVA_TOOL_OPTIONS="-Dapi.version=1.44" \
  gradle:8.14-jdk21 gradle test --no-daemon --project-cache-dir /tmp/gradle-project-cache -PbuildDir=/tmp/ktor-sec-build
```

## Commit Standards

This project uses [Conventional Commits](https://www.conventionalcommits.org/) in English with atomic commits:
- `feat`, `fix`, `docs`, `refactor`, `perf`, `test`, `build`, `ci`, `chore`
