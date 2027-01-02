
FROM eclipse-temurin:25-jre

WORKDIR /app

COPY target/ludo-backend-*.jar app.jar

EXPOSE 8080

# Run the application as a non-root user
USER 10001:10001

ENTRYPOINT ["java","-XX:+UseContainerSupport","-XX:MaxRAMPercentage=75","-jar","/app/app.jar"]
