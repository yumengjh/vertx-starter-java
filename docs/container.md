# 容器部署

项目提供两种镜像，代码和配置方式完全一样，区别只在运行方式：

- **JVM 镜像**（`Dockerfile`）：fat jar 跑在 JRE 25 上
- **原生镜像**（`Dockerfile.native`）：GraalVM native-image 编译的二进制，运行时不需要 JVM

两种镜像都由 GitHub Actions 构建，在容器里跑完冒烟测试和优雅停机检查后推送到 GHCR，同时提供 amd64 和 arm64 架构。

## 两种镜像对比

| | JVM 镜像 | 原生镜像 |
| --- | --- | --- |
| 拉取 | `ghcr.io/yumengjh/vertx-starter-java:jvm` | `ghcr.io/yumengjh/vertx-starter-java:native` |
| 运行时基础镜像 | `eclipse-temurin:25-jre`（Ubuntu，有 shell） | `gcr.io/distroless/base-debian12`（只有 glibc 等基础库，没有 shell） |
| 拉取大小（压缩后） | 待首次 CI 构建后补充 | 待首次 CI 构建后补充 |
| 启动到就绪 | 约 0.3 秒 | 约 0.02 秒 |
| 空闲内存 | 约 230MB，随堆大小变化 | 约 47MB |
| 峰值性能 | 更高，JIT 按运行时数据优化 | 略低，没有 JIT |
| 构建时间（CI） | 待首次 CI 构建后补充 | 待首次 CI 构建后补充 |
| 排查问题 | 可以进容器执行 `jcmd`、`jstack` 等 JDK 工具 | 没有 shell 和 JDK 工具，只能看日志 |
| 适合 | 常规的长时间运行的服务 | 扩缩容频繁、对启动速度和内存敏感的场景，如按请求量自动扩缩、Serverless |

启动时间和内存是 Mac 上直接运行的实测值（见 [native-image.md](native-image.md#对比)），容器里基本一致；拉取大小和构建时间取自 CI。

拿不准时用 JVM 镜像。原生镜像要求所有反射都有元数据，新增依赖和 DTO 时需要额外维护，见 [native-image.md](native-image.md#反射元数据)。

## 镜像的默认设置

| 项目 | JVM 镜像 | 原生镜像 |
| --- | --- | --- |
| profile | `APP_PROFILE=prod` | `APP_PROFILE=prod` |
| 监听 | `0.0.0.0:8080` | `0.0.0.0:8080` |
| 运行用户 | `app`（uid 10001），非 root | `nonroot`（uid 65532），非 root |
| 工作目录 | `/app` | `/app` |
| 1 号进程 | `java`（通过 `exec` 启动，直接收到 SIGTERM） | 二进制本身 |
| JVM 参数 | `JAVA_OPTS=-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError` | 无 |

prod profile 带来的默认行为：

- **HTTP 实例数按 CPU 核数**（`http.instances=0`）。容器里按 CPU 限制计算，比如 `--cpus 2` 或 k8s 的 `limits.cpu: 2` 就是 2 个实例，JVM 和原生二进制都是这样
- **日志输出 JSON**，每行一个，不着色、不打印横幅，见 [README 的日志一节](../README.md#日志)
- **跨域默认只允许同源**，前端在其他域名时用 `CORS_ALLOWED_ORIGINS` 配置

## 运行

```bash
docker run --rm -p 8080:8080 ghcr.io/yumengjh/vertx-starter-java:jvm
docker run --rm -p 8080:8080 ghcr.io/yumengjh/vertx-starter-java:native
```

**配置**和其他部署方式一样，所有配置项都可以用环境变量设置，变量名见 [configuration.md](configuration.md#配置项参考)：

```bash
docker run -d --name app -p 8080:8080 \
  -e CORS_ALLOWED_ORIGINS=https://app.example.com \
  -e LOGGING_LEVEL=DEBUG \
  --stop-timeout 45 \
  ghcr.io/yumengjh/vertx-starter-java:jvm
```

- **环境变量较多时**用 `--env-file prod.env`，文件格式和 `.env` 一样，每行 `KEY=VALUE`。镜像里不会打包 `.env`（`.dockerignore` 排除了），容器里也不会去读它
- **外部配置文件**：挂载到 `/app/config/application.yaml`，只写需要覆盖的项，优先级高于镜像里的 yaml，低于环境变量

```bash
docker run -d -p 8080:8080 -v "$PWD/config:/app/config:ro" ghcr.io/yumengjh/vertx-starter-java:native
```

- **系统属性**：镜像名后面的参数会传给应用，如 `docker run ... ghcr.io/yumengjh/vertx-starter-java:jvm -Dhttp.port=9090`
- **停机等待**：`docker stop` 默认只等 10 秒就强制结束，而应用最多会等 `http.shutdownTimeoutSeconds`（默认 30 秒）让处理中的请求完成。用 `--stop-timeout 45` 或 `docker stop -t 45` 放宽，Compose 里是 `stop_grace_period: 45s`

## Docker Compose

```yaml
# compose.yaml
services:
  app:
    image: ghcr.io/yumengjh/vertx-starter-java:jvm      # 或 :native
    # build: .                                     # 从源代码构建；原生镜像用 build: { context: ., dockerfile: Dockerfile.native }
    ports:
      - "8080:8080"
    environment:
      CORS_ALLOWED_ORIGINS: https://app.example.com
    stop_grace_period: 45s
    deploy:
      resources:
        limits:
          cpus: "2"            # 决定 HTTP 实例数
          memory: 512M         # JVM 镜像的堆大小按它的 75% 计算
    restart: unless-stopped
```

镜像里没有 `curl`、`wget` 这类工具（原生镜像连 shell 都没有），所以没有定义 Docker 的 `HEALTHCHECK`。需要健康检查时用 Kubernetes 的探针，或者在负载均衡器上配置 `/health/ready`。

## Kubernetes

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: vertx-starter-java
spec:
  replicas: 2
  selector:
    matchLabels: { app: vertx-starter-java }
  template:
    metadata:
      labels: { app: vertx-starter-java }
    spec:
      # 要大于 preStop 的 5 秒 + http.shutdownTimeoutSeconds 的 30 秒
      terminationGracePeriodSeconds: 45
      containers:
        - name: app
          image: ghcr.io/yumengjh/vertx-starter-java:jvm
          ports:
            - containerPort: 8080
          env:
            - name: CORS_ALLOWED_ORIGINS
              value: https://app.example.com
          resources:
            requests: { cpu: "1", memory: 512Mi }
            limits:   { cpu: "2", memory: 512Mi }   # cpu 限制决定 HTTP 实例数
          startupProbe:
            httpGet: { path: /health/live, port: 8080 }
            periodSeconds: 2
            failureThreshold: 30
          livenessProbe:
            httpGet: { path: /health/live, port: 8080 }
            periodSeconds: 10
          readinessProbe:
            httpGet: { path: /health/ready, port: 8080 }
            periodSeconds: 5
          lifecycle:
            preStop:
              # 先等负载均衡把这个 Pod 摘掉，再开始停机。原生镜像没有 sleep 命令，用 k8s 自带的 sleep 动作（1.30+）
              sleep: { seconds: 5 }
---
apiVersion: v1
kind: Service
metadata:
  name: vertx-starter-java
spec:
  selector: { app: vertx-starter-java }
  ports:
    - port: 80
      targetPort: 8080
```

- **存活探针用 `/health/live`，就绪探针用 `/health/ready`**，不要混用：数据库不可用时应该暂停接流量，而不是重启容器。原因和停机流程见 [modules.md](modules.md#健康检查)
- **没有设置 CPU 限制时**，`availableProcessors()` 返回的是节点的核数，HTTP 实例数会偏多。这种情况下用 `HTTP_INSTANCES` 显式指定，一般等于 `requests.cpu`
- **内存**：JVM 镜像的堆最多用内存限制的 75%，剩下的留给元空间、线程栈和 Netty 的直接内存；512Mi 能满足示例模块，实际按压测结果调整。原生镜像同样的负载通常更省内存
- 原生镜像的启动探针可以把 `failureThreshold` 调小，它启动只要几十毫秒

## 本地构建

```bash
docker build -t vertx-starter-java:jvm .
docker build -f Dockerfile.native -t vertx-starter-java:native .
```

- 两个 Dockerfile 都是多阶段构建：在容器里编译，最终镜像只包含运行需要的文件。本机不需要安装 JDK 或 GraalVM
- 构建时**不跑测试**，测试在 CI 的 `CI` 工作流里跑；镜像的验证由 `Container` 工作流的冒烟测试完成
- Gradle 的依赖缓存用了 BuildKit 的缓存挂载（Docker 23 及以上默认开启），重复构建不会重新下载
- **原生镜像编译需要几个 GB 内存**（峰值见 [native-image.md](native-image.md#对比)），Docker 虚拟机（Docker Desktop、colima）至少分配 6GB，否则会很慢或者直接被杀掉
- **原生镜像不能交叉编译**：在 Apple Silicon 的 Mac 上构建得到 arm64 镜像，amd64 服务器用的镜像要在 amd64 机器上构建，或者直接用 CI 构建的多架构镜像
- 构建过程需要访问 Docker Hub、GHCR、Maven Central 和 Gradle 的下载地址，网络受限时要配置镜像加速或代理

## CI 构建与发布

`Container` 工作流（`.github/workflows/container.yml`）**只能手动触发**：

```bash
gh workflow run container.yml               # 构建、测试并推送
gh workflow run container.yml -f push=false # 只构建和测试，不推送
```

流程：

1. JVM 和原生两种镜像，分别在 amd64（`ubuntu-latest`）和 arm64（`ubuntu-24.04-arm`）的 runner 上构建，共 4 个任务并行
2. 每个镜像用默认配置（prod profile）启动，限制 2 核 512MB，跑 `scripts/smoke-test.sh`，检查所有关键接口
3. `docker stop` 检查优雅停机：应用要在超时前退出，并输出最后一行日志 `Bye.`；同时检查镜像不是以 root 运行
4. 全部通过后推送单架构镜像，再合并成多架构标签

| 标签 | 说明 |
| --- | --- |
| `jvm`、`native` | 最近一次发布，`docker pull` 时自动选择对应架构 |
| `jvm-<commit>`、`native-<commit>` | 某次提交的镜像（commit 取前 7 位），部署时建议用这种固定版本 |
| `jvm-<commit>-amd64` 等 | 单架构镜像，合并用的中间产物 |

镜像带有 `org.opencontainers.image.source` 标签，GHCR 会把它关联到本仓库，包的可见性跟随仓库：本仓库是公开的，镜像不用登录就能拉取。从本模板创建的私有仓库，镜像也是私有的，拉取前要先 `docker login ghcr.io`（用有 `read:packages` 权限的 token）。

第一次推送时 GHCR 要先创建包，几个任务同时推送偶尔会有一个返回 `denied`。在运行页面点 Re-run failed jobs 重跑失败的任务即可，之后的推送不会再出现。

## 注意事项

- **原生镜像没有 shell**，`docker exec ... sh` 进不去。需要排查时用 `kubectl debug` 挂一个临时的调试容器，或者临时换成 JVM 镜像复现
- **原生二进制针对 x86-64-v3 指令集编译**（GraalVM 默认，要求 CPU 支持 AVX2，2013 年以后的服务器 CPU 基本都支持）。需要在很老的 CPU 上运行时，在 `build.gradle.kts` 的 `buildArgs` 里加 `-march=compatibility`
- **原生二进制动态链接 glibc 和 zlib**：distroless/base 只带 glibc，`Dockerfile.native` 额外从 Debian 12 复制了 `libz.so.1`。不要把运行镜像换成 Alpine（musl libc），会无法启动
- **JVM 参数整体替换**：设置 `JAVA_OPTS` 会覆盖默认值，需要保留默认值时一起写上，如 `JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Xss512k"`
- **日志只输出到 stdout**，由容器平台采集，不要在容器里写日志文件
- **敏感配置**（数据库密码、密钥）用 k8s 的 Secret 或部署平台的密钥管理注入为环境变量，不要写进镜像

## 总结

- 两种镜像同一套代码、同一套配置，默认 prod profile、JSON 日志、非 root、按 CPU 限制自动设置实例数
- 常规服务用 JVM 镜像；对启动速度和内存敏感时用原生镜像，代价是要维护反射元数据、排查手段少
- 部署时三件事要配合好：存活和就绪探针分开、停机等待时间大于 `http.shutdownTimeoutSeconds`、设置 CPU 和内存限制
- 镜像由 `Container` 工作流构建，测试通过才推送，部署时用带 commit 的固定标签
