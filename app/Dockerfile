# ---- 빌드 ----
FROM gradle:9.9.3-jdk25-noble AS build
WORKDIR /src

COPY settings.gradle.kts build.gradle.kts ./
COPY src ./src
# 받은 의존성은 BuildKit 캐시에 남겨 두고 다음 빌드에서 다시 쓴다 (소스만 바뀌면 새로 받지 않음)
# 캐시가 꼬이면 `docker builder prune` 로 비운다
RUN --mount=type=cache,target=/home/gradle/.gradle/caches \
    gradle bootJar --no-daemon -q

# ---- 실행 ----
FROM eclipse-temurin:25-jre-noble
WORKDIR /app

# compose 의 healthcheck 가 curl 을 쓴다 (기본 이미지에 없을 때만 설치)
RUN command -v curl > /dev/null || \
    (apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*)

RUN groupadd --system mcsi && useradd --system --gid mcsi --no-create-home mcsi
COPY --from=build /src/build/libs/*.jar app.jar
USER mcsi

# 힙은 컨테이너 메모리 한도(compose 의 mem_limit)의 75%. 메모리가 바닥나면 바로 종료해서 재시작되게 한다
ENV TZ=Asia/Seoul \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
