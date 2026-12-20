# ---- Build stage ----
FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /app

COPY src/main/java ./src/main/java
RUN mkdir -p out/main \
    && find src/main/java -name "*.java" > sources.txt \
    && javac --release 17 -encoding UTF-8 -d out/main @sources.txt \
    && rm sources.txt

# ---- Runtime stage ----
FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

RUN addgroup -S appgroup && adduser -S appuser -G appgroup

COPY --from=builder --chown=appuser:appgroup /app/out/main ./out/main
COPY --chown=appuser:appgroup data ./data
COPY --chown=appuser:appgroup web ./web

ENV HOST=0.0.0.0 \
    PORT=8080 \
    DATA_FILE=data/sample_catalog.json \
    WAL_FILE=/tmp/catalog.wal \
    WAL_SYNC=true \
    RANKER=bm25f

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -qO- "http://127.0.0.1:${PORT}/health" > /dev/null || exit 1

USER appuser

# Exec form ensures SIGTERM reaches the JVM shutdown hook directly.
CMD ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-cp", "out/main", "com.catalogsearch.Main"]
