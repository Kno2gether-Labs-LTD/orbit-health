# syntax=docker/dockerfile:1
# Orbit Server container image, built from source. The host needs only Docker and git (no JDK).
#
#   docker build -t orbit-server .
#
# Most people never run this by hand: deploy/install.sh builds it through deploy/docker-compose.yml.
# See docs/self-hosting.md (quick start) and docs/server.md (reference).
#
# Already built the distribution yourself (./gradlew :server:installDist)? Dockerfile.prebuilt
# packages it without running Gradle in Docker: set ORBIT_DOCKERFILE=Dockerfile.prebuilt in
# deploy/.env, or run docker build -f Dockerfile.prebuilt -t orbit-server .
#
# Run without Compose (self-signed HTTPS on 8443; phones pin the certificate fingerprint):
#   docker run -d --name orbit -p 127.0.0.1:8443:8443 -v orbit-data:/data --restart unless-stopped \
#     orbit-server run --host orbit.example.com
#   docker logs orbit     # first start prints a one-time setup code; open https://<host>:8443/setup

# ---- Stage 1: build :server:installDist with the repository's Gradle wrapper -------------------
FROM eclipse-temurin:17-jdk AS build

# Heap for the Gradle daemon. 1 GB fits a 2 GB VPS; raise it with --build-arg GRADLE_HEAP=2g.
ARG GRADLE_HEAP=1g
ENV GRADLE_USER_HOME=/gradle-home
WORKDIR /src

# Build files first, so this layer and the dependency download stay cached until they change.
COPY gradlew gradle.properties settings.gradle.kts build.gradle.kts ./
COPY gradle/wrapper/ gradle/wrapper/
COPY ring-core/build.gradle.kts ring-core/
COPY sync-protocol/build.gradle.kts sync-protocol/
COPY content/build.gradle.kts content/
COPY coach-engine/build.gradle.kts coach-engine/
COPY server/build.gradle.kts server/

# Only the server and the modules it depends on (:sync-protocol, :ring-core, :content, :coach-engine) are in the
# build context.
# Trim the settings and root plugins to those, so Gradle never needs the Android SDK or plugin.
RUN sed -i -E 's/^include\(.*\)$/include(":ring-core", ":sync-protocol", ":content", ":coach-engine", ":server")/' settings.gradle.kts \
 && sed -i -E '/com\.android\.|kotlin\.android|plugin\.compose|devtools\.ksp/d' build.gradle.kts \
 && grep -q '^include(":ring-core", ":sync-protocol", ":content", ":coach-engine", ":server")$' settings.gradle.kts \
 && grep -q 'org.jetbrains.kotlin.jvm' build.gradle.kts \
 && chmod +x gradlew

# The Gradle distribution and dependencies live in a BuildKit cache mount, reused across builds.
RUN --mount=type=cache,target=/gradle-home,id=orbit-gradle \
    ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx${GRADLE_HEAP} -Pkotlin.compiler.execution.strategy=in-process \
      :server:dependencies --configuration runtimeClasspath > /dev/null

COPY ring-core/src/main/ ring-core/src/main/
COPY sync-protocol/src/main/ sync-protocol/src/main/
COPY content/src/main/ content/src/main/
COPY coach-engine/src/main/ coach-engine/src/main/
COPY server/src/main/ server/src/main/

RUN --mount=type=cache,target=/gradle-home,id=orbit-gradle \
    ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx${GRADLE_HEAP} -Pkotlin.compiler.execution.strategy=in-process \
      :server:installDist \
 && test -x server/build/install/orbit-server/bin/orbit-server

# ---- Stage 2: runtime (the same image layout as Dockerfile.prebuilt) ---------------------------
FROM eclipse-temurin:17-jre

# Unprivileged user; the data directory is the only writable place it needs.
RUN groupadd --system --gid 10001 orbit \
 && useradd --system --uid 10001 --gid orbit --home-dir /data --shell /usr/sbin/nologin orbit \
 && mkdir -p /data \
 && chown orbit:orbit /data \
 && chmod 0700 /data

COPY --from=build --chown=root:root /src/server/build/install/orbit-server /opt/orbit-server

ENV ORBIT_SERVER_HOME=/data
VOLUME ["/data"]
# 8443: self-signed HTTPS (default). 8080: plain HTTP behind a reverse proxy (--behind-proxy).
EXPOSE 8443 8080

USER orbit:orbit
WORKDIR /data
ENTRYPOINT ["/opt/orbit-server/bin/orbit-server"]
CMD ["run"]
