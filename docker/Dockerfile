# syntax=docker/dockerfile:1

# --- Stage 1: compilación con Maven ---
FROM eclipse-temurin:21-jdk AS builder
ARG MODULE
WORKDIR /build
COPY . .
# Reutilizar dependencias entre imágenes y reintentos de construcción.
# El bloqueo evita escrituras concurrentes de Maven en el mismo repositorio.
RUN --mount=type=cache,id=paideia-maven,target=/root/.m2,sharing=locked \
    chmod +x mvnw && ./mvnw -B -ntp -U -pl ${MODULE} -am package -DskipTests

# --- Stage 2: runtime con JRE ---
FROM eclipse-temurin:21-jre
ARG MODULE
WORKDIR /app
COPY --from=builder /build/${MODULE}/target/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
