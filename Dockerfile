# Shared by all services. The build context is the service folder, with its jar already built:
#   docker build -f Dockerfile -t account-service account-service
FROM eclipse-temurin:17-jre

WORKDIR /app
COPY target/*.jar app.jar

# do not run as root
USER 1000

ENTRYPOINT ["java", "-jar", "app.jar"]
