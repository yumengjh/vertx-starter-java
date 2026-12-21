# 配置说明

本文档说明项目的配置怎么组织、每个配置项的作用、不同环境怎么配置，以及怎么新增配置项。

## 概览

配置以 **yaml 文件为主**，环境相关的差异用 profile 文件覆盖，部署时再用环境变量、外部配置文件或命令行参数覆盖，不需要重新打包。

```text
conf/application.yaml            基础配置（打包进 jar）
  └─ conf/application-dev.yaml   profile 覆盖（打包进 jar）
      └─ ./config/application.yaml   部署时的外部配置文件
          └─ ./.env              本地开发用的环境变量文件
              └─ 环境变量
                  └─ -D 系统属性
                      └─ 部署 MainVerticle 时传入的 config（测试用）
```

越往下优先级越高，后者覆盖前者。合并后的配置会解析成强类型的 `AppConfig`，并在启动时校验，业务代码只依赖 `AppConfig`，不直接读原始 JSON。

核心规则：**`conf/application.yaml` 是配置项的唯一清单，里面声明的每个配置项在所有来源里都能设置，写法统一按配置路径推导**，不存在“yaml 里有、环境变量里没有”的情况：

| 来源 | 写法（以 `cors.allowedHeaders` 为例） |
| --- | --- |
| yaml 文件 | `cors: { allowedHeaders: [Content-Type, X-Token] }` |
| `.env` / 环境变量 | `CORS_ALLOWED_HEADERS=Content-Type,X-Token` |
| `-D` 系统属性 | `-Dcors.allowedHeaders=Content-Type,X-Token` |

启动时会打印每个配置项的最终取值和来源，见[查看生效的配置](#查看生效的配置)。

相关代码：

| 文件 | 作用 |
| --- | --- |
| `src/main/resources/conf/application.yaml` | 基础配置，每一项都有注释 |
| `src/main/resources/conf/application-{profile}.yaml` | 各 profile 的覆盖配置，只写和基础配置不同的项 |
| `.env.example` | 环境变量示例，复制为 `.env` 使用 |
| `core/config/ConfigLoader.java` | 按优先级合并各个配置来源，推导环境变量名，记录每个配置项的来源 |
| `core/config/AppConfig.java` | 框架配置（app / http / cors / logging / metrics / console）的强类型对象和校验规则 |
| `core/config/ConfigSection.java` | 模块配置段：每个模块定义自己的强类型配置，和框架配置一起读取、校验 |
| `core/config/ConfigReader.java` | 按路径读取配置并做类型转换和校验，模块读取自己的配置时也可以使用 |
| `core/config/ResolvedConfig.java` | 启动时一起读取框架配置和所有模块配置段，错误一次列出 |
| `ConfigConsistencyTest` | 检查 `AppConfig`、`.env.example`、本文档和 `application.yaml` 保持同步 |

## 配置来源与优先级

| 优先级 | 来源 | 是否必需 | 适用场景 |
| --- | --- | --- | --- |
| 1（最低） | `classpath:conf/application.yaml` | 必需 | 所有环境共用的默认值 |
| 2 | `classpath:conf/application-{profile}.yaml` | 可选 | 某个环境固定的差异，比如 prod 的实例数 |
| 3 | `./config/application.yaml` | 可选 | 部署时覆盖，放在**启动目录**下，适合配置较多的情况 |
| 4 | `./.env` | 可选 | 本地开发，放在启动目录下（用 `./gradlew run` 时就是项目根目录） |
| 5 | 环境变量 | 可选 | 容器、CI、服务器部署 |
| 6 | JVM 系统属性 `-D` | 可选 | 临时覆盖，比如 `java -Dhttp.port=9090 -jar ...` |
| 7（最高） | 部署 `MainVerticle` 时传入的 config | 可选 | 测试里指定随机端口等 |

几点说明：

- **环境变量名由配置路径推导**：按 `.` 分段，驼峰处加下划线，全部大写。`http.port` → `HTTP_PORT`，`http.apiPrefix` → `HTTP_API_PREFIX`，`cors.maxAgeSeconds` → `CORS_MAX_AGE_SECONDS`。`.env` 和真实环境变量用同一套名字
- **`-D` 直接使用配置路径**：`-Dhttp.port=9090` 等同于 yaml 里的 `http: { port: 9090 }`
- **只读取声明过的配置项**：`.env`、环境变量、`-D` 里只有和 `application.yaml` 中配置项对应的才会进入配置，`PATH`、`HOME`、`java.version` 这些无关的变量不会混进来
- **列表**在 yaml 里写成数组，在 `.env`、环境变量、`-D` 里写成逗号分隔的字符串
- **字符串自动转换类型**：`"8080"` 转成整数，`"true"` / `"false"` 转成布尔值
- 两个配置项推导出同一个环境变量名（比如 `http.apiPrefix` 和 `http.api.prefix`）时，启动直接报错
- yaml 文件里**不支持** `${ENV_VAR}` 这样的占位符，也不需要：每个配置项本来就能用环境变量覆盖

## Profile

profile 决定加载哪个 `conf/application-{profile}.yaml`，所以它是唯一**不写在 yaml 里**的配置项，但同样支持 `.env`、环境变量和 `-D`。按以下顺序取第一个有值的：

1. 部署 config 里的 `app.profile`（测试用）
2. 系统属性 `-Dapp.profile=prod`
3. 环境变量 `APP_PROFILE=prod`
4. `.env` 里的 `APP_PROFILE`
5. 默认 `dev`

内置两个 profile：

| profile | 文件 | 与基础配置的差异 |
| --- | --- | --- |
| `dev` | `application-dev.yaml` | `http.host` 为 `127.0.0.1`，只允许本机访问；跨域允许本机任意端口 |
| `prod` | `application-prod.yaml` | `http.instances` 为 0（按 CPU 核数）；日志输出 JSON；跨域默认只允许同源 |

新增 profile 只需要加一个 `conf/application-{名字}.yaml`，比如 `application-staging.yaml`，然后用 `APP_PROFILE=staging` 启动。profile 文件不存在时会直接跳过，不会报错，测试用的 `test` profile 就没有对应文件。

`./gradlew run -Papp.profile=prod` 会把 Gradle 属性转成 `-Dapp.profile=prod`。

## 配置项参考

| 配置项 | 类型 | 默认值 | 取值规则 | 环境变量 | 说明 |
| --- | --- | --- | --- | --- | --- |
| `app.name` | 字符串 | `vertx-starter-java` | 不能为空 | `APP_NAME` | 应用名，出现在启动信息和 `/health` 的返回里 |
| `app.profile` | 字符串 | `dev` | 不能为空 | `APP_PROFILE` | 当前 profile。由启动参数决定，不要写在 yaml 里 |
| `http.host` | 字符串 | `0.0.0.0`（dev 下是 `127.0.0.1`） | 不能为空 | `HTTP_HOST` | 监听地址。`0.0.0.0` 表示所有网卡，`127.0.0.1` 表示只允许本机访问 |
| `http.port` | 整数 | `8080` | 0 到 65535 | `HTTP_PORT` | 监听端口，`0` 表示随机端口 |
| `http.instances` | 整数 | `1`（prod 下是 `0`） | 0 到 256 | `HTTP_INSTANCES` | `HttpServerVerticle` 的实例数。每个实例占一个 event loop，通常设为 CPU 核数；`0` 表示自动按 CPU 核数，容器里按 CPU 限制计算（JVM 和原生二进制都是） |
| `http.apiPrefix` | 字符串 | `/api/v1` | 必须以 `/` 开头 | `HTTP_API_PREFIX` | 全局 API 前缀，构造时传 `super("/xxx", false)` 的控制器不加这个前缀 |
| `http.shutdownTimeoutSeconds` | 整数 | `30` | 0 到 600 | `HTTP_SHUTDOWN_TIMEOUT_SECONDS` | 停机时等待处理中的请求完成的最长时间（秒），超时后强制关闭连接。容器部署时要小于平台的强制终止时间（k8s 默认 30 秒的 `terminationGracePeriodSeconds`） |
| `http.idleTimeoutSeconds` | 整数 | `120` | 0 到 86400 | `HTTP_IDLE_TIMEOUT_SECONDS` | 连接空闲多久（秒，期间没有任何读写）后关闭，`0` 表示不关闭。防止空闲的 keep-alive 连接一直占着资源。在负载均衡后面时要**大于**它的空闲超时（AWS ALB 默认 60 秒），否则负载均衡可能复用一个刚被关闭的连接，返回 502。处理时间超过这个值、期间又没有读写的请求，连接也会被关闭 |
| `http.compression` | 布尔 | `false` | | `HTTP_COMPRESSION` | 是否压缩响应：客户端声明支持（`Accept-Encoding`）且响应超过 1KB 时用 gzip / deflate 压缩。压缩很耗 CPU，网关或 CDN 已经压缩时保持关闭 |
| `cors.enabled` | 布尔 | `true` | | `CORS_ENABLED` | 是否处理跨域请求，见[跨域](#跨域cors) |
| `cors.allowedOrigins` | 字符串列表 | `[]` | `scheme://host[:port]` 或单独一个 `*` | `CORS_ALLOWED_ORIGINS` | 允许跨域的来源，精确匹配 |
| `cors.allowedOriginPatterns` | 字符串列表 | `[]`（dev 下允许本机任意端口） | 合法的正则 | `CORS_ALLOWED_ORIGIN_PATTERNS` | 允许跨域的来源，正则整串匹配 |
| `cors.allowedMethods` | 字符串列表 | `GET, POST, PUT, PATCH, DELETE, OPTIONS` | 标准 HTTP 方法 | `CORS_ALLOWED_METHODS` | 允许的 HTTP 方法 |
| `cors.allowedHeaders` | 字符串列表 | `Content-Type, Authorization, X-Request-Id` | `*` 表示原样允许 | `CORS_ALLOWED_HEADERS` | 允许前端携带的请求头。前端带自定义请求头（如 `X-Tenant-Id`）时要加进来，否则预检会失败 |
| `cors.exposedHeaders` | 字符串列表 | `X-Request-Id, x-response-time` | | `CORS_EXPOSED_HEADERS` | 允许前端 JS 读取的响应头 |
| `cors.allowCredentials` | 布尔 | `false` | 来源为 `*` 时不能开启 | `CORS_ALLOW_CREDENTIALS` | 是否允许携带 Cookie、Authorization 等凭证 |
| `cors.maxAgeSeconds` | 整数 | `3600` | 0 到 86400 | `CORS_MAX_AGE_SECONDS` | 预检结果的缓存时间（秒） |
| `logging.level` | 字符串 | `INFO` | `TRACE` / `DEBUG` / `INFO` / `WARN` / `ERROR` / `OFF`，不区分大小写 | `LOGGING_LEVEL` | 应用日志级别（项目包下的日志）。加载配置后生效，配置加载过程本身的日志按 `INFO` 输出 |
| `logging.format` | 字符串 | `text`（prod 下是 `json`） | `text` / `json` | `LOGGING_FORMAT` | 日志格式。`json` 时每行一个 JSON（logback 自带的 JsonEncoder），traceId 在 `mdc` 里，访问日志的方法、路径、状态码、耗时在 `kvpList` 里，方便日志系统采集；同时关闭颜色和启动横幅 |
| `logging.accessLog` | 布尔 | `true` | | `LOGGING_ACCESS_LOG` | 是否记录访问日志（每个请求一条，logger 名为 `http.access`）。访问日志用单独的异步队列，队列满时丢弃而不是阻塞 event loop；网关已经记录访问日志时可以关闭，压测里每个请求能省约 3 到 4µs CPU |
| `metrics.enabled` | 布尔 | `true` | | `METRICS_ENABLED` | 是否启用 Prometheus 指标，见 [docs/performance.md](performance.md#监控指标) |
| `metrics.path` | 字符串 | `/metrics` | 以 `/` 开头，不能是 `/` | `METRICS_PATH` | 指标接口路径，不加 API 前缀。指标里有接口和运行状态信息，对外的网关不要转发这个路径 |
| `console.color` | 字符串 | `auto` | `auto` / `always` / `never` | `CONSOLE_COLOR` | 控制台颜色。`auto` 时输出到终端才开启，重定向到文件或管道时关闭，并遵守 [`NO_COLOR`](https://no-color.org)；`./gradlew run` 默认 `always` |
| `console.banner` | 布尔 | `true` | | `CONSOLE_BANNER` | 是否打印启动横幅 |

表格里的每一项都可以在 yaml、`.env`、环境变量、`-D` 里设置，没有例外。

### 模块配置

各业务模块自己的配置段（见[新增配置项](#新增配置项)），规则和上表完全一样：

| 配置项 | 类型 | 默认值 | 取值规则 | 环境变量 | 说明 |
| --- | --- | --- | --- | --- | --- |
| `greeting.maxTimes` | 整数 | `10` | 1 到 100 | `GREETING_MAX_TIMES` | 示例模块：一次最多重复几次问候 |
| `greeting.defaultName` | 字符串 | `Vert.x` | 不能为空 | `GREETING_DEFAULT_NAME` | 示例模块：hello 接口不传 name 时使用的名字 |

另外，`console.color` 为 `auto` 时会遵守标准的 `NO_COLOR` 环境变量（设置任意值即关闭颜色）。它不是本项目的配置项，是终端工具的通用约定。

## 跨域（CORS）

前端和后端不在同一个来源（协议、域名、端口有任何一个不同）时，浏览器会做跨域检查，后端需要返回对应的 CORS 响应头。

### 默认行为

| profile | 允许的来源 | 说明 |
| --- | --- | --- |
| `dev` | `http://localhost:任意端口`、`http://127.0.0.1:任意端口` | 本地前端开发服务器（Vite、webpack dev server 等）可以直接调用，不需要额外配置 |
| `prod` 和其他 | 无，只允许同源访问 | 前端部署在其他域名时，需要显式配置 |

就绪信息里的 `CORS` 一行显示当前生效的跨域策略。

### 生产环境配置

```bash
# 允许指定的前端域名
CORS_ALLOWED_ORIGINS=https://app.example.com,https://admin.example.com

# 允许某个域名下的所有子域名（正则，整串匹配）
CORS_ALLOWED_ORIGIN_PATTERNS='https://[a-z0-9-]+\.example\.com'

# 需要携带 Cookie 时（同时前端请求要设置 credentials: 'include'）
CORS_ALLOW_CREDENTIALS=true
```

也可以写在 `application-prod.yaml` 或外部的 `config/application.yaml` 里：

```yaml
cors:
  allowedOrigins:
    - https://app.example.com
    - https://admin.example.com
  allowCredentials: true
```

### 处理规则

- **没有 `Origin` 请求头**的请求（同源请求、curl、服务端调用）不受影响，正常处理
- **来源在白名单内**：预检请求（`OPTIONS`）直接返回 204；实际请求会带上 `Access-Control-Allow-Origin` 等响应头，**错误响应也会带上**，这样前端才能读到错误 JSON
- **来源不在白名单内**：返回 403，错误码 `CORS_REJECTED`，日志里会记录被拒绝的来源
- **没有配置任何来源，或 `enabled: false`**：不处理跨域，响应不带 CORS 头，浏览器只允许同源访问
- 默认允许前端读取 `X-Request-Id` 响应头，前端可以拿到 traceId 用于问题反馈

### 安全约束（启动时校验）

| 规则 | 原因 |
| --- | --- |
| 允许任意来源必须显式写 `*`，不配置来源不等于允许全部 | Vert.x 的 `CorsHandler` 不配置来源时会放行所有来源，模板在这种情况下不安装它 |
| `*` 不能和 `allowCredentials: true` 同时使用 | 否则任何网站都能带着用户的 Cookie 调用接口 |
| `*` 不能和其他来源混用 | 语义冲突 |
| 来源必须是 `scheme://host[:port]`，不能带路径或结尾斜杠 | 浏览器发送的 `Origin` 就是这个格式，写成 `https://a.com/` 会永远匹配不上 |
| 正则必须合法，并且整串匹配 | 避免 `http://localhost.evil.com` 这类伪装的来源匹配到 `localhost` |

正则里包含逗号（比如 `{1,3}`）时，不能通过环境变量配置，因为逗号会被当作分隔符，需要写在 yaml 里。

## 本地开发：.env

```bash
cp .env.example .env     # 按需修改
./gradlew run
```

- `.env` 已加入 `.gitignore`，不会提交。个人的本地配置（端口、profile 等）写在这里
- `.env.example` 会提交，列出所有支持的变量和说明。**新增环境变量时要同步更新它**
- 格式：每行一个 `KEY=VALUE`，支持 `#` 开头的注释行、`export` 前缀和成对的单引号或双引号；**不支持行尾注释和多行值**
- 只从启动目录读取 `.env`。测试在 `build/test-work` 目录下运行，不会读到项目根目录的 `.env`

## 生产部署

推荐用环境变量，容器和各种部署平台都支持。容器镜像的用法见 [container.md](container.md)：

```bash
APP_PROFILE=prod HTTP_PORT=8080 HTTP_INSTANCES=8 java -jar vertx-starter-java-fat.jar
```

配置项较多时，在启动目录下放一个外部配置文件，只写需要覆盖的项：

```text
/opt/app/
├── vertx-starter-java-fat.jar
└── config/
    └── application.yaml
```

```yaml
# /opt/app/config/application.yaml
http:
  port: 9000
  instances: 8
```

```bash
cd /opt/app && APP_PROFILE=prod java -jar vertx-starter-java-fat.jar
```

临时调整某一项时，用 `-D`：

```bash
java -Dapp.profile=prod -Dhttp.port=9000 -jar vertx-starter-java-fat.jar
```

prod profile 默认 `logging.format=json`，日志每行一个 JSON，便于日志系统采集；需要临时看文本日志时设置 `LOGGING_FORMAT=text`。

停机时（收到 SIGTERM）服务先把就绪检查切到 503，再等处理中的请求完成，最多等 `http.shutdownTimeoutSeconds` 秒，然后逆序停止模块。这个值要小于部署平台的强制终止时间，k8s 的配置示例见 [modules.md](modules.md#优雅停机)。

**密码、密钥等敏感配置不要写进会提交的 yaml 文件**。yaml 里可以留空或不写，部署时通过环境变量或外部配置文件提供。

## 启动校验

配置在启动时校验，不合法时直接启动失败，并一次性列出所有问题，不会静默回退到默认值：

```text
ERROR com.yumg.Application : Application failed to start. Invalid configuration:
  - http.port: must be an integer, got 'abc'
  - http.instances: must be between 0 and 256, got -1
```

环境变量和 `.env` 里的值都是字符串，会自动转换成需要的类型：`"8080"` 转成整数，`"true"` / `"false"` 转成布尔值。

## 查看生效的配置

启动时会打印每个配置项的最终取值和来源，按 `application.yaml` 里的顺序分组：

```text
Loaded 21 config items (5 overridden)

    app.name                    vertx-starter                             application.yaml
    app.profile                 dev                                       default

    http.host                   127.0.0.1                                 application-dev.yaml
    http.port                   18080                                     env HTTP_PORT
    http.instances              2                                         .env HTTP_INSTANCES
    http.apiPrefix              /api/v1                                   application.yaml
    http.shutdownTimeoutSeconds 30                                        application.yaml

    cors.enabled                true                                      application.yaml
    cors.allowedOrigins         []                                        application.yaml
    cors.allowedOriginPatterns  [http://(localhost|127\.0\.0\.1)(:\d+)?]  application-dev.yaml
    cors.allowedMethods         [GET, POST, PUT, PATCH, DELETE, OPTIONS]  application.yaml
    cors.allowedHeaders         [Content-Type, X-Tenant-Id]               .env CORS_ALLOWED_HEADERS
    cors.exposedHeaders         [X-Request-Id, x-response-time]           application.yaml
    cors.allowCredentials       false                                     application.yaml
    cors.maxAgeSeconds          3600                                      application.yaml

    logging.level               DEBUG                                     -D logging.level
    logging.format              text                                      application.yaml

    console.color               auto                                      application.yaml
    console.banner              true                                      application.yaml

    greeting.maxTimes           10                                        application.yaml
    greeting.defaultName        Vert.x                                    application.yaml
```

来源列的含义（开启颜色时按类型着色）：

| 显示 | 含义 | 颜色 |
| --- | --- | --- |
| `application.yaml` | 基础配置里的默认值，没有被覆盖 | 灰色 |
| `default` | 代码里的默认值（只有 `app.profile` 会出现） | 灰色 |
| `application-dev.yaml` | 当前 profile 的配置文件 | 蓝色 |
| `./config/application.yaml` | 外部配置文件 | 蓝色 |
| `.env HTTP_PORT` | 本地 `.env` 文件里的变量 | 绿色 |
| `env HTTP_PORT` | 真实环境变量 | 绿色 |
| `-D http.port` | JVM 系统属性 | 黄色 |
| `deploy config` | 部署 `MainVerticle` 时传入（测试用） | 黄色 |

名字以 `password`、`secret`、`token`、`apiKey`、`privateKey` 结尾的配置项（如 `db.password`、`oauth.clientSecret`），值显示为 `******`。列表无论来自 yaml 还是逗号分隔的环境变量，都统一显示成 `[a, b]`。

启动完成后，就绪信息里的 `Config` 一行按优先级列出参与合并的来源，比如 `application.yaml → application-dev.yaml → ./.env → env(HTTP_PORT)`。

某个配置没有按预期生效时，先看配置表里这一项的来源。

## 新增配置项

配置分两类，放的位置不同：

| 类型 | 例子 | 定义在 | 读取方式 |
| --- | --- | --- | --- |
| 框架配置 | `http.*`、`cors.*`、`logging.*` | `core/config/AppConfig.java` | `ctx.appConfig().http().port()` |
| 模块配置 | `greeting.*`、`database.*`、`order.*` | 模块自己的 `XxxConfig`（`ConfigSection`） | `ctx.config(XxxConfig.SECTION)` |

**业务相关的配置一律写成模块配置**，不要往 `AppConfig` 里加，这样 core 不会随着业务变大，删除一个模块时它的配置也跟着删干净。

以给订单模块加配置为例。

**第一步**：在 `conf/application.yaml` 里加一个以模块名为顶层 key 的配置段，写明默认值和注释：

```yaml
order:
  # 未支付订单多少分钟后自动取消（1-1440）。          ORDER_PAY_TIMEOUT_MINUTES
  payTimeoutMinutes: 30
  # 单笔订单最多几件商品。                            ORDER_MAX_ITEMS
  maxItems: 50
```

各环境不同的值写在对应的 `application-{profile}.yaml` 里。顶层 key 不能用框架保留的 `app`、`http`、`cors`、`logging`、`console`。

**第二步**：在模块目录里定义配置类（record），用 `ConfigReader` 读取并声明校验规则。路径写相对路径，不带 `order.` 前缀：

```java
// modules/order/OrderConfig.java
public record OrderConfig(int payTimeoutMinutes, int maxItems) {

    public static final ConfigSection<OrderConfig> SECTION = ConfigSection.of("order", reader -> new OrderConfig(
        reader.integer("payTimeoutMinutes", 30, 1, 1440),    // 路径、默认值、最小值、最大值
        reader.integer("maxItems", 50, 1, 1000)));
}
```

`ConfigReader` 提供 `string`、`integer`（可以指定范围）、`bool`、`stringList`、`oneOf`（枚举值）和 `check`（自定义规则）。错误不要自己抛，交给 reader 收集：启动时框架配置和所有模块配置的错误会**一次性**列出来。`ConfigSection` 按对象身份区分，每个配置段只创建一个实例，放在 `SECTION` 常量里。

**第三步**：在 `modules/AppModules.java` 的 `CONFIG_SECTIONS` 里登记，然后在模块里读取：

```java
// modules/AppModules.java
public static final List<ConfigSection<?>> CONFIG_SECTIONS = List.of(
    GreetingConfig.SECTION, OrderConfig.SECTION);

// modules/order/OrderModule.java
public OrderModule(ModuleContext ctx) {
    OrderConfig config = ctx.config(OrderConfig.SECTION);
    this.service = new OrderService(new InMemoryOrderRepository(), config);
}
```

**第四步**：在 `.env.example` 里加上对应的环境变量和说明，并在本文档的“模块配置”表格里加一行（配置路径和环境变量名都要写）。

环境变量名不用登记，按规则自动推导：`order.payTimeoutMinutes` → `ORDER_PAY_TIMEOUT_MINUTES`。加完之后 `.env`、环境变量、`-D` 立即都能用，启动时的配置表里也会显示。

**第五步**：运行测试。`ConfigConsistencyTest` 会检查：

- `AppConfig` 和所有登记的模块配置读取的每个配置项，都在 `application.yaml` 里声明了
- 每个配置项对应的环境变量都写进了 `.env.example`
- 每个配置项的路径和环境变量名都写进了本文档

漏了任何一处，测试会失败并指出缺了什么。

框架配置的步骤相同，只是第二步改为在 `AppConfig.read` 里读取（并给 `AppConfig` 的 record 加字段），第三步不需要登记。

## 在测试中覆盖配置

集成测试通过 `TestApp.start(vertx, extraConfig)` 启动应用。默认使用随机端口和 `test` profile，第二个参数可以覆盖任意配置：

```java
WebClient client = TestApp.start(vertx,
    new JsonObject().put("http", new JsonObject().put("apiPrefix", "/api/v2")));
```

单独测试配置加载时，可以直接调用 `ConfigLoader.load(vertx, overrides, env, dotenvFile)`，传入假的环境变量和临时的 `.env` 文件，参考 `ConfigLoaderTest`。测试模块配置时用 `ResolvedConfig.resolve(json, List.of(XxxConfig.SECTION))`，参考 `ResolvedConfigTest`；Service 的单元测试直接构造配置对象即可，如 `new GreetingConfig(5, "World")`。

测试在 `build/test-work` 目录下运行，不会受到本地 `.env` 和 `./config/application.yaml` 的影响。但真实的环境变量仍然会生效：如果在 shell 里设置了 `HTTP_API_PREFIX` 这类变量，跑测试前需要先 `unset`。

## 注意事项

- **配置表会打印所有配置项的值**，敏感配置的名字要以 `password`、`secret`、`token` 等关键词结尾，才会被隐藏
- **正则里包含逗号**（比如 `{1,3}`）的列表项，不能通过环境变量或 `-D` 设置，因为逗号会被当作分隔符，需要写在 yaml 里
- **配置只在启动时加载一次**，修改后需要重启。没有开启热更新
- **`.env` 只用于本地开发**，生产环境用真实环境变量或外部配置文件
- **所有 `HttpServerVerticle` 实例共享同一份配置**，配置在部署前就已经加载和校验完成

## 总结

- `application.yaml` 是配置项的唯一清单，每个配置项在 yaml、`.env`、环境变量、`-D` 里都能设置，环境变量名按规则自动推导
- 默认值写在 yaml 里，环境差异写在 profile 文件里，部署时用环境变量、外部 yaml 或 `-D` 覆盖，优先级依次升高
- 启动时打印每个配置项的取值和来源，配置不合法直接启动失败
- 业务配置写成模块自己的 `ConfigSection`，不往 `AppConfig` 里加；框架配置和模块配置在启动时一起校验
- 新增配置项：yaml 声明、配置类读取（模块配置还要在 `AppModules.CONFIG_SECTIONS` 登记）、`.env.example` 和本文档补上说明，`ConfigConsistencyTest` 保证不会漏
