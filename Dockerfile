# syntax=docker/dockerfile:1

# ---------- Build stage: Maven wrapper on a JDK ----------
FROM eclipse-temurin:22-jdk AS build
WORKDIR /workspace

# The Maven wrapper downloads Maven itself with curl or wget.
RUN command -v curl >/dev/null || (apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*)

# Dependency cache layer: only invalidated when the POM or wrapper change.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
# Tolerate a Windows checkout (CRLF) of the wrapper script.
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw -B -q dependency:go-offline

COPY src/ src/
RUN ./mvnw -B -q -DskipTests package && cp target/expense-tracker-*.jar /workspace/app.jar

# ---------- Runtime stage: JRE only, non-root ----------
FROM eclipse-temurin:22-jre
RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --home-dir /app --shell /usr/sbin/nologin app
# /data is owned by the app user so a fresh named volume mounted there (the
# personal instance's H2 database and backups) inherits that ownership.
RUN install -d -o app -g app -m 750 /data
WORKDIR /app
COPY --from=build --chown=app:app /workspace/app.jar /app/app.jar
USER app

EXPOSE 8080

# Bash /dev/tcp probe of the detail-free health endpoint: no curl needed in the image.
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
