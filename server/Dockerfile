# Image de l'API. Le jar est construit avant (CI) : ./gradlew :server:bootJar
# docker build -f server/Dockerfile -t airbxl-server .
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app
COPY server/build/libs/server.jar app.jar
USER app
# Render Free : 512 Mo, peu de CPU → tas limité, GC série, démarrage rapide (C1 seul).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:ReservedCodeCacheSize=48m -XX:MaxMetaspaceSize=128m"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
