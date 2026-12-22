# Only the Maven-verified executable jar enters this build context.
FROM eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f
ARG BUILD_SHA
ENV BUILD_SHA=$BUILD_SHA
USER 10001:10001
COPY --chmod=0444 app.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
