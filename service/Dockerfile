# M3b: containerized order service (operator convention 2026-12-25 — real
# runtime ships runnable Docker). Multi-stage: full JDK build via the pinned
# Gradle wrapper, JRE-only runtime as a non-root user.
FROM gradle:jdk25 AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon -q installDist

FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S kb && adduser -S kb -G kb
WORKDIR /app
COPY --from=build /src/build/install/order-service /app
USER kb
EXPOSE 8080
ENTRYPOINT ["/app/bin/order-service"]
