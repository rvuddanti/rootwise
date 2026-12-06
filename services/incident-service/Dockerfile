# Build context: repository root (tests need ../../contracts).
# Stage order matters for the classic (non-BuildKit) builder: `runtime` comes before
# `test` so that `--target runtime` never runs the test suite.
FROM gradle:8.14-jdk21 AS build
WORKDIR /src/services/incident-service
COPY services/incident-service/build.gradle services/incident-service/settings.gradle ./
RUN gradle dependencies --no-daemon -q > /dev/null 2>&1 || true
COPY contracts /src/contracts
COPY services/incident-service/src ./src
RUN gradle bootJar -x test --no-daemon -q

FROM eclipse-temurin:21-jre AS runtime
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY --from=build /src/services/incident-service/build/libs/app.jar app.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM build AS test
RUN gradle test --no-daemon
