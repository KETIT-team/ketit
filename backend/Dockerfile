# 이미지는 이미 만들어진 jar를 담기만 한다.
#
# 예전에는 이 안에서 Gradle을 다시 돌렸다. 그런데 파이프라인이 바로 앞 단계에서 테스트와
# 함께 같은 jar를 이미 만든다. 같은 컴파일을 두 번 하느라 배포마다 44~50초를 버렸다.
#
# 그래서 전제가 하나 생겼다 — **빌드 전에 ./gradlew bootJar 가 돌아 있어야 한다.**
# Jenkins는 '백엔드 테스트' 단계에서 test와 bootJar를 함께 돌린다(Jenkinsfile).
# 손으로 배포한다면 이미지를 만들기 전에 아래를 먼저 돌린다.
#
#   docker run --rm -v "$PWD":/src -w /src -v getit-gradle-cache:/gradle-home \
#     -e GRADLE_USER_HOME=/gradle-home eclipse-temurin:21-jdk ./gradlew --no-daemon bootJar
#
# jar가 없으면 COPY가 실패하며 멈춘다. 옛 jar가 섞이는 것을 막으려고 Jenkins는 동기화
# 직전에 배포 디렉터리의 backend를 통째로 지우고 새로 채운다.
FROM eclipse-temurin:21-jre
WORKDIR /app
# 증빙(GETIT_EVIDENCE_ROOT)과 채팅 이미지(CHAT_IMAGE_DIR)의 기본 상대 경로가 ./data 밑이라
# 작업 디렉터리를 /app으로 고정하고 /app/data를 볼륨으로 받는다.
COPY build/libs/*.jar app.jar
EXPOSE 8080
# 힙 상한을 컨테이너 메모리 기준으로 잡는다(compose mem_limit). 없으면 JVM이 호스트 RAM의 25%를
# 잡는데, 한 호스트에 운영·개발 백엔드와 MySQL 둘, Jenkins가 같이 돈다.
# OOM이면 반쯤 죽은 채 버티지 말고 바로 내려가 restart: unless-stopped가 다시 띄우게 한다.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
