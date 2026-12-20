# Zing Zing Pharmacy backend: multi-stage build for Render (Docker Web Service).
# Build context: project-backend/. No secrets are baked in; every credential comes from
# Render environment variables at runtime (see .env.example for the names).

# ---- Build: JDK 21 + Maven ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
# Resolve dependencies first so code-only changes reuse this layer.
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
# Tests already run in CI/locally; the image build only packages.
RUN mvn -B -q -DskipTests package && cp target/pharmacy-backend-*.jar /app.jar

# ---- Runtime: JRE 21 ----
FROM eclipse-temurin:21-jre
# tesseract: Fallback Mode OCR for prescription scans (without it every line is flagged for review).
# curl: container health check.
RUN apt-get update \
 && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-eng curl \
 && rm -rf /var/lib/apt/lists/*
RUN useradd --system --create-home --home-dir /app --shell /usr/sbin/nologin pharmacy
WORKDIR /app
COPY --from=build --chown=pharmacy:pharmacy /app.jar /app/app.jar
RUN mkdir -p /app/logs && chown pharmacy:pharmacy /app/logs
USER pharmacy

# Render injects PORT (default 10000); listen on every interface inside the container.
ENV SERVER_ADDRESS=0.0.0.0 \
    PORT=10000 \
    LOG_FILE=/app/logs/pharmacy-app.log \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
EXPOSE 10000

HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
  CMD curl -fsS "http://127.0.0.1:${PORT}/actuator/health" || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
