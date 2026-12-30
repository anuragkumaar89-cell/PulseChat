# ---- Stage 1: Build executable fat JAR with Maven ----
FROM maven:3.9.9-eclipse-temurin-21-alpine AS build
WORKDIR /app

COPY pom.xml .
RUN mvn -q -B dependency:go-offline

COPY src ./src
RUN mvn -q -B clean package -DskipTests

# ---- Stage 2: Minimal non-root runtime image ----
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -S pulsechat && adduser -S pulsechat -G pulsechat
COPY --from=build /app/target/pulsechat.jar /app/pulsechat.jar
RUN chown -R pulsechat:pulsechat /app

USER pulsechat

ENV PORT=8080 \
    BIND_ADDRESS=0.0.0.0 \
    JAVA_OPTS="-Xms128m -Xmx512m -XX:+UseG1GC"

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
  CMD wget -qO- http://127.0.0.1:${PORT}/api/health | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/pulsechat.jar"]
