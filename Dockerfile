# Build:  docker build -t hls-analyzer .
# Run:    docker run --rm hls-analyzer --no-ai https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
#         docker run --rm -e OPENAI_API_KEY hls-analyzer <url>   (or -e ANTHROPIC_API_KEY, -e GEMINI_API_KEY)
#         docker run --rm -v "$PWD:/data" hls-analyzer --no-ai /data/out/master.m3u8

FROM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
COPY docs/CHECKS.md ./docs/
RUN mvn -B -q -DskipTests package

FROM eclipse-temurin:17-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --uid 10001 analyzer
COPY --from=build /src/target/hls-analyzer.jar /opt/hls-analyzer/hls-analyzer.jar
USER analyzer
WORKDIR /home/analyzer
ENTRYPOINT ["java", "-jar", "/opt/hls-analyzer/hls-analyzer.jar"]
