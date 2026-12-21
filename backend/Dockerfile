# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
COPY pom.xml .
COPY .mvn .mvn
COPY mvnw .
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -DskipTests package

FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app
RUN addgroup -S tomato && adduser -S tomato -G tomato
COPY --from=build /app/target/*.jar app.jar
RUN chown tomato:tomato /app/app.jar
USER tomato
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
