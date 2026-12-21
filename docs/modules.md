# 模块开发

本文档说明业务模块怎么组织：模块的生命周期、线程安全、模块之间怎么共享依赖、模块自己的配置、健康检查和停机流程。路由写法和响应格式见 [README](../README.md)，配置的完整说明见 [configuration.md](configuration.md)。

## 概览

一个模块就是 `modules/` 下的一个目录，包含某个业务领域的全部代码，类似 NestJS 的 `@Module`：

```text
modules/order/
├── OrderModule.java          # 组装本模块的对象，声明对外的路由、健康检查和生命周期
├── OrderController.java      # 路由（≈ @Controller），只负责解析请求、调用 Service
├── OrderService.java         # 业务逻辑，不依赖 HTTP，可以直接写单元测试
├── OrderRepository.java      # 数据访问接口，加上一个或多个实现
├── OrderDtos.java            # 请求体、响应 DTO（record）
├── OrderConfig.java          # 本模块的配置段（ConfigSection）
└── OrderErrorCode.java       # 本模块的业务错误码，code 以 ORDER_ 开头
```

所有模块在 `modules/AppModules.java` 里登记，那里也是整个应用组装依赖的地方：

```java
public final class AppModules {

    public static final List<ConfigSection<?>> CONFIG_SECTIONS = List.of(
        GreetingConfig.SECTION, OrderConfig.SECTION);

    public static List<AppModule> create(ModuleContext ctx) {
        GreetingModule greeting = new GreetingModule(ctx);
        OrderModule order = new OrderModule(ctx);
        return List.of(greeting, order);
    }
}
```

`AppModule` 接口的方法都有默认实现，按需覆盖：

| 方法 | 作用 |
| --- | --- |
| `controllers()` | 对外暴露的 HTTP 路由 |
| `healthChecks()` | 健康检查，由 `/health/ready` 统一执行 |
| `start()` | 初始化：连接数据库、执行迁移、启动定时任务、订阅消息等。运行在虚拟线程上，可以直接阻塞 |
| `stop()` | 释放资源 |
| `name()` | 模块名，显示在启动信息里，默认是类名 |

`ModuleContext` 提供 `vertx()`、框架配置 `appConfig()` 和模块配置 `config(XxxConfig.SECTION)`。

## 线程模型

框架分两层，业务代码只需要关心第二层：

| 层 | 线程 | 内容 |
| --- | --- | --- |
| 框架层 | **event loop**（多 Reactor：`http.instances` 个 `HttpServerVerticle`，每个一个 event loop） | 网络 I/O、路由匹配、traceId、访问日志、指标、CORS、读取请求体、写响应 |
| 业务层 | **虚拟线程**（每个请求一个，JDK 的 `Thread.ofVirtual()`） | 中间件、Controller 方法、Service、Repository、响应 JSON 序列化、健康检查；模块的 `start()` / `stop()` |

一个请求的处理过程（`core/http/RouteDispatcher.java`）：

```text
event loop   接收请求 → traceId、CORS、读取请求体 → 路由匹配
               ↓ 为这个请求启动一个虚拟线程
虚拟线程      设置 MDC（traceId）→ 中间件 → handler → Service / Repository → 序列化返回值
               ↓ 切回 event loop
event loop   写响应；出错时交给全局错误处理，返回统一 JSON
```

所以业务代码是**普通的同步 Java**：

- 可以直接调用阻塞 API（JDBC、阻塞的 HTTP 客户端、`Thread.sleep`），只占用一个虚拟线程，不影响其他请求
- 等待 Vert.x 的 `Future` 用 `future.await()`，只挂起当前虚拟线程
- `ThreadLocal` 可用，日志的 MDC（traceId）由框架在虚拟线程上设置好
- Java 25 里 `synchronized` 不再把虚拟线程钉在载体线程上（JEP 491），需要加锁时可以正常使用

不要做的事：

- **不要在 event loop 上阻塞**：框架层代码（`core/http` 的全局 handler、`ErrorHandlers`、指标探针）运行在 event loop 上，里面不能有阻塞调用。在 event loop 上调 `future.await()` 会直接抛 `IllegalStateException`
- **不要用 Vert.x 的 `ThreadingModel.VIRTUAL_THREAD` 部署业务 Verticle**：那种模式下同一个实例里的任务串行执行，handler 里调阻塞 API 会让其他请求排队（`MainVerticle` 用这个模式只是为了让启动、停机流程能写成顺序代码，它不处理请求）
- **不要自己 `new Thread` 或建线程池跑请求逻辑**，框架已经给每个请求一个虚拟线程

## 生命周期

**模块全局只创建一次**，不管 `http.instances` 设成多少。启动和停机的顺序：

```text
启动  加载并校验配置（框架 + 所有模块配置段，错误一次列出）
      → AppModules.create()：按顺序构造所有模块
      → 按列表顺序调用每个模块的 start()
      → 部署 http.instances 个 HttpServerVerticle，共享同一组 Controller
      → 标记为就绪（/health/ready 返回 200）

停机  收到 SIGTERM / SIGINT
      → 标记为未就绪（/health/ready 返回 503）
      → 停止 HTTP 服务：不再接受新连接，等待处理中的请求完成（最多 http.shutdownTimeoutSeconds 秒）
      → 按列表的逆序调用每个模块的 stop()
      → 写完剩余日志，退出
```

几条规则：

- **构造函数里只做廉价的组装**，比如 new 出 Repository、Service、Controller，创建连接池对象（Vert.x 的连接池是懒连接的）。需要等待的操作（连接、迁移、预热缓存）放进 `start()`
- **`start()` / `stop()` 运行在虚拟线程上**，直接写阻塞代码，等 Vert.x 的 `Future` 用 `future.await()`；失败时直接抛异常
- **`start()` 全局只执行一次**，定时任务、消息消费者放在这里不会重复启动
- **某个模块 `start()` 失败时**，已经启动的模块会被逆序 `stop()`，然后启动失败退出，不会留下半启动的状态。失败的那个模块本身不会被 `stop()`，所以 `start()` 里要自己处理好部分初始化的清理
- **停机时先停 HTTP、再停模块**，所以 `stop()` 执行时已经没有请求在处理，可以放心关闭连接池

## 线程安全

模块只有一份，而每个请求都在自己的虚拟线程上执行，**同一个 Service 会被很多虚拟线程并行调用**。这和 `http.instances` 无关，只有 1 个 HTTP 实例时也是这样。所以：

- **Service、Repository 里不要保存没有同步保护的可变状态**。需要缓存、计数器等共享状态时，用 `ConcurrentHashMap`、`AtomicLong` 这类并发容器，或者放到 Redis 里
- **客户端在模块里创建一个，所有请求共用**：Vert.x 的数据库连接池（`vertx-pg-client` 等）、Redis 客户端、`WebClient` 都是线程安全的；JDBC 用连接池管理连接，不要在多个请求之间共享同一个 `Connection`
- **Controller 的 `routes()` 会被每个 HTTP 实例各调用一次**，用来在各自的 Router 上注册路由。它只应该声明路由，不要在里面创建对象或修改状态
- **需要加锁时**用 `synchronized` 或 `ReentrantLock`，锁内不要做慢操作（网络、数据库），否则会让其他请求排队等锁

示例模块的 `InMemoryGreetingRepository` 就是按这个要求写的：数据放在 `ConcurrentHashMap` 里，序号用 `AtomicLong`，所有请求看到同一份数据。

## 模块之间的依赖

模块需要用到别的模块的功能时，**由 `AppModules` 通过构造参数传进去**，不使用全局单例，也不使用反射做依赖注入：

```java
// modules/user/UserModule.java：把需要共享的服务公开出来
public final class UserModule implements AppModule {

    private final UserService service;

    public UserModule(ModuleContext ctx) {
        this.service = new UserService(new InMemoryUserRepository(), ctx.config(UserConfig.SECTION));
    }

    public UserService service() {
        return service;
    }

    @Override
    public List<Controller> controllers() {
        return List.of(new UserController(service));
    }
}

// modules/order/OrderModule.java：在构造参数里声明依赖
public final class OrderModule implements AppModule {

    private final OrderService service;

    public OrderModule(ModuleContext ctx, UserService users) {
        this.service = new OrderService(new InMemoryOrderRepository(), users);
    }

    @Override
    public List<Controller> controllers() {
        return List.of(new OrderController(service));
    }
}

// modules/AppModules.java：组装，依赖关系一眼能看清
public static List<AppModule> create(ModuleContext ctx) {
    UserModule user = new UserModule(ctx);
    OrderModule order = new OrderModule(ctx, user.service());
    return List.of(user, order);          // 被依赖的放前面：user 先 start，后 stop
}
```

约定：

- **只公开服务，不公开 Repository**。别的模块只能通过 Service 访问本模块的数据，表结构变化不会影响别的模块
- **被依赖的模块放在列表前面**，保证它先启动、后停止
- **不要循环依赖**。两个模块互相需要对方时，通常说明边界划分有问题：把共同的部分拆成第三个模块，或者改成通过 Vert.x event bus 发事件
- **数据库连接池、Redis 这类基础设施做成独立的模块**，在列表最前面创建，把客户端传给需要的业务模块：

```java
public final class DatabaseModule implements AppModule {

    private final Pool pool;

    public DatabaseModule(ModuleContext ctx) {
        DatabaseConfig config = ctx.config(DatabaseConfig.SECTION);
        this.pool = PgBuilder.pool().connectingTo(config.url()).using(ctx.vertx()).build();
    }

    public Pool pool() {
        return pool;
    }

    @Override
    public List<HealthCheck> healthChecks() {
        return List.of(HealthCheck.of("database", () -> pool.query("SELECT 1").execute().await()));
    }

    @Override
    public void stop() {
        pool.close().await();
    }
}

public static List<AppModule> create(ModuleContext ctx) {
    DatabaseModule database = new DatabaseModule(ctx);
    UserModule user = new UserModule(ctx, database.pool());
    OrderModule order = new OrderModule(ctx, database.pool(), user.service());
    return List.of(database, user, order);
}
```

## 模块配置

业务相关的配置写在模块自己的配置段里，不要加进框架的 `AppConfig`：

```java
// modules/order/OrderConfig.java，对应 application.yaml 里的 order: 段
public record OrderConfig(int payTimeoutMinutes) {

    public static final ConfigSection<OrderConfig> SECTION = ConfigSection.of("order", reader -> new OrderConfig(
        reader.integer("payTimeoutMinutes", 30, 1, 1440)));
}

// 模块里读取
OrderConfig config = ctx.config(OrderConfig.SECTION);
```

`ConfigSection` 按对象身份区分，所以每个配置段只创建一个实例，放在 `public static final` 常量里。登记到 `AppModules.CONFIG_SECTIONS` 之后，`ORDER_PAY_TIMEOUT_MINUTES`、`-Dorder.payTimeoutMinutes` 自动可用，启动时和框架配置一起校验。完整步骤见 [configuration.md 的“新增配置项”](configuration.md#新增配置项)。

## 健康检查

健康检查接口由框架提供，模块只需要通过 `healthChecks()` 声明要检查什么：

```java
@Override
public List<HealthCheck> healthChecks() {
    return List.of(
        HealthCheck.of("database", () -> pool.query("SELECT 1").execute().await()),
        HealthCheck.nonCritical("search", searchClient::ping));
}
```

- 检查函数正常返回表示健康，抛出任何异常表示不健康，异常消息会出现在返回结果里
- 每个检查运行在自己的虚拟线程上，可以直接阻塞；所有检查并发执行，每个最多执行 3 秒，超时算不健康
- `HealthCheck.of` 是关键依赖，失败时就绪检查返回 503；`HealthCheck.nonCritical` 失败时只标记为 DOWN，不影响整体状态，适合可以降级的依赖

| 接口 | 用途 | 返回 |
| --- | --- | --- |
| `GET /health/live` | 存活探针 | 进程能响应就返回 200，不检查外部依赖 |
| `GET /health/ready` | 就绪探针、负载均衡健康检查 | 运行中且所有 critical 检查通过返回 200，否则 503 |
| `GET /health` | 人工查看 | 同 `/health/ready` |

就绪检查的返回：

```json
{
  "code": "OK", "message": "ok",
  "data": {
    "status": "UP", "state": "RUNNING", "app": "vertx-starter-java", "profile": "prod",
    "startedAt": "2026-12-21T08:00:00Z",
    "checks": {
      "database": { "status": "UP", "critical": true, "durationMs": 2, "error": null }
    }
  }
}
```

不健康时 HTTP 状态码是 503，`code` 是 `SERVICE_UNAVAILABLE`，`data` 结构相同。`state` 为 `STARTING`、`STOPPING` 时不执行检查，直接返回 503。

存活检查不看外部依赖，是为了避免数据库抖动时容器被平台反复重启；数据库不可用应该让实例暂时不接流量（就绪失败），而不是重启。

## 优雅停机

停机流程见[生命周期](#生命周期)。相关配置是 `http.shutdownTimeoutSeconds`（默认 30 秒）：等待处理中的请求完成的最长时间，超时后强制关闭连接。

部署在 k8s 上时：

```yaml
spec:
  terminationGracePeriodSeconds: 45          # 要大于 http.shutdownTimeoutSeconds + 模块 stop 的时间
  containers:
    - name: app
      livenessProbe:
        httpGet: { path: /health/live, port: 8080 }
      readinessProbe:
        httpGet: { path: /health/ready, port: 8080 }
        periodSeconds: 5
      lifecycle:
        preStop:
          sleep: { seconds: 5 }              # 等负载均衡摘除本实例后再开始停机（k8s 1.30+）
```

`preStop` 的作用：k8s 发送 SIGTERM 和从负载均衡里摘除实例是同时进行的，先等几秒再停机，可以避免摘除生效前的少量请求被拒绝。用 k8s 自带的 `sleep` 动作而不是执行 `sleep` 命令，原生镜像里没有 shell 和 `sleep` 也能用。完整的 Deployment 示例见 [container.md](container.md#kubernetes)。

## 测试

- **Service**：直接 new，传入内存实现的 Repository 和配置对象（`new GreetingConfig(5, "World")`），不需要启动 Vert.x，见 `GreetingServiceTest`
- **接口**：`TestApp.start(vertx)` 用随机端口启动完整应用，返回 `WebClient`，见 `GreetingControllerTest`
- **只测某几个模块**：`TestApp.start(vertx, new JsonObject(), new MainVerticle(ctx -> List.of(...), List.of(...)))`，第二个参数是模块工厂用到的配置段，见 `ModuleLifecycleTest`、`HealthTest`

## 总结

- 框架层在 event loop 上，业务代码在每个请求独立的虚拟线程上，写普通的同步 Java，可以直接阻塞
- 模块全局一份，Service 和 Repository 会被很多虚拟线程并行调用，必须线程安全
- 模块间依赖在 `AppModules` 里通过构造参数传递，只公开 Service，被依赖的放前面
- 构造函数做廉价的组装，`start()` 做初始化，`stop()` 释放资源；停机时先等请求处理完再停模块
- 业务配置写成模块自己的 `ConfigSection`，外部依赖写成 `healthChecks()`
