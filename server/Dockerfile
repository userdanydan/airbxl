# Image de l'API, construite par Render depuis le dépôt (render.yaml).
# Local : docker build -f server/Dockerfile -t airbxl-server .

# 1) Build : seul :server (et :core en JVM) est compilé ; pas besoin du SDK Android.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon -q :server:bootJar \
    -Dorg.gradle.jvmargs=-Xmx1g -Pkotlin.compiler.execution.strategy=in-process

# 2) Exécution
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app
COPY --from=build /src/server/build/libs/server.jar app.jar
USER app
# Render Free : 512 Mo, peu de CPU → tas limité, GC série, démarrage rapide (C1 seul).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:ReservedCodeCacheSize=48m -XX:MaxMetaspaceSize=128m"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
