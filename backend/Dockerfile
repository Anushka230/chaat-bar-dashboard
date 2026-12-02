# ---- build
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

# ---- run (Tesseract is installed so scanned invoice PDFs can be read with OCR)
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-eng wget \
    && rm -rf /var/lib/apt/lists/* && useradd --system --create-home --uid 1001 chaat && mkdir -p /data/imports && chown chaat /data/imports
WORKDIR /app
COPY --from=build /app/target/chaatbar-dashboard-backend-*.jar app.jar
USER chaat
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k"
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD wget -qO- http://localhost:8080/actuator/health | grep -q UP || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
