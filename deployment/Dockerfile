# Build context is the repository root:  docker build -f deployment/Dockerfile .

# ---- 1. Angular production build ----
FROM node:24-alpine AS frontend
WORKDIR /app
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npx ng build --configuration production

# ---- 2. Spring Boot jar with the Angular output baked into static resources ----
FROM eclipse-temurin:21-jdk AS backend
WORKDIR /app
COPY backend/gradlew backend/settings.gradle backend/build.gradle ./
COPY backend/gradle gradle
RUN chmod +x gradlew && ./gradlew --no-daemon dependencies > /dev/null 2>&1 || true
COPY backend/src src
COPY --from=frontend /app/dist/sentinel-frontend/browser src/main/resources/static
RUN ./gradlew --no-daemon bootJar -x test \
    && cp build/libs/*-SNAPSHOT.jar /app/app.jar

# ---- 3. Lean runtime image ----
FROM eclipse-temurin:21-jre
RUN groupadd --system sentinel && useradd --system --gid sentinel --no-create-home sentinel
WORKDIR /app
COPY --from=backend /app/app.jar app.jar
USER sentinel
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
# Set PORT to change the port (default 8080); application.yml reads it.
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
