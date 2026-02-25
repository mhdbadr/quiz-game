# Build stage
FROM gradle:8.12.0-jdk21-alpine AS build

WORKDIR /workspace

COPY build.gradle.kts settings.gradle.kts gradlew gradlew.bat ./
COPY gradle ./gradle
COPY src ./src

RUN sed -i 's/\r$//' gradlew && chmod +x gradlew && ./gradlew shadowJar --no-daemon

# Runtime stage
FROM amazoncorretto:21-alpine3.21

WORKDIR /app

COPY --from=build /workspace/build/libs/*-all.jar app.jar

RUN mkdir -p /app/keys

ENV HOST=0.0.0.0
ENV PORT=8080
ENV RSA_PUBLIC_KEY_PATH=/app/keys/public-key.pem
ENV RSA_PRIVATE_KEY_PATH=/app/keys/private-key.pem

EXPOSE 8080

CMD ["java", "-jar", "app.jar"]
