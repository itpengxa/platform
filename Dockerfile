# syntax=docker/dockerfile:1.6
# =============================================================================
# platform（中台基座 GEO 数据服务）镜像
# 构建：docker build -t <registry>/middle-platform/platform:<tag> .
# 说明：管理端/API 静态页面已随 platform-bootstrap/src/main/resources/static 提交，
#       镜像内无需 Node 构建；运行期只需 JDK 21 + 外部 MySQL 8 + Redis。
# =============================================================================
ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-21
ARG RUNTIME_IMAGE=eclipse-temurin:21-jre-jammy

FROM ${MAVEN_IMAGE} AS build
WORKDIR /build
# 依赖缓存层：先复制全部 POM（含模块 POM），再复制源码
COPY pom.xml ./
COPY platform-api/pom.xml platform-api/pom.xml
COPY platform-common/pom.xml platform-common/pom.xml
COPY platform-geo-service/pom.xml platform-geo-service/pom.xml
COPY platform-geo-web/pom.xml platform-geo-web/pom.xml
COPY platform-geo-admin/pom.xml platform-geo-admin/pom.xml
COPY platform-geo-client/pom.xml platform-geo-client/pom.xml
COPY platform-web-ui/pom.xml platform-web-ui/pom.xml
COPY platform-bootstrap/pom.xml platform-bootstrap/pom.xml
RUN mvn -B -ntp -DskipTests dependency:go-offline || true
COPY . .
RUN mvn -B -ntp -DskipTests package \
    && cp platform-bootstrap/target/platform-bootstrap-*.jar /build/platform-bootstrap.jar

FROM ${RUNTIME_IMAGE}
ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+UseG1GC -Duser.timezone=Asia/Shanghai" \
    SPRING_PROFILES_ACTIVE=online \
    SERVER_PORT=8088 \
    LOG_PATH=/data/platform/logs
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 platform \
    && useradd --uid 10001 --gid platform --create-home --home-dir /home/platform platform \
    && mkdir -p /app /data/platform/logs \
    && chown -R platform:platform /app /data/platform
WORKDIR /app
COPY --from=build --chown=platform:platform /build/platform-bootstrap.jar /app/platform-bootstrap.jar
USER platform
EXPOSE 8088
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=5 \
    CMD curl -fsS "http://127.0.0.1:${SERVER_PORT}/actuator/health" || exit 1
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -jar /app/platform-bootstrap.jar --spring.profiles.active=${SPRING_PROFILES_ACTIVE:-online}"]
