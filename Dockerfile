# Published as ghcr.io/serrss/hls-ai-analyzer with every release.
# Build:  docker build -t hls-analyzer .
# Run:    docker run --rm hls-analyzer --no-ai https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
#         docker run --rm -e OPENAI_API_KEY hls-analyzer <url>   (or -e ANTHROPIC_API_KEY, -e GEMINI_API_KEY)
#         docker run --rm -v "$PWD:/data" hls-analyzer --no-ai /data/out/master.m3u8

# The jar is the same for every processor, so it is built on the one of the machine.
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
# Maven Central sometimes answers 429 to machines that many people share
ENV MAVEN_OPTS="-Daether.connector.http.retryHandler.count=8 -Daether.connector.http.retryHandler.interval=8000"
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
# The program reads some of the guides from the jar
COPY docs/*.md ./docs/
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
