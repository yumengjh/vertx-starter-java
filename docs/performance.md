# 性能与监控

## 概览

模板的性能基础来自 Vert.x 5 + Netty 的非阻塞模型，分两层：

- **框架层在 event loop 上**（多 Reactor）：每个 HTTP 实例占一个 event loop，网络 I/O、路由匹配、traceId、访问日志、指标、写响应都在这里完成，不切换线程
- **业务代码在虚拟线程上**：每个请求的中间件和 handler 交给一个独立的 JDK 虚拟线程执行，返回值在虚拟线程上序列化，再切回 event loop 写出

代价是每个请求多两次线程切换，实测每个请求多 2 到 4µs 用户态 CPU、5 到 9µs 内核态 CPU（见下文和 Kotlin 版的对比），延迟和最大吞吐基本不受影响。在这台测试机上，它和最简单的 Go `net/http` 服务一样，都能压满本机网络的上限（约 3 万 req/s）。

在这个基础上，模板还做了下面几件事：

| 优化 | 做法 | 位置 |
| --- | --- | --- |
| JSON 直接读写 | 响应由 Jackson 直接写进 Buffer，请求体直接解析成 record，不经过 JsonObject / Map 中转，也不先生成 String | `core/http/ApiResponse.java`、`Requests.java` |
| 序列化不占 event loop | 返回值在请求自己的虚拟线程上序列化，event loop 只负责写出 | `core/http/RouteDispatcher.java` |
| 访问日志不阻塞 | 访问日志单独一个异步队列，满了丢弃，日志输出跟不上时 event loop 不会停下来等；可以用 `logging.accessLog=false` 关闭 | `logback.xml`、`core/logging/LoggingSetup.java` |
| 原生传输 | Linux 上用 epoll，加载失败时自动退回 NIO；macOS 用 NIO（见下文） | `Application.java` |
| 连接管理 | 空闲连接超时（`http.idleTimeoutSeconds`），可选的响应压缩（`http.compression`） | `core/http/HttpServerVerticle.java` |
| 指标开销低 | 请求指标的 Timer 按 (method, route, status) 缓存，标签用路由模板，时间序列数量固定 | `core/metrics/AppMetrics.java` |
| 细节 | traceId 用 `HexFormat` 生成，`Content-Type` 响应头预先编码，业务异常不填充堆栈 | `core/http/TraceId.java`、`ApiResponse.java`、`ApiException.java` |

## 测试结果

### 环境与方法

| 项目 | 取值 |
| --- | --- |
| 机器 | MacBook Air M5（4 性能核 + 6 能效核），16GB，macOS 26 |
| 运行时 | GraalVM 25.0.4（JDK 25），`-Xms1g -Xmx1g`；原生二进制用同一个 GraalVM 编译 |
| 应用 | prod profile（JSON 日志、访问日志开启），`http.instances=4`，日志写到文件 |
| 压测 | oha 1.17，128 个连接、4 个线程，和应用在同一台机器上 |
| 方式 | 每个场景先满负荷预热 5 秒，再以**固定 20000 req/s** 压 15 秒，统计应用进程的 CPU 时间和 GC 次数 |

**这台机器上最大吞吐测不出应用的差别**：本机回环网络加压测工具的上限在 3 万 req/s 左右，同样的方法压一个最简单的 Go `net/http` 服务也只有 2.6 万到 3.5 万（oha 和 wrk 都试过）。所以主要比较固定速率下**每个请求消耗的 CPU**，这个指标不受压测端限制，两次测量的偏差在 1µs 左右。内核态 CPU（`sys/req`）大部分是 macOS 回环网络的系统调用，Go 服务每个请求也要约 70µs。

### 和 Kotlin 版的对比

[Kotlin 版](https://github.com/yumengjh/vertx-starter)的 handler 是直接跑在 event loop 上的协程，不切换线程，正好用来衡量虚拟线程的开销。两个版本功能和接口一致，用同一个 JDK 25、同一个脚本，前后脚压测：

| 场景 | Kotlin user/req | Java user/req | Kotlin sys/req | Java sys/req | Kotlin 最大 req/s | Java 最大 req/s |
| --- | --- | --- | --- | --- | --- | --- |
| `live` | 13.1µs | 16.0µs | 49.2µs | 58.9µs | 34109 | 31809 |
| `hello` | 12.1µs | 16.4µs | 50.6µs | 59.6µs | 33123 | 31510 |
| `get` | 14.1µs | 17.8µs | 52.9µs | 60.2µs | 32570 | 31244 |
| `list`（20 条） | 21.4µs | 25.2µs | 51.3µs | 58.4µs | 31586 | 30643 |
| `create` | 19.4µs | 23.5µs | 50.7µs | 60.2µs | 31353 | 30294 |

关闭访问日志后，剩下的基本就是框架本身和业务代码：

| 场景 | Kotlin user/req | Java user/req | Kotlin sys/req | Java sys/req |
| --- | --- | --- | --- | --- |
| `live` | 10.6µs | 12.2µs | 50.5µs | 56.0µs |
| `hello` | 9.9µs | 13.2µs | 55.3µs | 62.3µs |
| `get` | 10.4µs | 13.4µs | 49.2µs | 53.9µs |
| `list`（20 条） | 19.8µs | 22.9µs | 53.1µs | 58.2µs |
| `create` | 16.6µs | 19.6µs | 50.4µs | 56.4µs |

- **虚拟线程的开销**：每个请求多 2 到 4µs 用户态 CPU（创建虚拟线程、调度、切回 event loop），多 5 到 9µs 内核态 CPU（唤醒载体线程和 event loop 的系统调用）
- **延迟**：固定速率下 p50 都在 0.8 到 0.9ms，p99 都在 2 到 4ms，没有可测出的差别
- **最大吞吐**：Java 版低 3% 到 7%，但两者都贴着本机网络的上限，这个差距主要反映的是 CPU 余量
- **放在实际业务里**：一次数据库查询通常要几百微秒到几毫秒，这几微秒会被大幅稀释；换来的是业务代码可以直接阻塞，不会卡住 event loop
- **访问日志**每个请求约 3 到 4µs，是框架开销里最大的一项；**指标**不到 1µs

### 日志输出跟不上时

访问日志用单独的异步队列，满了就丢，这是从 Kotlin 版沿用的设计。Kotlin 版的实测：把应用的输出接到一个限速约 2MB/s 的管道上（模拟慢速的日志采集，比如被限流的容器日志驱动），访问日志的产生速度超过了输出速度：

| | 实际吞吐（目标 20000 req/s） | p50 | p99 |
| --- | --- | --- | --- |
| 所有日志共用一个"满了就等"的队列 | **4366 req/s** | 3.52ms | **1510ms** |
| 访问日志单独一个队列，满了丢弃 | 19994 req/s | 0.74ms | 2.56ms |

共用队列时，队列一满写日志的线程就停下来等，吞吐被拖到日志输出速度，延迟上升到秒级。访问日志单独一个队列、满了就丢之后，请求处理不受影响；应用日志仍然走不丢日志的队列。

### 原生传输

macOS 上 kqueue 和 NIO 在压测里没有可测出的差别（用户态和内核态都在误差范围内），加载 kqueue 原生库却让启动慢了 0.2 到 0.8 秒（Netty 把原生库解压到临时目录，macOS 每次都要做安全扫描）。所以只在 Linux 上启用 epoll，macOS 用 NIO。epoll 在 Linux 上的收益来自更少的系统调用和更少的垃圾对象，需要在 Linux 上压测确认幅度。

### JVM 和原生二进制

| | fat jar（JVM） | 原生二进制 |
| --- | --- | --- |
| 启动到就绪 | 约 0.31 秒 | 约 0.02 秒（首次运行 0.1 秒左右） |
| 空闲内存（RSS） | 约 228MB | 约 47MB |
| 压测后内存（RSS） | 约 990MB（固定 1GB 堆） | 约 164MB |
| 产物大小 | 15MB（fat jar，需要 JRE） | 75MB |
| 每个请求的用户态 CPU（`hello` / `list`） | 16.4µs / 25.2µs | 24.1µs / 38.8µs |
| 固定速率下的 p99（`hello`） | 约 1.9ms | 约 4.1ms |

原生二进制没有 JIT，同样的请求多花约 1.5 倍 CPU，但内存只有 JVM 的五分之一左右，启动几乎是瞬间。

## 监控指标

`GET /metrics`（`metrics.path` 可改）输出 Prometheus 文本格式，所有指标都带 `application` 标签。

| 指标 | 类型 | 标签 | 说明 |
| --- | --- | --- | --- |
| `http_server_requests_seconds` | 直方图 | `method`、`route`、`status` | 每个接口的请求数（`_count`）、总耗时（`_sum`）、最大耗时（`_max`）和耗时分布（`_bucket`，5ms 到 10s） |
| `vertx_eventloop_delay_seconds` | 直方图 | `loop` | event loop 的调度延迟：每 100ms 安排一个定时任务，记录它比预定时间晚了多久 |
| `jvm_memory_*`、`jvm_gc_*`、`jvm_threads_*`、`jvm_classes_*` | | | JVM 内存、GC 停顿、线程、类加载 |
| `process_cpu_usage`、`system_cpu_usage`、`process_uptime_seconds` | | | 进程和系统 CPU、运行时长 |

`route` 是**路由模板**（如 `/api/v1/greetings/:id`），不是实际路径，所以不管有多少个 id，每个接口只有一组时间序列。没有匹配到控制器路由的请求（404、跨域预检）记为 `UNMATCHED`。

### 常用查询

```promql
# 每个接口的 QPS
sum by (route) (rate(http_server_requests_seconds_count[1m]))

# 每个接口的 p99 耗时
histogram_quantile(0.99, sum by (route, le) (rate(http_server_requests_seconds_bucket[5m])))

# 5xx 比例
sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m])) / sum(rate(http_server_requests_seconds_count[5m]))

# event loop 调度延迟的 p99（按 event loop）
histogram_quantile(0.99, sum by (loop, le) (rate(vertx_eventloop_delay_seconds_bucket[5m])))
```

### 告警建议

| 告警 | 条件（示例） | 含义 |
| --- | --- | --- |
| event loop 被阻塞 | `vertx_eventloop_delay_seconds_max > 0.1` 持续 1 分钟 | 有代码在 event loop 上做了阻塞操作（同步 I/O、大计算、锁），或者 CPU 不够。**所有请求**的延迟都会受影响，是 Vert.x 应用最重要的指标 |
| 接口变慢 | 某个 `route` 的 p99 超过预期 | 定位到具体接口 |
| 错误率 | 5xx 比例超过 1% | |
| GC 压力 | `rate(jvm_gc_pause_seconds_sum[5m]) > 0.05` | 5% 以上的时间在 GC，考虑加内存或减少分配 |

### 安全

指标里有接口列表和运行状态。对外的网关或 Ingress **不要转发** `/metrics`，只让 Prometheus 从集群内部抓取；或者改一个不容易猜到的 `metrics.path`。不需要时用 `metrics.enabled=false` 关闭，接口也会一起去掉。

### 业务指标

`AppMetrics.registry` 是标准的 Micrometer `MeterRegistry`，业务代码可以注册自己的指标：

```kotlin
val orders = Counter.builder("orders.created").tag("channel", "web").register(metrics.registry)
orders.increment()
```

## 调优建议

- **阻塞调用放心写在业务代码里**：handler、中间件、Service 都运行在虚拟线程上，JDBC、阻塞的 HTTP 客户端可以直接用，Vert.x 的异步客户端用 `future.await()`。要注意的是框架层：全局 handler（`HttpServerVerticle` 里挂的那些）运行在 event loop 上，不能阻塞。`vertx_eventloop_delay_seconds` 会直接反映出问题，Vert.x 也会在日志里打印 `Thread blocked` 警告
- **连接池大小**：虚拟线程很便宜，同时在处理的请求可以有几千个，真正的并发上限变成了数据库连接池。池子要按数据库能承受的连接数设置，池满时请求会在获取连接处排队
- **`synchronized` 和 `ThreadLocal`**：JDK 25 上虚拟线程在 `synchronized` 里阻塞不再钉住载体线程，可以正常使用；`ThreadLocal` 跟着虚拟线程走，请求结束就释放，不要用它做跨请求的缓存
- **实例数**：`http.instances` 设为 CPU 核数（prod 默认 `0`）。容器里按 CPU 限制计算，限制是 2 核就是 2 个实例
- **访问日志**：网关、Ingress 或服务网格已经记录访问日志时，用 `logging.accessLog=false` 关闭，每个请求省约 4µs CPU，日志量也会大幅下降
- **响应压缩**：一般交给网关或 CDN；直接对外、响应又大（列表、报表）时再开 `http.compression`
- **空闲超时**：`http.idleTimeoutSeconds` 要大于前面负载均衡的空闲超时（AWS ALB 默认 60 秒），否则会偶发 502
- **JVM 参数**：容器镜像已经按内存限制设置堆大小（`-XX:MaxRAMPercentage=75`）。延迟敏感的服务可以试 `-XX:+UseZGC -XX:+ZGenerational`，用压测对比 p99
- **原生二进制**：启动快、内存小，适合扩缩容频繁的场景；长时间运行的高负载服务，JVM 的 JIT 通常吞吐更高，按压测结果选

## 自己压测

```bash
brew install oha jq                       # 或 cargo install oha
mise x java@graal25-local -- ./gradlew shadowJar
./scripts/bench.sh                        # 压 fat jar
./scripts/bench.sh build/native/nativeCompile/vertx-starter-java   # 压原生二进制
MAX=1 ./scripts/bench.sh                  # 额外压一轮满负荷，输出最大 req/s
SCENARIOS="hello list" RATE=10000 DURATION=30s ./scripts/bench.sh
LOGGING_ACCESS_LOG=false ./scripts/bench.sh   # 环境变量会传给应用，可以对比不同配置
```

脚本以 prod profile 启动应用（JSON 日志写到 `build/bench/app.log`），准备 100 条数据，然后依次压这几个场景：

| 场景 | 请求 | 覆盖的路径 |
| --- | --- | --- |
| `live` | `GET /health/live` | 框架本身的开销：路由、全局 handler、统一响应 |
| `hello` | `GET /api/v1/greetings/hello?name=bench` | 查询参数 + 小对象序列化 |
| `get` | `GET /api/v1/greetings/:id` | 路径参数 + 查询 |
| `list` | `GET /api/v1/greetings?page=2&size=20` | 分页 + 20 条记录的序列化 |
| `create` | `POST /api/v1/greetings` | 请求体解析 + 字段校验 + 写入 + 业务日志 |

每个场景先满负荷预热（让 JIT 编译完），再以**固定速率**压一段时间，输出：

| 列 | 含义 |
| --- | --- |
| `user/req` | 每个请求的用户态 CPU 时间：业务代码、JSON、日志、GC、JIT 都在这里，**优化前后对比主要看这一列** |
| `sys/req` | 每个请求的内核态 CPU 时间，主要是网络读写的系统调用，受操作系统和传输方式影响 |
| `gc` | 这段时间里的 young GC 次数，反映内存分配量（jar 默认固定 1GB 堆，结果才能横向比较） |
| `p50` / `p99` / `p99.9` | 固定速率下的延迟分位 |
| `max req/s` | `MAX=1` 时满负荷压出来的最大吞吐 |

每个场景的完整结果追加到 `build/bench/results.jsonl`（每行一个 JSON），`LABEL` 环境变量给这一轮结果命名，方便对比。

**为什么不直接比 req/s**：压测工具和应用在同一台机器上时，最大吞吐往往先受限于压测工具和本机回环网络，而不是应用本身（见上面的测试结果）。固定速率下比较每个请求消耗的 CPU，不受这些限制，几 µs 的差别也能稳定地测出来。要测真正的最大吞吐，把压测工具放到另一台机器上，用 `wrk` 或 `oha` 直接压。
