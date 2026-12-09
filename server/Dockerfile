FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY src src
# Maven Central sometimes refuses a download for a moment; a failed build is tried again.
RUN --mount=type=cache,target=/root/.m2 for wait in 10 30 60; do mvn -B -q package -DskipTests && exit 0; sleep $wait; done; mvn -B -q package -DskipTests

FROM eclipse-temurin:21-jre-alpine
COPY --from=build /src/target/livelight-server.jar /app.jar
USER nobody
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app.jar"]
