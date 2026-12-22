# vertx-starter-java

基于 **Vert.x 5 + Java 25 虚拟线程** 的后端开发启动模板，按功能模块组织代码，风格类似 NestJS。

> 另有一个相近的 Kotlin 版：[vertx-starter](https://github.com/yumengjh/vertx-starter)（Vert.x 5 + Kotlin 协程）。两个版本功能、配置、接口和部署方式一致，都适合 AI Coding：Kotlin 版的 handler 直接跑在 event loop 上，性能高一点；Java 版的业务代码跑在虚拟线程上，可以直接调用阻塞 API。区别和怎么选见 [Kotlin 版和 Java 版](https://github.com/yumengjh/vertx-starter/blob/main/docs/java-version.md)。

框架层在 event loop 上处理网络 I/O，业务代码跑在每个请求独立的虚拟线程上，写的是普通的同步 Java，可以直接调用 JDBC 这类阻塞 API。日志输出变慢也不会拖慢请求；内置 Prometheus 指标，能直接看到每个接口的耗时和 event loop 是否被阻塞。和直接跑在 event loop 上的 Kotlin 协程版相比，每个请求多 2 到 4µs 用户态 CPU，延迟没有可测出的差别，同机压测同样能压满本机网络上限。测试方法和数据见 [docs/performance.md](docs/performance.md)。

## 功能

| 功能 | 说明 | 实现位置 |
| --- | --- | --- |
| 模块化结构 | 按功能模块组织代码（Module / Controller / Service / Repository / DTO / Config / ErrorCode），模块全局只创建一次，统一在一处登记和组装依赖 | `core/module/`、`modules/AppModules.java`、[模块开发](docs/modules.md) |
| 路由表 | 每个 Controller 在 `routes(Routes routes)` 里集中声明路由，写法和 Vert.x 官方示例一样：`routes.get("/:id", ctx -> ctx.json(...))`；支持 GET / POST / PUT / PATCH / DELETE、分组嵌套、全局 API 前缀 | `core/http/Controller.java`、`Routes.java` |
| 路由中间件 | 挂在分组或整个控制器上（鉴权等），和 handler 在同一个虚拟线程上执行，抛 `ApiException` 拒绝请求，路由表里显示每个接口经过的中间件 | `core/http/Middleware.java` |
| 虚拟线程 handler | 框架层留在 event loop 上，每个请求的中间件和 handler 交给一个独立的虚拟线程执行，可以直接调用阻塞 API，等 Vert.x `Future` 用 `future.await()` | `core/http/RouteDispatcher.java`、[线程模型](docs/modules.md#线程模型) |
| 统一响应 | `ctx.json(data)` 自动包装成 `{code, message, data}`，成功时 `code` 为 `"OK"`；record 由 Jackson 直接写进响应 Buffer，请求体直接解析成 record，不经过 JsonObject 中转 | `core/http/ApiResponse.java` |
| 分页 | 统一的 `page` / `size` 参数和 `{items, page, size, total, totalPages}` 返回结构 | `core/http/Page.java`、`PageRequest.java` |
| 请求解析 | handler 的参数 `Ctx`：`ctx.body(T.class)` 把 JSON 请求体转成 record，`@Required` 标注必填字段，`ctx.path` / `ctx.query` / `ctx.requireQuery` / `ctx.page()` 读取参数，缺失或不合法时直接返回 400 | `core/http/Ctx.java`、`Required.java` |
| 错误码 | 字符串错误码（如 `GREETING_NOT_FOUND`），通用错误码 + 各模块自定义错误码，前端可以按 code 精确匹配文案 | `core/http/ErrorCode.java`、`CommonErrorCode.java` |
| 参数校验与业务异常 | `Validation.validate(v -> ...)` 字段校验，错误响应带 `errors: [{field, message}]`；请求体缺字段、类型不对也能定位到字段；`ApiException` 携带错误码抛出 | `core/http/Validation.java`、`ApiException.java` |
| 全局错误处理 | 404 / 405 / 413 / 500 等全部返回统一 JSON，堆栈只写入日志 | `core/http/ErrorHandlers.java` |
| 分层配置 | yaml + profile（dev / prod）+ 外部配置文件 + `.env` + 环境变量 + 系统属性，所有来源能力一致；业务模块有自己的配置段；启动时统一校验，写错直接失败 | `core/config/`、[配置说明](docs/configuration.md) |
| 多实例 | 按 `http.instances` 部署多个 HTTP Verticle，用满多个 event loop，共享同一组模块；设为 `0` 时按 CPU 核数（prod 默认） | `MainVerticle.java` |
| 原生传输 | Linux 上用 Netty 的 epoll 原生传输，加载失败时自动退回 NIO，启动信息里显示实际使用的传输；macOS 用 NIO | `Application.java`、`build.gradle.kts` |
| 请求追踪 | 每个请求一个 traceId（沿用或生成 `X-Request-Id`），自动写入日志、响应头和错误响应 | `core/http/TraceId.java` |
| 跨域 | 按配置处理 CORS：dev 允许本机前端，生产需显式配置前端域名；启动时校验不安全的组合（如 `*` + 凭证） | `core/http/Cors.java` |
| 请求处理 | 访问日志（带 traceId，可关闭）、`x-response-time` 响应头、请求体大小限制（1MB）、空闲连接超时、可选的响应压缩 | `core/http/AccessLogHandler.java`、`HttpServerVerticle.java` |
| 启动输出 | 横幅、按 Controller 分组的路由表、就绪信息（地址、profile、PID 等），终端彩色输出 | `core/console/` |
| 日志 | 异步输出，不阻塞业务线程；访问日志单独一个队列，输出跟不上时丢弃而不是卡住 event loop；`text` 格式按级别着色，`json` 格式（prod 默认）给日志系统采集，访问日志带结构化字段 | `core/logging/`、`logback.xml` |
| 优雅停机 | 收到 SIGTERM 时先标记未就绪，等待处理中的请求完成（可配置超时），再逆序停止模块 | `Application.java`、`MainVerticle.java` |
| 健康检查 | `/health/live` 存活、`/health/ready` 就绪，各模块声明自己的检查项（数据库等），每个检查在独立的虚拟线程上并发执行，失败时返回 503 | `core/health/` |
| 监控指标 | `/metrics` 输出 Prometheus 格式：按路由模板统计的请求数和耗时直方图、event loop 调度延迟、JVM 内存 / GC / 线程、进程 CPU | `core/metrics/`、[性能与监控](docs/performance.md) |
| 示例模块 | 一个完整的 CRUD 模块，演示各层写法，可以整体删除 | `modules/greeting/` |
| 测试 | Service 单元测试 + 随机端口启动整个应用的 HTTP 集成测试，共 90 个用例 | `src/test/` |
| 打包 | Shadow 打出 fat jar，`java -jar` 直接运行 | `build.gradle.kts` |
| 原生二进制 | GraalVM native-image 编译成不依赖 JVM 的二进制，启动约 0.02 秒、内存约 47MB | `build.gradle.kts`、[原生二进制说明](docs/native-image.md) |
| 容器镜像 | JVM 镜像和原生镜像两种，amd64 / arm64 多架构，非 root 运行，按容器的 CPU 限制自动设置实例数，发布到 GHCR | `Dockerfile`、`Dockerfile.native`、[容器部署](docs/container.md) |
| 压测 | `scripts/bench.sh` 用 oha 压典型接口，输出每个请求的 CPU 时间、GC 次数和延迟分位，用于优化前后对比 | `scripts/bench.sh`、[性能与监控](docs/performance.md) |
| CI | GitHub Actions，只能手动触发：测试 + fat jar + 冒烟测试，可选编译 Linux / macOS / Windows 原生二进制；容器镜像单独一个工作流，在容器里测试通过后推送 | `.github/workflows/`、`scripts/smoke-test.sh` |

## 依赖清单

所有 `io.vertx` 模块的版本由 `vertx-stack-depchain` BOM 统一管理，Jackson 由 `jackson-bom` 管理，Micrometer 由 `micrometer-bom` 管理，版本号都集中在 `build.gradle.kts` 顶部。

**运行时依赖**

| 依赖 | 版本 | 作用 |
| --- | --- | --- |
| `io.vertx:vertx-web` | 5.2.5 | HTTP 路由、请求体解析（BodyHandler）、响应耗时（ResponseTimeHandler）等 |
| `io.vertx:vertx-config` | 5.2.5 | 多来源配置合并 |
| `io.vertx:vertx-config-yaml` | 5.2.5 | 读取 yaml 格式的配置文件 |
| `com.fasterxml.jackson.core:jackson-databind` | 2.21.9 | record 和 JSON 互转（`JsonObject.mapTo` / `mapFrom` 也依赖它） |
| `com.fasterxml.jackson.datatype:jackson-datatype-jsr310` | 2.21.9 | 支持 `LocalDate`、`OffsetDateTime` 等 `java.time` 类型，输出 ISO-8601 字符串 |
| `ch.qos.logback:logback-classic` | 1.5.32 | SLF4J 日志实现，Vert.x 会自动使用 |
| `io.micrometer:micrometer-registry-prometheus` | 1.18.1（由 `micrometer-bom` 管理） | 指标采集和 Prometheus 输出格式 |
| `io.netty:netty-transport-native-epoll` | 由 Vert.x BOM 管理 | Linux 上的原生传输，x86_64 和 aarch64 各一个带原生库的 jar，只在运行时使用 |

Netty、jackson-annotations 都是传递依赖，不需要单独声明。虚拟线程是 JDK 自带的，不需要额外依赖。

**测试依赖**

| 依赖 | 版本 | 作用 |
| --- | --- | --- |
| `org.junit.jupiter:junit-jupiter` | 5.14.0 | JUnit 5 |
| `org.junit.platform:junit-platform-launcher` | 由 junit-bom 5.14.0 管理 | Gradle 运行 JUnit 5 所需 |
| `io.vertx:vertx-junit5` | 5.2.5 | `VertxExtension`，自动注入和关闭 Vertx |
| `io.vertx:vertx-web-client` | 5.2.5 | 集成测试里用来发 HTTP 请求 |

**构建工具与插件**

| 名称 | 版本 | 作用 |
| --- | --- | --- |
| Gradle Wrapper | 9.9.4 | 构建工具，不需要单独安装 |
| `java` | Gradle 内置 | 编译 Java，toolchain 固定为 JDK 25 |
| `application` | Gradle 内置 | 提供 `./gradlew run` |
| `com.gradleup.shadow` | 9.6.1 | 打 fat jar |
| `org.gradle.toolchains.foojay-resolver-convention` | 1.0.0 | 本机没有 JDK 25 时自动下载 |
| `org.graalvm.buildtools.native` | 1.1.21 | 编译原生二进制（`nativeCompile`）、tracing agent 生成反射元数据 |

## 不包含的内容

模板只提供基础框架，下面这些**目前没有**，需要时再接入：

- 数据库访问（示例模块用的是内存存储）。接入时可以用 `vertx-pg-client` / `vertx-mysql-client`
- 认证鉴权，比如 JWT（`vertx-auth-jwt`）
- 缓存、消息队列、定时任务
- 分布式链路追踪（OpenTelemetry），目前只有轻量的请求级 traceId；指标见 [docs/performance.md](docs/performance.md#监控指标)
- OpenAPI / Swagger 文档
- 后端国际化（用户可见文案由前端根据 `code` 显示，见[国际化](#国际化)）
- 开源许可证（LICENSE）

## 环境

项目需要 JDK 25，用 [mise](https://mise.jdx.dev) 管理。Mac 上把 GraalVM 25 当作日常的 JDK 25，开发、测试、编译原生二进制都用它：

```bash
mise use java@graal25-local   # 或者在项目根目录写 mise.local.toml（已加入 .gitignore）
```

`graal25-local` 是本机登记给 mise 的 GraalVM 25，换成任意 JDK 25 都能开发和测试，只有编译原生二进制需要 GraalVM。Gradle 不需要单独安装，用仓库里的 `./gradlew`；当前 shell 没有激活 mise 时，用 `mise x java@graal25-local -- ./gradlew ...` 执行，下面的命令都按这种写法列出。

## 常用命令

| 命令 | 说明 |
| --- | --- |
| `mise x java@graal25-local -- ./gradlew run` | 开发运行，`dev` profile，监听 `127.0.0.1:8080` |
| `mise x java@graal25-local -- ./gradlew run -Papp.profile=prod` | 指定 profile 运行 |
| `mise x java@graal25-local -- ./gradlew test` | 运行测试 |
| `mise x java@graal25-local -- ./gradlew shadowJar` | 打 fat jar：`build/libs/vertx-starter-java-fat.jar` |
| `mise x java@graal25-local -- java -jar build/libs/vertx-starter-java-fat.jar` | 运行 fat jar |
| `mise x java@graal25-local -- ./gradlew nativeCompile` | 编译原生二进制：`build/native/nativeCompile/vertx-starter-java`，需要 GraalVM，见 [docs/native-image.md](docs/native-image.md) |
| `./scripts/bench.sh` | 压测 fat jar（需要 `oha` 和 `jq`），也可以传原生二进制的路径，见 [docs/performance.md](docs/performance.md) |
| `gh workflow run ci.yml -f native=true` | 手动触发 CI，并编译各平台的原生二进制 |
| `docker build -t vertx-starter-java:jvm .` | 构建 JVM 镜像；原生镜像加 `-f Dockerfile.native`，见 [docs/container.md](docs/container.md) |
| `gh workflow run container.yml` | 手动触发：构建两种镜像，在容器里测试后推送到 GHCR |
| `docker run -p 8080:8080 ghcr.io/yumengjh/vertx-starter-java:jvm` | 运行已发布的镜像，原生镜像用 `:native` |

## 内置接口

| 方法 | 路径 | 说明 | 成功状态码 |
| --- | --- | --- | --- |
| GET | `/health/live` | 存活检查：进程能响应就返回 UP | 200 |
| GET | `/health/ready` | 就绪检查：运行中且各模块的检查都通过，否则返回 503 | 200 |
| GET | `/health` | 同 `/health/ready` | 200 |
| GET | `/metrics` | Prometheus 指标（文本格式），路径由 `metrics.path` 配置 | 200 |
| GET | `/api/v1/greetings/hello?name=xxx` | 示例：读取查询参数 | 200 |
| GET | `/api/v1/greetings?page=1&size=20` | 示例：分页列表 | 200 |
| GET | `/api/v1/greetings/:id` | 示例：按 id 查询，不存在时返回 404 | 200 |
| POST | `/api/v1/greetings` | 示例：创建，请求体 `{"name": "...", "times": 1}` | 201 |
| DELETE | `/api/v1/greetings/:id` | 示例：删除，不存在时返回 404 | 200 |

`/health*` 和 `/metrics` 由框架提供，其他都是 `greeting` 示例模块的接口，不需要时可以和模块一起删掉。

```bash
curl localhost:8080/health/ready
curl -X POST localhost:8080/api/v1/greetings -H 'Content-Type: application/json' -d '{"name":"Vert.x","times":2}'
scripts/smoke-test.sh http://127.0.0.1:8080     # 冒烟测试：请求所有关键接口并检查结果
```

## 项目结构

```text
.env.example                       # 环境变量示例，复制为 .env 用于本地开发
AGENT.md                           # 给 AI Agent 和开发者：两个版本的同步规则、线程模型、代码约定、常用命令
CLAUDE.md                          # 只有一行 @AGENT.md，让 Claude Code 读取 AGENT.md
docs/configuration.md              # 配置详细说明
docs/modules.md                    # 模块开发：线程模型、生命周期、线程安全、模块间依赖、健康检查、停机
docs/native-image.md               # 原生二进制说明
docs/container.md                  # 容器部署：两种镜像、运行、Compose、Kubernetes、发布
docs/performance.md                # 性能与监控：压测方法和结果、优化点、指标、调优建议
Dockerfile                         # JVM 镜像
Dockerfile.native                  # 原生镜像
scripts/smoke-test.sh              # 冒烟测试，fat jar、原生二进制和容器镜像都用它验证
scripts/bench.sh                   # 压测：每个请求的 CPU 时间、GC 次数、延迟分位
.github/workflows/ci.yml           # CI：测试、fat jar、各平台原生二进制（手动触发）
.github/workflows/container.yml    # 容器镜像：构建、测试、推送到 GHCR（手动触发）
src/native-agent/                  # tracing agent 的过滤规则
src/main/resources/META-INF/native-image/com.yumg/
├── generated/                     # tracing agent 生成的反射元数据，不要手改
└── manual/                        # 手写的元数据（如打包 conf/*.yaml）
src/main/java/com/yumg
├── Application.java               # main：创建 Vertx、部署 MainVerticle、注册停机钩子
├── MainVerticle.java              # 应用生命周期：加载配置、创建并启动模块、部署 HTTP 实例、停机顺序
├── core/                          # 框架层，写业务时基本不用改
│   ├── config/                    # ConfigLoader（多来源合并）、AppConfig（框架配置）、ConfigSection（模块配置段）、ConfigReader（读取与校验）、ResolvedConfig
│   ├── console/                   # 启动横幅、配置表、路由表、就绪信息（StartupConsole）、终端颜色、Logback 着色
│   ├── health/                    # 健康检查：HealthCheck、HealthService、/health/live、/health/ready
│   ├── json/JsonSupport.java      # 全局共用的 Jackson ObjectMapper（record、java.time）
│   ├── logging/LoggingSetup.java  # 按配置调整日志级别和格式（text / json）
│   ├── metrics/                   # Prometheus 指标：AppMetrics、HTTP 请求指标、event loop 延迟探针、/metrics
│   ├── module/                    # AppModule（模块接口，≈ @Module）、ModuleContext
│   └── http/
│       ├── Controller.java        # 控制器基类（≈ @Controller）
│       ├── Routes.java            # 路由声明：get / post / ...、group 分组、use 中间件
│       ├── Ctx.java               # handler 的参数：读请求（path / query / body / page）、写响应（json / status / error）
│       ├── RouteHandler.java      # handler 接口：ctx -> { ... }
│       ├── RouteDispatcher.java   # 每个请求切到虚拟线程执行中间件和 handler，再切回 event loop 写响应
│       ├── Middleware.java        # 路由级中间件（≈ Guard）
│       ├── HttpServerVerticle.java # 全局 handler、挂载路由、启动服务、优雅停止
│       ├── Requests.java          # 请求参数和请求体解析的实现（由 Ctx 调用）
│       ├── Required.java          # 请求体必填字段注解
│       ├── ApiResponse.java       # 统一响应
│       ├── Validation.java        # Validation.validate(v -> ...) 字段校验、FieldError
│       ├── Page.java              # 分页：Page、PageRequest
│       ├── TraceId.java           # 请求追踪 ID（X-Request-Id）
│       ├── AccessLogHandler.java  # 访问日志
│       ├── Cors.java              # 跨域
│       ├── ErrorCode.java         # 错误码接口 + 通用错误码 CommonErrorCode
│       ├── ApiException.java      # 业务异常、ensure() 校验
│       └── ErrorHandlers.java     # 全局异常处理，404 / 405 / 413 兜底
└── modules/
    ├── AppModules.java            # 模块注册表和依赖组装（≈ 根模块 imports），模块配置段也在这里登记
    └── greeting/                  # 示例 CRUD 模块：Module / Controller / Service / Repository / Dtos / Config / ErrorCode
src/main/resources
├── conf/application.yaml          # 基础配置
├── conf/application-{dev,prod}.yaml
├── build-info.properties          # 构建时由 Gradle 写入项目名和版本
└── logback.xml
src/test/java/...                  # 目录结构和 main 对应，support/TestApp 负责启动测试应用
```

## 启动输出

启动时依次输出横幅、配置表（每一项的取值和来源）、按 Controller 分组的路由表和就绪信息：

```text
  ╭───────────────────────────────────────╮
  │  vertx-starter-java  v1.0.0-SNAPSHOT  │
  │  Vert.x 5.2.5  ·  JDK 25.0.4          │
  ╰───────────────────────────────────────╯

01:02:56.308 INFO  [vert.x-virtual-thread-0  ] -                com.yumg.MainVerticle                : Loaded 26 config items (3 overridden)

    app.name                     vertx-starter-java                           application.yaml
    app.profile                  dev                                          default

    http.host                    127.0.0.1                                    application-dev.yaml
    http.port                    18080                                        env HTTP_PORT
    ...

    greeting.maxTimes            10                                           application.yaml
    greeting.defaultName         Vert.x                                       application.yaml

01:02:56.352 INFO  [vert.x-eventloop-thread-0] -                com.yumg.MainVerticle                : Mapped 9 routes

  HealthController
    GET     /health/live
    GET     /health/ready
    GET     /health

  MetricsController
    GET     /metrics

  GreetingController
    GET     /api/v1/greetings/hello
    GET     /api/v1/greetings
    POST    /api/v1/greetings
    GET     /api/v1/greetings/:id
    DELETE  /api/v1/greetings/:id

01:02:56.385 INFO  [vert.x-virtual-thread-0  ] -                com.yumg.MainVerticle                : vertx-starter-java started in 0.33s

  ────────────────────────────────────────────────────────
    Profile     dev
    Local       http://127.0.0.1:18080
    API         http://127.0.0.1:18080/api/v1
    Health      http://127.0.0.1:18080/health/ready
    Metrics     http://127.0.0.1:18080/metrics
    Modules     GreetingModule
    Instances   1 × HttpServerVerticle
    Transport   nio
    CORS        /http://(localhost|127\.0\.0\.1)(:\d+)?/
    Config      application.yaml → application-dev.yaml → env(HTTP_PORT)
    PID         15703
  ────────────────────────────────────────────────────────
```

- 启动流程运行在 MainVerticle 的虚拟线程上（`vert.x-virtual-thread-0`），路由表由第一个 HTTP 实例的 event loop 打印；macOS 上传输层显示 `nio`，Linux 上是 `epoll`
- 在终端里运行时会着色：日志级别按严重程度着色，HTTP 方法按动词着色，路径参数 `:id` 高亮，`prod` profile 显示为红色
- 配置表列出每个配置项的最终取值和来源（哪个 yaml、`.env`、环境变量还是 `-D`），敏感配置显示为 `******`，详见[配置文档](docs/configuration.md#查看生效的配置)
- 颜色由配置项 `console.color` 控制：`auto`（默认，输出到终端才开启，遵守 `NO_COLOR`）/ `always` / `never`。`./gradlew run` 默认 `always`，`-Pconsole.color=never` 可以关闭
- `console.banner=false`（`CONSOLE_BANNER=false`）关闭横幅
- `logging.format=json`（prod 默认）时不打印横幅、不着色，每行输出一个 JSON，见[日志](#日志)
- 监听 `0.0.0.0` 时额外显示局域网地址（Network），会跳过虚拟机、容器和 VPN 的虚拟网卡
- 文本日志的格式在 `logback.xml` 里修改，`%clr(...)` 按日志级别着色，`%clr(...){cyan}` 指定颜色

## 新增业务模块

> 模块的线程模型、生命周期、线程安全、模块之间的依赖、健康检查和停机流程，详见 **[docs/modules.md](docs/modules.md)**。

在 `modules/` 下新建目录，写 Controller、Service、Module，再到 `AppModules.java` 里登记：

```java
// modules/user/UserController.java：本模块的路由都在这里
public final class UserController extends Controller {

    private final UserService users;
    private final Middleware requireToken;

    public UserController(UserService users, Middleware requireToken) {
        super("/users");
        this.users = users;
        this.requireToken = requireToken;
    }

    @Override
    protected void routes(Routes routes) {
        // GET /api/v1/users?page=1&size=20
        routes.get(ctx -> ctx.json(users.list(ctx.page())));

        // POST /api/v1/users → 201
        routes.post(ctx -> {
            CreateUserRequest request = ctx.body(CreateUserRequest.class);
            ctx.json(users.create(request));
        });

        // GET /api/v1/users/:id
        routes.get("/:id", ctx -> ctx.json(users.get(ctx.path("id"))));

        // DELETE /api/v1/users/:id，先经过 requireToken
        routes.group(requireToken, auth ->
            auth.delete("/:id", ctx -> users.delete(ctx.path("id"))));
    }
}

// modules/user/UserDtos.java：请求体、响应都用 record；必填字段标 @Required，缺失时返回 "is required"
public record CreateUserRequest(@Required String name, @Required String email, String nickname) {
}

// modules/user/UserConfig.java：本模块的配置，对应 application.yaml 里的 user: 段
public record UserConfig(int maxLoginAttempts) {

    public static final ConfigSection<UserConfig> SECTION = ConfigSection.of("user", reader -> new UserConfig(
        reader.integer("maxLoginAttempts", 5, 1, 20)));
}

// modules/user/UserModule.java：组装本模块的对象；需要共享给其他模块的服务公开出来
public final class UserModule implements AppModule {

    private final UserService service;
    private final Middleware requireToken;

    public UserModule(ModuleContext ctx, Pool pool, Middleware requireToken) {
        this.service = new UserService(new PgUserRepository(pool), ctx.config(UserConfig.SECTION));
        this.requireToken = requireToken;
    }

    public UserService service() {
        return service;
    }

    @Override
    public List<Controller> controllers() {
        return List.of(new UserController(service, requireToken));
    }
}

// modules/user/UserErrorCode.java：本模块的业务错误码，code 以模块名开头
public enum UserErrorCode implements ErrorCode {
    USER_NOT_FOUND(404, "User not found"),
    USER_EMAIL_TAKEN(409, "Email already registered");

    private final int httpStatus;
    private final String defaultMessage;

    UserErrorCode(int httpStatus, String defaultMessage) {
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}

// modules/AppModules.java：登记配置段，按依赖顺序创建模块
public static final List<ConfigSection<?>> CONFIG_SECTIONS = List.of(
    GreetingConfig.SECTION, DatabaseConfig.SECTION, UserConfig.SECTION);

public static List<AppModule> create(ModuleContext ctx) {
    DatabaseModule database = new DatabaseModule(ctx);
    AuthModule auth = new AuthModule(ctx);
    UserModule user = new UserModule(ctx, database.pool(), auth.requireToken());
    OrderModule order = new OrderModule(ctx, user.service());     // 模块间依赖通过构造参数传递
    return List.of(new GreetingModule(ctx), database, auth, user, order);
}
```

handler 的参数 `ctx` 是框架的 `Ctx`：`ctx.path / query / body / page` 读请求，`ctx.json(...)` 返回数据。

### 路由写法

写法和 Vert.x 官方示例（`router.get("/hello").handler(ctx -> ctx.json(...))`）一致：路由和处理逻辑写在一起，一眼能看出每个接口做了什么。区别有两点：handler 跑在虚拟线程上，可以直接写阻塞代码；`ctx.json(...)` 的数据会包装成统一响应。

```java
// 一步一行：先读参数，再调 Service，最后写响应
routes.get("/hello", ctx -> {
    String name = ctx.query("name");
    ctx.json(service.hello(name));
});

// 简单的一行写完
routes.get("/:id", ctx -> ctx.json(service.get(ctx.path("id"))));
routes.delete("/:id", ctx -> service.delete(ctx.path("id")));                    // 不调 json：没有 data
routes.post("/jobs", ctx -> ctx.status(202).json(jobs.submit(ctx.body(JobRequest.class))));

// 逻辑多时抽成方法
routes.post("/orders", this::placeOrder);

private void placeOrder(Ctx ctx) {
    PlaceOrderRequest request = ctx.body(PlaceOrderRequest.class);
    Order order = orders.place(ctx.get("userId"), request);
    ctx.json(order);
}
```

### 分组与中间件

- `routes.group("/路径", sub -> { ... })`：路由分组，路径逐层继承，可以任意嵌套；带中间件写 `routes.group("/路径", 中间件, sub -> { ... })`，只加中间件不加路径写 `routes.group(中间件, sub -> { ... })`
- `routes.use(中间件...)`：给当前作用域（整个控制器或某个分组）的所有路由加中间件，写在路由前后效果一样
- 中间件按外层到内层、声明顺序执行，全部通过后才执行 handler

中间件和 handler 运行在同一个虚拟线程上，可以直接阻塞（查库、调用鉴权服务），日志自动带 traceId：

```java
// 例如在 modules/auth/AuthModule.java 里创建，通过构造参数交给需要的控制器
Middleware requireToken = Middleware.of("requireToken", ctx -> {
    String token = ctx.header("Authorization");
    if (token == null) {
        throw ApiException.unauthorized();
    }
    ctx.put("userId", authService.verify(token));     // 结果用 ctx.put 传给 handler
});

// handler 里读取
routes.get("/me", ctx -> ctx.json(users.get(ctx.get("userId"))));
```

- **拒绝请求**：抛 `ApiException`（如 `ApiException.unauthorized()`、`ApiException.forbidden()`），返回统一的错误 JSON
- **提前结束**：调用 `ctx.json(...)` 或者自己 `ctx.response().end(...)`，之后的中间件和 handler 都不会执行
- 启动时的路由表会在每个路由后面列出它经过的中间件，比如 `DELETE  /api/v1/users/:id  [requireToken]`，方便确认鉴权有没有漏挂
- traceId、访问日志、跨域这类全局处理不用中间件，仍然是 `HttpServerVerticle` 里的 Vert.x handler，运行在 event loop 上

新增错误码枚举后，记得加进 `ErrorCodeTest` 的列表里，测试会检查 code 是否全局唯一、是否符合命名规范。

约定：

- **模块全局只创建一次**，Service 和 Repository 会被很多请求的虚拟线程并行调用，必须线程安全（不保存可变状态，或者用并发容器）
- 依赖在 Module 的构造函数里手动组装，模块之间的依赖由 `AppModules` 通过构造参数传递，不用反射做依赖注入
- 业务配置写在模块自己的 `ConfigSection` 里，不要加进框架的 `AppConfig`
- 列表接口统一用 `ctx.page()` 和 `Page<T>`，字段校验统一用 `Validation.validate(v -> ...)`
- Controller 负责解析请求，业务逻辑写在 Service 里（Service 不依赖 HTTP，可以直接写单元测试）
- handler 是普通的同步代码，运行在虚拟线程上，`ctx.json(...)` 的数据自动包装成统一响应。默认状态码：`post` 是 201，其他方法是 200；需要别的状态码时用 `ctx.status(200).json(token)`
- 不调用 `ctx.json` 时，响应里不包含 `data`；需要完全自定义响应时，自己操作 `ctx.response()` 并结束响应
- handler 逻辑多于两三行时抽成私有方法，写成方法引用：`routes.post(this::create)`，方法签名是 `private void create(Ctx ctx)`
- 最终路径是 `http.apiPrefix`（默认 `/api/v1`）+ 控制器路径 + 路由路径；不需要前缀时在构造函数里写 `super("/xxx", false)`
- 静态路径要写在参数路径之前，比如 `routes.get("/hello", ...)` 要在 `routes.get("/:id", ...)` 之前声明
- 模块按登记顺序 `start()`，停机时先等处理中的请求完成，再逆序 `stop()`

## 响应格式与错误处理

所有接口都返回同一种结构，成功和失败都一样：

```json
{ "code": "OK", "message": "ok", "data": { } }
```

```json
{ "code": "GREETING_NOT_FOUND", "message": "Greeting 1 not found", "traceId": "61a97912c144db95" }
```

```json
{
  "code": "VALIDATION_FAILED",
  "message": "Validation failed: name must not be blank; times must be between 1 and 10",
  "errors": [
    { "field": "name", "message": "must not be blank" },
    { "field": "times", "message": "must be between 1 and 10" }
  ],
  "traceId": "8857122b12e88439"
}
```

| 字段 | 说明 |
| --- | --- |
| `code` | 成功时为 `"OK"`；失败时为错误码字符串，前端根据它显示对应的文案 |
| `message` | 英文描述，给开发者和日志看，不建议前端直接展示给用户 |
| `data` | 业务数据，没有数据时不出现 |
| `errors` | 字段级错误，只在能定位到具体字段时出现（`VALIDATION_FAILED`、`INVALID_REQUEST_BODY`）。`field` 是字段路径，嵌套用 `.`、数组用 `[i]`，如 `items[0].qty`；`message` 不含字段名，前端可以直接显示在对应表单项旁边 |
| `traceId` | 只在错误响应里出现，用来定位日志 |

HTTP 状态码会同步设置，由错误码决定。

### 分页

所有列表接口使用同一套约定：

- **请求**：查询参数 `page`（从 1 开始，默认 1）和 `size`（默认 20，最大 100）。参数不合法时返回 `VALIDATION_FAILED`，`errors` 里标明是 `page` 还是 `size`
- **响应**：`data` 是一页数据

```json
{ "code": "OK", "message": "ok",
  "data": { "items": [ ], "page": 2, "size": 20, "total": 135, "totalPages": 7 } }
```

```java
// Controller
routes.get(ctx -> ctx.json(service.list(ctx.page())));   // 个别接口可以覆盖：ctx.page(50, 500)，即默认条数和上限

// Service：查询这一页的数据和总数，组装成 Page
public Page<User> list(PageRequest page) {
    return Page.of(repository.findPage(page.offset(), page.size()), page, repository.count());
}
```

元素类型需要转换时（比如实体转成响应 DTO）用 `page.map(UserView::from)`。

数据量很大、需要无限滚动的场景（如消息流），`OFFSET` 越往后越慢，可以另外用游标分页（`?after=<最后一条的 id>`），但普通的后台列表、表格统一用这一套。

### 错误码

错误码分两类：

- **通用错误码** `CommonErrorCode`：框架层和各模块共用
- **模块错误码**：各模块在自己目录下定义枚举，实现 `ErrorCode` 接口，code 以模块名开头，比如 `GreetingErrorCode.GREETING_NOT_FOUND`

| 通用错误码 | 状态码 | 触发场景 |
| --- | --- | --- |
| `BAD_REQUEST` | 400 | `ApiException.badRequest(...)`，或者其他无法归类的 4xx |
| `VALIDATION_FAILED` | 400 | `Validation.validate(...)` 字段校验不通过（带 `errors`），分页参数不合法，或者 `ApiException.ensure(条件, () -> "消息")` 不满足 |
| `INVALID_REQUEST_BODY` | 400 | `ctx.body(T.class)`：请求体为空、JSON 格式错误，或者缺少 `@Required` 字段、字段类型不对（这两种带 `errors`，如 `times must be an integer`）。多余字段会被忽略 |
| `MISSING_PARAMETER` | 400 | `ctx.path` / `ctx.requireQuery` 缺少参数 |
| `UNAUTHORIZED` | 401 | `ApiException.unauthorized()` |
| `FORBIDDEN` | 403 | `ApiException.forbidden()` |
| `CORS_REJECTED` | 403 | 跨域请求的来源不在白名单内 |
| `NOT_FOUND` | 404 | 路由不存在，或者 `ApiException.notFound(...)` |
| `METHOD_NOT_ALLOWED` | 405 | 路径存在但 HTTP 方法不对 |
| `CONFLICT` | 409 | `ApiException.conflict(...)` |
| `PAYLOAD_TOO_LARGE` | 413 | 请求体超过 1MB |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | 不支持的 Content-Type |
| `INTERNAL_ERROR` | 500 | 未捕获的异常，堆栈只写入日志，不返回给客户端 |
| `SERVICE_UNAVAILABLE` | 503 | 就绪检查失败或正在停机（`/health/ready`） |

抛出错误的写法：

```java
// 字段校验：检查完所有字段再一起返回，响应带 errors
Validation.validate(v -> v
    .check("name", !request.name().isBlank(), "must not be blank")
    .check("times", request.times() >= 1 && request.times() <= config.maxTimes(),
        "must be between 1 and " + config.maxTimes()));

throw new ApiException(GreetingErrorCode.GREETING_NOT_FOUND, "Greeting " + id + " not found");  // 业务错误：模块错误码 + 具体消息
throw new ApiException(UserErrorCode.USER_EMAIL_TAKEN);                                           // 使用默认消息
throw ApiException.notFound("User " + id + " not found");                                         // 通用错误码的快捷写法
ApiException.ensure(!from.isAfter(to), () -> "from must not be after to");                      // 不针对单个字段的校验
```

必填字段不用自己检查：在 record 组件上标 `@Required`，缺失或为 `null` 时 `ctx.body` 直接返回 `INVALID_REQUEST_BODY` 和 `{"field": "name", "message": "is required"}`。

**字段格式问题**（必填、长度、范围、格式）用 `Validation.validate`，统一返回 `VALIDATION_FAILED` 和字段错误，不需要单独定义错误码；**业务规则问题**（不存在、已占用、状态不允许）才定义模块错误码。

错误码规范：

- 全大写加下划线，全局唯一，`OK` 保留给成功响应。这些规则由 `ErrorCodeTest` 检查
- **发布后不要修改或复用已有的 code**，前端和调用方依赖它判断错误类型。废弃的错误码不要删除，而是不再使用
- 需要区分的业务错误就单独定义错误码，不要都用 `BAD_REQUEST`，否则前端无法区分

### 国际化

后端目前不做国际化：`message` 统一用英文，用户看到的文案由前端根据 `code` 显示。以后如果需要后端直接输出多语言内容（邮件、短信、导出文件、开放 API），可以把 `code` 当作翻译文件（`messages_zh_CN.properties` 等）的 key，根据请求头 `Accept-Language` 选择语言，现有结构不需要改动。

## 日志

- **异步输出**：日志先进入队列（8192 条），由后台线程写出，业务线程不会被控制台或管道的 I/O 阻塞。应用日志的队列满时短暂阻塞而不是丢日志；停机时会把队列里剩余的日志写完
- **访问日志单独一个队列**，满了直接丢弃：访问日志每个请求一条，量最大，日志输出跟不上时（stdout 被慢速采集、管道阻塞）宁可丢访问日志，也不让 event loop 等待。网关已经记录访问日志时可以用 `logging.accessLog=false` 关闭
- **两种格式**，由 `logging.format` 控制：

| 格式 | 默认用于 | 说明 |
| --- | --- | --- |
| `text` | dev、test | 按级别着色，固定一列 traceId，适合人看 |
| `json` | prod | 每行一个 JSON（logback 自带的 JsonEncoder），给日志系统（Loki、ELK、云日志等）采集；不打印横幅、不着色 |

```json
{"timestamp":1797843273640,"level":"INFO","threadName":"vert.x-eventloop-thread-1","loggerName":"http.access",
 "mdc":{"traceId":"19f7206aa8fa0587"},
 "kvpList":[{"method":"GET"},{"path":"/health/live"},{"status":"200"},{"bytes":"51"},{"durationMs":"10"}],
 "formattedMessage":"GET /health/live 200 51B 10ms","throwable":null}
```

- traceId 在 `mdc` 里；访问日志的方法、路径、状态码、字节数、耗时以键值对放在 `kvpList` 里，可以直接按状态码、耗时过滤和统计。自己的日志也可以用 SLF4J 的 `log.atInfo().addKeyValue("orderId", id).log("...")` 附带字段
- 日志级别用 `logging.level` 调整（只影响项目自己的包），第三方库的级别在 `logback.xml` 里改

## 请求追踪

每个请求都有一个 traceId，用来把同一个请求的所有日志串起来：

- **来源**：优先沿用请求头 `X-Request-Id`（网关或上游服务传入）；没有传，或者值不合法（只允许字母、数字和 `._:-`，最长 64 位）时，生成一个 16 位十六进制 ID
- **响应**：写回响应头 `X-Request-Id`，错误响应的 JSON 里也带 `traceId` 字段
- **日志**：日志格式里有固定的 traceId 一列。Controller、Service 等请求链路上的日志，以及访问日志、500 错误日志都会自动带上；启动、停机这类非请求日志显示 `-`

```text
13:25:18.029 INFO  [http-12                  ] 61a97912c144db95 c.y.m.greeting.GreetingService      : Created greeting 84cef672-...
13:25:18.043 INFO  [vert.x-eventloop-thread-1] 61a97912c144db95 http.access                          : POST /api/v1/greetings 201 115B 3ms
13:25:18.075 WARN  [vert.x-eventloop-thread-1] gw-7f3a          http.access                          : GET /api/v1/greetings/missing 404 71B 1ms
```

线程名 `http-N` 是请求的虚拟线程（Service、Controller 的日志），`vert.x-eventloop-thread-N` 是 event loop（访问日志、错误日志）。

在代码里读取 traceId：handler 里用 `ctx.traceId()`，Service 等请求链路上的代码用 `TraceId.current()`。调用下游服务时，把它放进 `X-Request-Id` 请求头继续传递。

实现上，traceId 存在 `RoutingContext` 上。`RouteDispatcher` 为每个请求启动虚拟线程时先把它放进 MDC，这个线程只处理这一个请求，随请求结束，MDC 不需要清理，`ThreadLocal` 也不会串到别的请求。event loop 会交替处理很多请求，所以访问日志、错误日志这类在 event loop 上写的日志，用 `TraceId.withMdc` 临时设置。

## 配置

> 完整说明见 **[docs/configuration.md](docs/configuration.md)**，包括每个配置项的作用、生产部署方式、启动校验和新增配置项的步骤。

配置以 yaml 为主，部署时可以覆盖，不需要重新打包。优先级从低到高：

```text
conf/application.yaml < conf/application-{profile}.yaml < ./config/application.yaml < ./.env < 环境变量 < -D 系统属性
```

| 配置项 | 默认值 | 环境变量 | 说明 |
| --- | --- | --- | --- |
| `app.name` | `vertx-starter-java` | `APP_NAME` | 应用名 |
| `app.profile` | `dev` | `APP_PROFILE` | profile，决定加载哪个 `application-{profile}.yaml` |
| `http.host` | `0.0.0.0`（dev 下是 `127.0.0.1`） | `HTTP_HOST` | 监听地址 |
| `http.port` | `8080` | `HTTP_PORT` | 监听端口，0-65535 |
| `http.instances` | `1`（prod 下是 `0`） | `HTTP_INSTANCES` | `HttpServerVerticle` 实例数，0-256，`0` 表示按 CPU 核数 |
| `http.apiPrefix` | `/api/v1` | `HTTP_API_PREFIX` | 全局 API 前缀，必须以 `/` 开头 |
| `http.shutdownTimeoutSeconds` | `30` | `HTTP_SHUTDOWN_TIMEOUT_SECONDS` | 停机时等待处理中的请求完成的最长时间 |
| `cors.allowedOrigins` | 无（只允许同源） | `CORS_ALLOWED_ORIGINS` | 允许跨域的前端来源，逗号分隔 |
| `cors.allowedOriginPatterns` | dev 下允许本机任意端口 | `CORS_ALLOWED_ORIGIN_PATTERNS` | 允许跨域的来源正则 |
| `cors.allowCredentials` | `false` | `CORS_ALLOW_CREDENTIALS` | 是否允许携带 Cookie 等凭证 |
| `cors.allowedHeaders` | `Content-Type, Authorization, X-Request-Id` | `CORS_ALLOWED_HEADERS` | 允许前端携带的请求头 |
| `logging.level` | `INFO` | `LOGGING_LEVEL` | 应用日志级别 |
| `logging.format` | `text`（prod 下是 `json`） | `LOGGING_FORMAT` | 日志格式：`text` / `json` |
| `console.color` | `auto` | `CONSOLE_COLOR` | 控制台颜色：`auto` / `always` / `never` |
| `console.banner` | `true` | `CONSOLE_BANNER` | 是否打印启动横幅 |

以上是常用的框架配置，全部配置项、模块配置和跨域的安全约束见 [docs/configuration.md](docs/configuration.md#配置项参考)。

- **本地开发**：`cp .env.example .env` 后按需修改，`.env` 不会提交
- **所有来源能力一致**：`application.yaml` 是配置项的唯一清单，每一项都能用 yaml、`.env`、环境变量、`-D` 设置。环境变量名按路径自动推导（`cors.allowedHeaders` → `CORS_ALLOWED_HEADERS`），列表用逗号分隔
- **启动校验**：配置不合法时直接启动失败，并列出所有出错的配置项
- **排查**：启动时的配置表显示每一项的取值和来源
- **框架配置和模块配置分开**：`app` / `http` / `cors` / `logging` / `console` 是框架配置（`AppConfig`）；业务模块的配置写在以模块名为顶层 key 的配置段里，由模块自己的 `ConfigSection` 读取，启动时一起校验
- **新增配置项**：yaml 加字段和注释 → 配置类里读取和校验（模块配置还要在 `AppModules.CONFIG_SECTIONS` 登记）→ 更新 `.env.example` 和配置文档；`ConfigConsistencyTest` 会检查这几处是否同步

## 测试

- **单元测试**（如 `GreetingServiceTest`）：直接 new 一个 Service，传入内存 Repository 和配置对象，不启动 Vert.x
- **集成测试**（如 `GreetingControllerTest`）：`TestApp.start(vertx)` 用随机端口、`test` profile 启动完整应用，返回 `WebClient`；`TestApp.json(resp)`、`TestApp.data(resp)`、`TestApp.dataArray(resp)` 用来读取响应
- **配置测试**（`ConfigLoaderTest`、`ResolvedConfigTest`）：配置优先级、每项的来源、环境变量名推导、`.env` 解析、模块配置段、配置校验
- **一致性检查**（`ConfigConsistencyTest`）：`AppConfig`、模块配置段、`application.yaml`、`.env.example`、配置文档保持同步
- **生命周期测试**（`ModuleLifecycleTest`、`HealthServiceTest`）：模块只创建一次、启动失败时的清理、停机时等待处理中的请求、健康检查和就绪状态。用 `new MainVerticle(moduleFactory, configSections)` 只部署测试用的模块
- **规范检查**（`ErrorCodeTest`）：错误码全局唯一、命名规范
- **框架层测试**（如 `RoutesTest`、`TraceIdTest`、`CorsTest`）：不经过 `AppModules`，直接用 `RouteDispatcher.mount` 搭一个最小服务来验证框架行为，比如中间件执行顺序、并发请求下 traceId 不串
- **冒烟测试**（`scripts/smoke-test.sh`）：对已经启动的服务请求所有关键接口，CI 里对 fat jar 和原生二进制都会执行。新增接口后在脚本里补一条检查
- 测试方法是普通的 JUnit 方法，配合 `VertxExtension` 注入 `Vertx`。测试代码运行在 JUnit 线程上，不在 event loop 上，等待 Vert.x 的 `Future` 直接用 `future.await()`

## 注意事项

- **Shadow 必须配置 `duplicatesStrategy = INCLUDE`**。Shadow 9 默认会丢弃重复文件，导致 `META-INF/services` 没有合并。fat jar 启动时会报 `unknown configuration format: json`，而 `test` 和 `run` 测不出这个问题。修改打包配置后，要实际运行一次 fat jar
- **项目固定用 JDK 25 编译**（toolchain），本机没有时 Gradle 自动下载。运行 Gradle 9 本身只要求 JDK 17 及以上。fat jar 的 manifest 里声明了 `Enable-Native-Access`，`java -jar` 运行时不用再加 `--enable-native-access=ALL-UNNAMED`；用 `java -cp` 等方式启动时需要自己加上
- **Service 会被很多虚拟线程并行调用**。每个请求一个虚拟线程，同一个 Service 同时被多个请求调用，里面不要保存没有同步保护的可变状态，需要时用并发容器，详见 [docs/modules.md](docs/modules.md#线程安全)
- **业务代码可以阻塞，event loop 不行**。Controller、中间件、Service、模块的 `start()` / `stop()` 都在虚拟线程上，JDBC、`Thread.sleep` 可以直接用；`core/http` 的全局 handler、`ErrorHandlers`、指标探针运行在 event loop 上，里面不能有阻塞调用。在 event loop 上调 `future.await()` 会直接抛 `IllegalStateException`
- **不要用 Vert.x 的 `ThreadingModel.VIRTUAL_THREAD` 部署业务 Verticle**：那种模式下同一个实例里的任务串行执行，一个 handler 阻塞会让其他请求排队。也不要自己 `new Thread` 或建线程池跑请求逻辑，框架已经给每个请求一个虚拟线程
- **traceId 只在请求的虚拟线程上自动带上**。如果自己写 `future.onSuccess(...)` 这类回调（在 event loop 上执行）或者把任务交给别的线程，那里的日志不会带 traceId，改成 `future.await()` 的顺序写法即可。event bus 消费者、定时任务不在请求上下文里，traceId 显示为 `-`
- **一个请求只能调用一次 `ctx.json` / `ctx.error`**，再次调用会抛异常（返回 500），避免两处代码各写一份响应却只有一份生效
- **自定义全局 handler 要注意顺序**。Vert.x 5 要求平台级 handler（实现 `PlatformHandler`）排在 `BodyHandler` 等之前。普通 handler 挂在它们前面，启动时会直接报 `IllegalStateException`
- **路由表在每次启动时只打印一次**，多实例部署时也是一份
- **新增 DTO 或依赖后，原生二进制可能需要重新生成反射元数据**。JVM 上一切正常不代表原生二进制也正常，步骤见 [docs/native-image.md](docs/native-image.md#什么时候需要重新生成)
- **测试在 `build/test-work` 目录下运行**，不会读到本地的 `.env`；但 shell 里设置的 `HTTP_*` 等环境变量仍然会影响测试
- **存活和就绪要分开配置探针**：`/health/live` 不检查外部依赖，用于存活探针；`/health/ready` 会执行各模块的检查，用于就绪探针和负载均衡。不要把就绪检查配成存活探针，否则数据库抖动时容器会被反复重启
- **停机等待时间要和部署平台配合**：`http.shutdownTimeoutSeconds` 要小于平台的强制终止时间（k8s 的 `terminationGracePeriodSeconds`），k8s 配置示例见 [docs/modules.md](docs/modules.md#优雅停机)
