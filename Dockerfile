# syntax=docker/dockerfile:1.7

FROM --platform=$BUILDPLATFORM maven:3.9.12-eclipse-temurin-25-alpine AS builder
WORKDIR /app

COPY pom.xml .
RUN mvn -B --no-transfer-progress dependency:resolve -DincludeScope=runtime

COPY src ./src
RUN mvn -B --no-transfer-progress package -Dmaven.test.skip=true \
    && mv target/procurement-agent-*.jar target/app.jar

FROM eclipse-temurin:25-jre-alpine AS runtime
WORKDIR /app

RUN apk upgrade --no-cache \
    && addgroup -S -g 10001 appgroup \
    && adduser -S -u 10001 -G appgroup -h /app appuser

COPY --from=builder --chown=10001:10001 /app/target/app.jar /app/app.jar

USER 10001:10001

EXPOSE 8080

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC"

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD wget -qO /dev/null http://127.0.0.1:8080/actuator/health/liveness || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
