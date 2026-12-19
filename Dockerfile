# syntax=docker/dockerfile:1

# The build stage runs on the builder's own platform; the jars are platform independent.
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src
# Install libatomic1 required by the Node binary downloaded by frontend-maven-plugin.
RUN apt-get update \
    && apt-get install -y --no-install-recommends libatomic1 \
    && rm -rf /var/lib/apt/lists/*
COPY . .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

FROM eclipse-temurin:25-jre-alpine AS runtime-base
# Fixed numeric IDs: Kubernetes can only verify runAsNonRoot when USER is numeric.
RUN addgroup -S -g 10001 vetogate \
    && adduser -S -u 10001 -G vetogate vetogate \
    && mkdir -p /app \
    && chown vetogate:vetogate /app
WORKDIR /app
USER 10001:10001

FROM runtime-base AS gateway
COPY --from=build --chown=vetogate:vetogate /src/vetogate-gateway/target/vetogate-gateway-0.3.2.jar /app/gateway.jar
COPY --from=build --chown=vetogate:vetogate /src/vetogate-demo-tools/target/vetogate-demo-tools-0.3.2-exec.jar /app/demo-tools.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/gateway.jar", "--spring.profiles.active=demo"]

FROM runtime-base AS demo-payments
COPY --from=build --chown=vetogate:vetogate /src/vetogate-demo-tools/target/vetogate-demo-tools-0.3.2-exec.jar /app/demo-tools.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "/app/demo-tools.jar", "payments"]

FROM runtime-base AS demo-idp
COPY --from=build --chown=vetogate:vetogate /src/vetogate-demo-idp/target/vetogate-demo-idp-0.3.2-exec.jar /app/demo-idp.jar
EXPOSE 9000
ENTRYPOINT ["java", "-jar", "/app/demo-idp.jar"]

FROM runtime-base AS demo-agent
COPY --from=build --chown=vetogate:vetogate /src/vetogate-demo-agent/target/vetogate-demo-agent-0.3.2.jar /app/demo-agent.jar
ENTRYPOINT ["java", "-jar", "/app/demo-agent.jar"]
