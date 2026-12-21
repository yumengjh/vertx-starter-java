# vertx-starter-java

Vert.x 5 + Java 25 后端启动模板。这份文件给写代码的人和 AI Agent 看：线程模型、代码约定、常用命令。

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
- 路由：Controller 的 `routes(Routes r)` 里集中声明，写法和 Vert.x 官方示例一致：`r.get("/:id", ctx -> ctx.json(service.get(ctx.path("id"))))`。handler 超过两三行时抽成 `private void xxx(Ctx ctx)`，写成 `r.post(this::xxx)`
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
