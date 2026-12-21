# syntax=docker/dockerfile:1
#
# JVM 镜像：源代码 → fat jar → JRE 运行。说明见 docs/container.md。
#
#   docker build -t vertx-starter-java:jvm .
#   docker run --rm -p 8080:8080 vertx-starter-java:jvm

# ---- 构建：JDK 25 编译、打 fat jar。测试在 CI 里跑，这里跳过 ----
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# 缓存 Gradle 依赖和 wrapper，重复构建时不用重新下载（需要 BuildKit，Docker 23+ 默认开启）。
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew shadowJar --no-daemon --console=plain

# ---- 运行：只带 JRE ----
FROM eclipse-temurin:25-jre
RUN groupadd --system --gid 10001 app \
 && useradd --system --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=build /src/build/libs/vertx-starter-java-fat.jar app.jar

# JVM 按容器的内存限制计算堆大小；内存溢出时直接退出，让平台重启容器，而不是带着异常状态继续运行。
ENV APP_PROFILE=prod \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
USER 10001
EXPOSE 8080
# exec 让 java 成为 1 号进程，直接收到 SIGTERM，触发优雅停机。容器后面的参数会传给应用，如 -Dhttp.port=9090。
# 不需要 --enable-native-access：fat jar 的 manifest 里已经声明了 Enable-Native-Access。
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar \"$@\"", "--"]
