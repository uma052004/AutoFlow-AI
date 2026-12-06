# syntax=docker/dockerfile:1
FROM node:24-bookworm-slim AS frontend
WORKDIR /build
COPY frontend/package*.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/index.html frontend/tsconfig.json frontend/vite.config.ts ./
COPY frontend/src/ ./src/
COPY frontend/public/ ./public/
RUN npm run build

FROM eclipse-temurin:25-jdk AS backend
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/*
WORKDIR /build
COPY backend/mvnw backend/pom.xml ./
COPY backend/.mvn/wrapper/maven-wrapper.properties ./.mvn/wrapper/
COPY backend/src/main/ ./src/main/
RUN --mount=type=cache,target=/root/.m2 sh mvnw -B -DskipTests package

FROM eclipse-temurin:25-jre AS jre
FROM python:3.13-slim
RUN apt-get update && apt-get install -y --no-install-recommends nginx tini ca-certificates && rm -rf /var/lib/apt/lists/*
COPY --from=jre /opt/java/openjdk /opt/java/openjdk
COPY --from=backend /build/target/autoflow-api-0.1.0-SNAPSHOT.jar /opt/autoflow/backend.jar
COPY --from=frontend /build/dist /opt/autoflow/frontend
COPY ai-service/requirements.lock /opt/autoflow/requirements.lock
RUN pip install --no-cache-dir -r /opt/autoflow/requirements.lock
WORKDIR /opt/autoflow
ENV PATH="/opt/java/openjdk/bin:${PATH}" PORT=10000 PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
RUN --network=none java -Djarmode=tools -jar backend.jar extract --destination server \
    && rm backend.jar \
    && cd server \
    && DB_URL=jdbc:postgresql://127.0.0.1:1/autoflow DB_APP_PASSWORD=offline-training \
       DB_OWNER_PASSWORD=offline-training SPRING_FLYWAY_ENABLED=false \
       java -XX:+UseSerialGC -XX:AOTCacheOutput=backend.aot \
       -Dspring.context.exit=onRefresh -jar backend.jar
COPY ai-service/app /opt/autoflow/app
COPY infra/render/nginx.conf infra/render/start.py /opt/autoflow/
USER 10001:10001
EXPOSE 10000
ENTRYPOINT ["/usr/bin/tini","--","python","/opt/autoflow/start.py"]
