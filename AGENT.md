# vertx-starter-java

Vert.x 5 + Java 25 后端启动模板。这份文件给写代码的人和 AI Agent 看：两个版本的同步规则、线程模型、代码约定、常用命令。

## 两个版本必须同步

这个模板有两个版本，功能保持一致：

| 版本 | 仓库 | 本地目录 |
| --- | --- | --- |
| Kotlin（Vert.x 5 + Kotlin 协程） | https://github.com/yumengjh/vertx-starter | `../vertx-starter` |
| Java（Vert.x 5 + Java 25 虚拟线程） | https://github.com/yumengjh/vertx-starter-java | `../vertx-starter-java` |

两个仓库通常放在同一个父目录下。**修改本仓库时，必须在同一个任务里把改动同步到另一个版本**，不能只改一边就结束。找不到另一个仓库时，先问用户。

### 必须同步（两边行为一致）

- **框架能力**：路由、中间件、统一响应、错误处理、校验、分页、traceId、CORS、健康检查、指标、日志、启动输出、停机流程
- **对外契约**：接口路径、请求和响应格式、错误码和错误消息、HTTP 状态码、响应头
- **配置**：配置项的名称、默认值、校验规则和环境变量名（`application*.yaml`、`.env.example`、`docs/configuration.md`）
- **示例模块** greeting 的接口和行为
- **脚本**：`scripts/smoke-test.sh` 除产物名外两边完全一致；`scripts/bench.sh` 的场景和输出格式一致
- **构建和部署**：依赖版本（Vert.x、Netty、Jackson、Micrometer、logback 等）、Dockerfile、CI 工作流、原生二进制的构建参数
- **文档**：README 和 `docs/` 里对应的章节，以及测试覆盖的行为

### 不需要同步（各自按语言习惯）

- **写法和并发模型**：协程和虚拟线程、路由 DSL 和 `Ctx`、data class 和 record、可空类型和 `@Required`，按各自仓库的约定写，不要逐行翻译
- **只存在于一个版本的问题**（协程上下文、虚拟线程调度、某个语言特性的坑）：只改一边，在提交说明里写明为什么另一边不用改
- **性能数据**：各自压测，各自写进 `docs/performance.md`

### 同步步骤

1. 在本仓库完成修改，测试通过
2. 在另一个仓库做等价的修改，用那边的写法和约定
3. 两边都跑 `./gradlew test`；改了接口或行为的，两边都跑冒烟测试；改了 DTO 或依赖的，两边都重新生成原生元数据
4. 两边的文档一起更新。两个版本的区别或性能对比有变化时，同时更新 Kotlin 仓库的 `docs/java-version.md` 和两个 README 开头的介绍
5. 两个仓库分别提交，提交说明里注明另一边对应的提交

## 线程模型（最重要）

两层，各司其职：

| 层 | 线程 | 内容 |
| --- | --- | --- |
| 框架层 | **event loop**（多 Reactor：`http.instances` 个 `HttpServerVerticle`，每个一个 event loop） | 网络 I/O、路由匹配、traceId、访问日志、指标、CORS、读取请求体、写响应 |
| 业务层 | **虚拟线程**（每个请求一个，JDK 的 `Thread.ofVirtual()`） | 中间件、Controller 方法、Service、Repository、响应 JSON 序列化、健康检查；模块的 `start()` / `stop()` 运行在 MainVerticle 的虚拟线程上 |

`RouteDispatcher` 在路由匹配后把中间件和 handler 交给一个新的虚拟线程执行，序列化返回值，再切回 event loop 写响应或交给错误处理。

业务代码因此是**普通的同步 Java**：

- 可以直接调用阻塞 API（JDBC、阻塞的 HTTP 客户端、`Thread.sleep`），只占用一个虚拟线程，不影响其他请求
- 等 Vert.x 的 `Future` 用 `future.await()`，只挂起当前虚拟线程
- `ThreadLocal` 可用，日志的 MDC（traceId）由框架在虚拟线程上设置好
- 同一个 Service 会被多个请求**并行**调用：不要在 Service 里放没有同步保护的可变状态，共享状态用并发容器

不要做的事：

- **不要在 event loop 上阻塞**：框架层代码（`core/http` 的全局 handler、`ErrorHandlers`、指标探针）运行在 event loop 上，里面不能有阻塞调用。在 event loop 上调 `future.await()` 会直接抛 `IllegalStateException`
- **不要用 Vert.x 的 `ThreadingModel.VIRTUAL_THREAD` 部署业务 Verticle**：那种模式下同一个实例里的任务串行执行，handler 里调阻塞 API 会让其他请求排队
- 不要自己 `new Thread` / 建线程池跑请求逻辑，框架已经给每个请求一个虚拟线程

补充：handler 自己写响应（`ctx.response().end(...)`）时，响应结束回调（访问日志、指标）会在这个虚拟线程上执行，而不是 event loop。框架的这些回调都是线程安全的；自己往 `addBodyEndHandler` 里加回调时也要保证线程安全。

## 代码约定

- 包结构：`core/` 是框架层（config、http、module、health、metrics、logging、console、json），`modules/<name>/` 是业务模块
- 数据类型用 `record`（DTO、配置、响应结构）；集合用不可变的 `List.of` / `Map.of` / `List.copyOf`
- 路由：Controller 的 `routes(Routes routes)` 里集中声明，写法和 Vert.x 官方示例一致：`routes.get("/:id", ctx -> ctx.json(service.get(ctx.path("id"))))`。读参数、调 Service、写响应超过一行时用块写法，一步一行（见 `GreetingController`）；再复杂就抽成 `private void xxx(Ctx ctx)`，写成 `routes.post(this::xxx)`。两三个路由不用为了共用路径套 `group`，直接写完整路径；`group` 用来给一组路由挂中间件，分组变量用名词命名（`admin`、`orders`），不要叫 `id`
- `ctx.json(data)` 设置响应的 data，自动包装成统一响应 `{code, message, data}`；不调用时没有 `data`；一个请求只能调用一次。状态码默认 POST 201、其他 200，用 `ctx.status(...)` 修改
- 业务错误抛 `ApiException`（带模块自己的 `ErrorCode` 枚举）；字段校验用 `Validation.validate(v -> ...)`；错误响应要带 data 时用 `ctx.error(code, message, data)`
- 请求参数用 `Ctx` 的方法：`ctx.body(T.class)`、`ctx.path("id")`、`ctx.query("q")`、`ctx.requireQuery("q")`、`ctx.page()`、`ctx.header(...)`；中间件传值用 `ctx.put` / `ctx.get`
- 必填的请求体字段用 `@Required` 标注（record 组件上），缺失或为 `null` 时返回 `"is required"`
- 新增配置项：先写进 `src/main/resources/conf/application.yaml`（带默认值和注释），再在 `AppConfig` 或模块的 `ConfigSection` 里读取，同时更新 `.env.example` 和 `docs/configuration.md`（`ConfigConsistencyTest` 会检查）
- 注释和文档用中文，代码标识符用英文
- 业务错误、校验失败用异常表达；`ApiException` 不记录堆栈，放心在正常流程里抛
- 不引入 Lombok、Spring、依赖注入框架；依赖在 `modules/AppModules.java` 里手工组装

## 命令

Mac 上用 mise 管理 JDK，GraalVM 25 同时也是日常用的 JDK 25：

```bash
mise x java@graal25-local -- ./gradlew test               # 测试
mise x java@graal25-local -- ./gradlew run                # 开发运行（dev profile，127.0.0.1:8080）
mise x java@graal25-local -- ./gradlew shadowJar          # fat jar：build/libs/vertx-starter-java-fat.jar
mise x java@graal25-local -- ./gradlew nativeCompile      # 原生二进制：build/native/nativeCompile/vertx-starter-java
mise x java@graal25-local -- ./gradlew -Pagent test && mise x java@graal25-local -- ./gradlew metadataCopy   # 重新生成原生元数据
scripts/smoke-test.sh http://127.0.0.1:8080               # 冒烟测试
scripts/bench.sh                                          # 压测（需要 oha、jq）
```

改动以后至少跑 `./gradlew test`；改了请求体、响应 DTO 或依赖时，重新生成原生元数据并跑一次原生二进制的冒烟测试。
