# Image de l'API, construite par Render depuis le dépôt (render.yaml).
# Local : docker build -f server/Dockerfile -t airbxl-server .

# 1) Build : seul :server (et :core en JVM) est compilé ; pas besoin du SDK Android.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon -q :server:bootJar \
    -Dorg.gradle.jvmargs=-Xmx1g -Pkotlin.compiler.execution.strategy=in-process

# 2) Exécution
FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app

# Démarrage rapide, deux leviers (le plan gratuit de Render endort l'API : chaque réveil paie le démarrage) :
#  - jar « éclaté » (app.jar + lib/) : plus de décompression du fat jar au lancement ;
#  - cache AOT du JDK 25 (JEP 483) : classes déjà lues, vérifiées et liées, enregistrées lors d'un
#    démarrage d'entraînement fait ICI, avec le JVM et le classpath exacts de la prod. Un cache obsolète
#    ou incompatible est ignoré par le JVM (démarrage normal, jamais d'échec).
COPY --from=build /src/server/build/libs/server.jar /tmp/server.jar
RUN java -Djarmode=tools -jar /tmp/server.jar extract --destination /app && rm /tmp/server.jar

# Entraînement : le contexte Spring est créé puis le JVM s'arrête (spring.context.exit=onRefresh), sans base
# (Flyway coupé, Hikari ne bloque pas au démarrage) ni port ouvert. Secrets factices, jetés avec ce RUN.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:ReservedCodeCacheSize=48m -XX:MaxMetaspaceSize=128m"
RUN SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:1/aot SPRING_DATASOURCE_USERNAME=aot SPRING_DATASOURCE_PASSWORD=aot \
    SPRING_FLYWAY_ENABLED=false SPRING_DATASOURCE_HIKARI_INITIALIZATION_FAIL_TIMEOUT=-1 \
    AIRBXL_JWT_SECRET=entrainement-aot-entrainement-aot-0000 AIRBXL_CRON_SECRET=aot \
    java -XX:AOTCacheOutput=/app/app.aot -Dspring.context.exit=onRefresh -jar /app/server.jar \
 && chown -R app:app /app

USER app
EXPOSE 8080
ENTRYPOINT ["java", "-XX:AOTCache=/app/app.aot", "-jar", "/app/server.jar"]
