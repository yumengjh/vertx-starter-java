package com.yumg.core.config;

import io.vertx.core.json.JsonObject;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.SequencedSet;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 框架层的强类型配置（app / http / cors / logging / metrics / console）。
 * 业务模块的配置不要加在这里，而是由模块自己定义 {@link ConfigSection}，见 docs/modules.md。
 * 每一项的说明见 docs/configuration.md。
 */
public record AppConfig(
        String name,
        String profile,
        Http http,
        Cors cors,
        Logging logging,
        Metrics metrics,
        Console console) {

    /**
     * @param host                   监听地址
     * @param port                   监听端口，0 表示随机端口
     * @param instances              HttpServerVerticle 实例数。配置为 0 时已经换算成 CPU 核数，这里总是 ≥ 1
     * @param apiPrefix              全局 API 前缀，类似 NestJS 的 setGlobalPrefix
     * @param shutdownTimeoutSeconds 停机时等待处理中的请求完成的最长时间（秒）
     * @param idleTimeoutSeconds     连接空闲多久（秒，没有任何读写）后关闭，0 表示不关闭
     * @param compression            是否对响应做 gzip / deflate 压缩（客户端声明支持时）
     */
    public record Http(
            String host,
            int port,
            int instances,
            String apiPrefix,
            int shutdownTimeoutSeconds,
            int idleTimeoutSeconds,
            boolean compression) {
    }

    /**
     * 跨域（CORS）配置，详见 docs/configuration.md 的“跨域”一节。
     *
     * @param allowedOrigins        允许的来源，精确匹配；{@code *} 表示任意来源
     * @param allowedOriginPatterns 允许的来源，正则整串匹配
     * @param allowedHeaders        允许的请求头；{@code *} 表示原样允许预检请求里声明的请求头
     * @param exposedHeaders        允许前端 JS 读取的响应头
     */
    public record Cors(
            boolean enabled,
            List<String> allowedOrigins,
            List<String> allowedOriginPatterns,
            List<String> allowedMethods,
            List<String> allowedHeaders,
            List<String> exposedHeaders,
            boolean allowCredentials,
            int maxAgeSeconds) {

        public Cors {
            allowedOrigins = List.copyOf(allowedOrigins);
            allowedOriginPatterns = List.copyOf(allowedOriginPatterns);
            allowedMethods = List.copyOf(allowedMethods);
            allowedHeaders = List.copyOf(allowedHeaders);
            exposedHeaders = List.copyOf(exposedHeaders);
        }

        public boolean allowAnyOrigin() {
            return allowedOrigins.contains("*");
        }

        /** 是否实际处理跨域请求：启用且至少配置了一个来源，否则只允许同源访问。 */
        public boolean active() {
            return enabled && (!allowedOrigins.isEmpty() || !allowedOriginPatterns.isEmpty());
        }
    }

    /**
     * @param level     应用日志级别（com.yumg 包）：TRACE / DEBUG / INFO / WARN / ERROR / OFF
     * @param format    日志格式：text（人看）/ json（日志系统采集）
     * @param accessLog 是否记录访问日志（每个请求一条）
     */
    public record Logging(String level, String format, boolean accessLog) {

        public boolean json() {
            return format.equals("json");
        }
    }

    /**
     * Prometheus 指标。
     *
     * @param path 指标接口的路径，不加 API 前缀
     */
    public record Metrics(boolean enabled, String path) {
    }

    /**
     * @param color  控制台颜色：auto（自动检测终端）/ always / never
     * @param banner 是否打印启动横幅
     */
    public record Console(String color, boolean banner) {
    }

    // 下面几个集合会出现在错误消息里，用有序集合保证消息里的顺序固定。
    private static final SequencedSet<String> LOG_LEVELS = orderedSet("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF");
    private static final SequencedSet<String> LOG_FORMATS = orderedSet("text", "json");
    private static final SequencedSet<String> COLOR_MODES = orderedSet("auto", "always", "never");
    private static final SequencedSet<String> HTTP_METHODS =
            orderedSet("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    private static final Pattern ORIGIN = Pattern.compile("^https?://[^/\\s:?#]+(:\\d{1,5})?$");
    private static final int MAX_INSTANCES = 256;

    /** 解析并校验配置，不合法时抛出 {@link ConfigException}。启动时用的是 {@link ResolvedConfig#resolve}，会同时读取模块配置。 */
    public static AppConfig from(JsonObject json) {
        ConfigReader reader = new ConfigReader(json);
        AppConfig config = read(reader);
        reader.throwIfInvalid();
        return config;
    }

    /**
     * 读取框架配置，错误收集到 {@code reader} 里，不抛异常。
     * 新增框架配置项时：先写进 conf/application.yaml（带默认值和注释），再在这里读取。
     * ConfigConsistencyTest 会检查这里读取的每个路径都在 application.yaml 里。
     */
    static AppConfig read(ConfigReader reader) {
        AppConfig config = new AppConfig(
                reader.string("app.name", "vertx-starter-java"),
                reader.string("app.profile", "dev"),
                readHttp(reader),
                readCors(reader),
                readLogging(reader),
                readMetrics(reader),
                readConsole(reader));
        validate(config, reader);
        return config;
    }

    private static Http readHttp(ConfigReader reader) {
        return new Http(
                reader.string("http.host", "0.0.0.0"),
                reader.integer("http.port", 8080, 0, 65535),
                instances(reader.integer("http.instances", 1, 0, MAX_INSTANCES)),
                reader.string("http.apiPrefix", "/api/v1"),
                reader.integer("http.shutdownTimeoutSeconds", 30, 0, 600),
                reader.integer("http.idleTimeoutSeconds", 120, 0, 86400),
                reader.bool("http.compression", false));
    }

    /** 0 表示按 CPU 核数：JVM 和原生二进制在容器里都按 CPU 限制计算，不是宿主机的核数。 */
    private static int instances(int configured) {
        if (configured != 0) {
            return configured;
        }
        return Math.clamp(Runtime.getRuntime().availableProcessors(), 1, MAX_INSTANCES);
    }

    private static Cors readCors(ConfigReader reader) {
        return new Cors(
                reader.bool("cors.enabled", true),
                reader.stringList("cors.allowedOrigins", List.of()),
                reader.stringList("cors.allowedOriginPatterns", List.of()),
                upperCase(reader.stringList("cors.allowedMethods", List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"))),
                reader.stringList("cors.allowedHeaders", List.of("Content-Type", "Authorization", "X-Request-Id")),
                reader.stringList("cors.exposedHeaders", List.of("X-Request-Id", "x-response-time")),
                reader.bool("cors.allowCredentials", false),
                reader.integer("cors.maxAgeSeconds", 3600, 0, 86400));
    }

    private static Logging readLogging(ConfigReader reader) {
        return new Logging(
                reader.string("logging.level", "INFO").toUpperCase(Locale.ROOT),
                reader.oneOf("logging.format", "text", LOG_FORMATS),
                reader.bool("logging.accessLog", true));
    }

    private static Metrics readMetrics(ConfigReader reader) {
        return new Metrics(
                reader.bool("metrics.enabled", true),
                reader.string("metrics.path", "/metrics"));
    }

    private static Console readConsole(ConfigReader reader) {
        return new Console(
                reader.string("console.color", "auto").toLowerCase(Locale.ROOT),
                reader.bool("console.banner", true));
    }

    /** 跨配置项的校验，以及读取时无法表达的取值规则。 */
    private static void validate(AppConfig config, ConfigReader reader) {
        String apiPrefix = config.http().apiPrefix();
        reader.check(apiPrefix.startsWith("/"),
                () -> "http.apiPrefix: must start with '/', got '" + apiPrefix + "'");

        String metricsPath = config.metrics().path();
        reader.check(metricsPath.startsWith("/") && metricsPath.length() > 1,
                () -> "metrics.path: must start with '/' and not be '/', got '" + metricsPath + "'");

        String level = config.logging().level();
        reader.check(LOG_LEVELS.contains(level),
                () -> "logging.level: must be one of " + LOG_LEVELS + ", got '" + level + "'");

        String color = config.console().color();
        reader.check(COLOR_MODES.contains(color),
                () -> "console.color: must be one of " + COLOR_MODES + ", got '" + color + "'");

        validateCors(config.cors(), reader);
    }

    private static void validateCors(Cors cors, ConfigReader reader) {
        for (String origin : cors.allowedOrigins()) {
            reader.check(origin.equals("*") || ORIGIN.matcher(origin).matches(),
                    () -> "cors.allowedOrigins: '" + origin + "' is not a valid origin, "
                            + "expected scheme://host[:port] without path or trailing slash");
        }
        reader.check(!cors.allowAnyOrigin() || cors.allowedOrigins().size() == 1,
                () -> "cors.allowedOrigins: '*' cannot be combined with other origins");
        reader.check(!(cors.allowAnyOrigin() && cors.allowCredentials()),
                () -> "cors.allowCredentials: cannot be true when cors.allowedOrigins is '*', "
                        + "list the allowed origins explicitly");
        for (String pattern : cors.allowedOriginPatterns()) {
            String error = regexError(pattern);
            reader.check(error == null,
                    () -> "cors.allowedOriginPatterns: '" + pattern + "' is not a valid regex (" + error + ")");
        }
        for (String method : cors.allowedMethods()) {
            reader.check(HTTP_METHODS.contains(method),
                    () -> "cors.allowedMethods: '" + method + "' is not a supported HTTP method, expected one of " + HTTP_METHODS);
        }
    }

    /** 正则不合法时返回错误描述，合法时返回 {@code null}。 */
    private static String regexError(String pattern) {
        try {
            Pattern.compile(pattern);
            return null;
        } catch (PatternSyntaxException e) {
            return e.getDescription();
        }
    }

    private static List<String> upperCase(List<String> values) {
        return values.stream().map(value -> value.toUpperCase(Locale.ROOT)).toList();
    }

    private static SequencedSet<String> orderedSet(String... values) {
        return Collections.unmodifiableSequencedSet(new LinkedHashSet<>(List.of(values)));
    }
}
