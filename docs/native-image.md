# 原生二进制（GraalVM native-image）

项目支持两种产物，走的是同一份源代码：

```text
Java 源代码 ──javac──▶ JVM 字节码 ──┬─ shadowJar ────▶ fat jar（java -jar 运行）
                                    └─ native-image ─▶ 原生二进制（直接运行，不需要 JVM）
```

## 对比

Mac（Apple Silicon）上的实测数据：

| | fat jar | 原生二进制 |
| --- | --- | --- |
| 启动到就绪 | 约 0.31 秒 | 约 0.02 秒 |
| 内存占用（空闲） | 约 228MB | 约 47MB |
| 产物大小 | 15MB（另需 JRE） | 75MB，不需要 JRE |
| 构建耗时 | 几秒 | 约 1 分 20 秒，峰值内存约 3.1GB |
| 跨平台 | 一个 jar 到处运行 | 每个平台单独编译，不能交叉编译 |
| 峰值吞吐 | 高，JIT 会持续优化 | 略低，同样的请求多花约 1.5 倍 CPU（见 [performance.md](performance.md#jvm-和原生二进制)），可以用 PGO 弥补 |
| 适合 | 常规部署、长时间运行的服务 | 容器、Serverless、命令行工具，对启动速度和内存敏感的场景 |

日常开发和测试照常用 JVM，原生二进制只在发布时构建。

## 本地构建

需要 GraalVM 25（Oracle GraalVM 或 GraalVM Community 都可以）运行 Gradle。GraalVM 25 本身就是 JDK 25，编译 Java 的 toolchain 直接用它，日常开发也可以一直用它。

```bash
# Mac 上用 mise 切到 GraalVM
mise x java@graal25-local -- ./gradlew nativeCompile

# 或者设置 JAVA_HOME 指向 GraalVM
JAVA_HOME=/path/to/graalvm-25 ./gradlew nativeCompile
```

产物在 `build/native/nativeCompile/vertx-starter-java`（Windows 是 `.exe`）。运行方式和 fat jar 一样，配置项照常用环境变量、`.env`、`-D` 设置：

```bash
APP_PROFILE=prod HTTP_PORT=8080 ./build/native/nativeCompile/vertx-starter-java
./build/native/nativeCompile/vertx-starter-java -Dhttp.port=9090
```

macOS 上第一次运行新编译出来的二进制时，系统会做安全扫描，启动会慢几秒，之后正常。

编译完用冒烟测试脚本检查所有关键接口（健康检查、增删查、分页、字段校验、请求体错误、404、跨域），重点是 JSON 序列化和反序列化在原生二进制里是否正常：

```bash
HTTP_PORT=18080 ./build/native/nativeCompile/vertx-starter-java &
scripts/smoke-test.sh http://127.0.0.1:18080
kill %1
```

## 反射元数据

native-image 在编译时做静态分析，只保留能确定会用到的代码。运行时通过反射、动态代理、`ServiceLoader`、`getResource` 访问的东西，需要事先在元数据里声明，否则运行时会报找不到类、找不到资源。

项目的元数据来自三处：

| 来源 | 位置 | 内容 |
| --- | --- | --- |
| 依赖自带 | 依赖 jar 内的 `META-INF/native-image` | Netty、Vert.x 等自带的配置 |
| 官方元数据仓库 | 构建时自动下载 | 常见第三方库的配置，`metadataRepository` 开启 |
| 项目自己的 | `src/main/resources/META-INF/native-image/com.yumg/` | 见下表 |

| 目录 | 维护方式 | 内容 |
| --- | --- | --- |
| `generated/` | **用 tracing agent 生成，不要手改** | 跑测试时记录到的反射和资源访问：Jackson 序列化和反序列化的 record DTO、logback 配置解析、vertx-config 的 SPI 等 |
| `manual/` | 手写 | agent 记录不全的规则，比如 `conf/*.yaml` 整体打包，新增 profile 文件不用重新生成 |

### 什么时候需要重新生成

- 新增了会被 JSON 序列化或反序列化的 record 或类（请求体、响应 DTO，包括 `Page<T>` 里的元素类型、健康检查报告这类框架返回的结构）
- 新增了依赖，尤其是用反射、SPI 的库（数据库驱动、ORM、模板引擎等）
- 改了 `logback.xml` 里引用的类
- 原生二进制运行时报 `ClassNotFoundException`、`MissingReflectionRegistrationError`、`NoSuchMethodException`、资源找不到，或者 JSON 字段丢失

### 怎么重新生成

```bash
# 1. 用 tracing agent 跑一遍测试，记录运行时的反射和资源访问
mise x java@graal25-local -- ./gradlew -Pagent test

# 2. 合并到 src/main/resources/META-INF/native-image/com.yumg/generated/
mise x java@graal25-local -- ./gradlew metadataCopy

# 3. 重新编译并验证
mise x java@graal25-local -- ./gradlew nativeCompile
```

agent 只能记录**测试实际执行到**的代码路径，所以新增的接口要有集成测试覆盖，包括请求体解析和返回 DTO 的路径。测试框架自身的记录由 `src/native-agent/access-filter.json` 过滤掉；测试类本身的少量记录会留在文件里，它们不在最终的二进制里，native-image 会跳过，不影响结果。

想从零重新生成时，先删除 `generated/` 目录再执行上面的步骤；不删除时新记录会合并进已有的文件。

## 构建参数

在 `build.gradle.kts` 的 `graalvmNative` 里配置：

| 参数 | 作用 |
| --- | --- |
| `--no-fallback` | 构建失败时直接报错，不生成依赖 JVM 的 fallback 产物 |
| `-H:+ReportExceptionStackTraces` | 构建出错时打印完整堆栈 |
| `-H:+UnlockExperimentalVMOptions` `-H:+SharedArenaSupport` | Netty 4.2 在 JDK 22+ 上用 FFM 的 `Arena.ofShared` 释放直接内存，不开启时停机会报 `UnsupportedFeatureError` |
| `--enable-native-access=ALL-UNNAMED` | Linux 上 Netty 加载 epoll 原生库要调用 `System.loadLibrary`，不声明时启动会打印受限方法警告 |

Netty 的 epoll jar 自带 native-image 配置（JNI 和原生库资源），Linux 上的原生二进制同样使用 epoll。JVM 的 GC 通知在原生二进制里不可用，所以没有 `jvm_gc_*` 指标，其他指标和 JVM 一致。

收到 SIGTERM / SIGINT 时执行 shutdown hook 在 GraalVM 25 里默认开启，优雅停机和 JVM 下一致。

## CI

GitHub Actions 的 `CI` 工作流**只能手动触发**：仓库页面 → Actions → CI → Run workflow，或者：

```bash
gh workflow run ci.yml              # 只跑测试和 fat jar
gh workflow run ci.yml -f native=true   # 同时编译各平台的原生二进制
```

| Job | 运行条件 | 内容 | 产物（Artifacts） |
| --- | --- | --- | --- |
| Test & fat jar | 每次 | 测试、打 fat jar，启动 fat jar 跑冒烟测试 | `vertx-starter-java-fat-jar` |
| Native | 勾选 `native` | 在 Linux x64、Linux arm64、macOS arm64、Windows x64 上分别编译，非 Windows 平台启动二进制跑冒烟测试 | `vertx-starter-java-{平台}` |

两个 Job 用的是同一个 `scripts/smoke-test.sh`，新增接口时在脚本里补一条检查，fat jar 和原生二进制会同时覆盖到。

产物在工作流运行页面底部下载，默认保留 90 天。

## 注意事项

- **不能交叉编译**：在 Mac 上只能编译出 Mac 的二进制。Linux 服务器或容器用的二进制，在 CI 里编译，或者用 `Dockerfile.native` 在容器里编译，见 [container.md](container.md)
- **构建很耗资源**：峰值内存要几个 GB（实测值见上面的对比表），内存不足时构建会非常慢或失败
- **编译期确定的东西不能在运行时改**：类路径在编译时固定，不支持运行时加载新的 jar；`conf/*.yaml` 打包进二进制，修改后需要重新编译，或者改用外部的 `./config/application.yaml` 和环境变量
- **测试仍然在 JVM 上跑**，原生二进制的行为由冒烟测试保证。改动较大时，本地编译一次并跑 `scripts/smoke-test.sh`
- **record 的反序列化依赖反射元数据**：Jackson 通过反射读取 record 的组件、规范构造器和 `@Required` 注解，新 DTO 如果没有被测试覆盖，原生二进制里反序列化会失败
