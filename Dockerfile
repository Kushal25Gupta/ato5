FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a
WORKDIR /app
COPY backend/service/target/ato5-service-*.jar /app/ato5.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java","-Xmx512m","-jar","/app/ato5.jar","--server.address=0.0.0.0"]
