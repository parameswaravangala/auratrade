# syntax=docker/dockerfile:1

# ---- build stage ----
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -q -DskipTests package

# ---- runtime stage ----
# TODO (hardening): pin base images by digest once the pipeline is stable.
FROM eclipse-temurin:25-jre
# Apply the Ubuntu security updates while the Temurin base image still ships the prior build: glibc, and
# passwd, which ships login.defs and carries CVE-2026-150246 (shadow-utils, HIGH; fixed in 1:4.17.4-2ubuntu3.2).
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade libc6 libc-bin libc-gconv-modules-extra locales passwd \
    && rm -rf /var/lib/apt/lists/*
# Remove Canonical's pebble service manager from the base image. The app does not use it, and its
# Go standard library (1.27.3) carries CVE-2026-97044/47/48/49/53 (HIGH, fixed in 1.27.5 and 1.26.12),
# which the Trivy gate fails on. Removing the binary is the fix; there is no exception.
RUN rm -f /usr/bin/pebble
RUN groupadd --system aura && useradd --system --gid aura --no-create-home aura
WORKDIR /app
COPY --from=build /workspace/target/auratrade-*.jar app.jar
# The commit this image was built from. The OM-27 window reads it from the running container and
# refuses to continue unless it equals the head it was given (docs/runbooks/om27-historical-identity-migration.md).
ARG GIT_REVISION=unknown
LABEL org.opencontainers.image.revision=$GIT_REVISION
USER aura
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
