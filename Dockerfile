# syntax=docker/dockerfile:1.6
# One Dockerfile for every service. Pick the module with the MODULE build argument:
#   docker build --build-arg MODULE=payment-service -t sentinelpay/payment-service .
# docker-compose.yml passes MODULE (and PORT) for each service.

# ---- Build stage: compile the module and the modules it depends on (common-lib) --------
FROM maven:3.9-eclipse-temurin-21 AS build
ARG MODULE
WORKDIR /src

# Copy the POMs first so the dependency download is cached until a POM changes.
COPY pom.xml .
COPY common-lib/pom.xml common-lib/
COPY auth-service/pom.xml auth-service/
COPY payment-service/pom.xml payment-service/
COPY ledger-service/pom.xml ledger-service/
COPY api-gateway/pom.xml api-gateway/
COPY mock-bank-service/pom.xml mock-bank-service/
COPY common-lib/src common-lib/src
COPY ${MODULE}/src ${MODULE}/src

RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl ${MODULE} -am package -DskipTests \
 && cp ${MODULE}/target/${MODULE}-*.jar /app.jar

# ---- Runtime stage: JRE only, non-root user ----------------------------------------------
FROM eclipse-temurin:21-jre-alpine
ARG PORT=8080
RUN addgroup -S app && adduser -S app -G app
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
USER app
EXPOSE ${PORT}
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
