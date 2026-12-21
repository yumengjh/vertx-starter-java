package com.yumg.core.config;

import io.vertx.config.ConfigRetriever;
import io.vertx.config.ConfigRetrieverOptions;
import io.vertx.config.ConfigStoreOptions;
import io.vertx.core.Vertx;
import io.vertx.core.file.FileSystem;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 加载配置。按优先级从低到高合并，后者覆盖前者：
 *
 * <table>
 *   <caption>配置来源</caption>
 *   <tr><th>优先级</th><th>来源</th><th>写法</th></tr>
 *   <tr><td>1</td><td>classpath:conf/application.yaml</td><td>必需，<b>所有配置项都在这里声明</b>，带默认值</td></tr>
 *   <tr><td>2</td><td>classpath:conf/application-{profile}.yaml</td><td>{@code http: { port: 9090 }}</td></tr>
 *   <tr><td>3</td><td>./config/application.yaml</td><td>同上，部署时放在启动目录下</td></tr>
 *   <tr><td>4</td><td>./.env</td><td>{@code HTTP_PORT=9090}</td></tr>
 *   <tr><td>5</td><td>环境变量</td><td>{@code HTTP_PORT=9090}</td></tr>
 *   <tr><td>6</td><td>JVM 系统属性</td><td>{@code -Dhttp.port=9090}</td></tr>
 *   <tr><td>7</td><td>部署 MainVerticle 时传入的 config</td><td>测试里用来指定随机端口</td></tr>
 * </table>
 *
 * <p><b>每个配置项在所有来源里都可用</b>：环境变量名由配置路径自动推导（见 {@link #envName}），
 * 以 application.yaml 里声明的配置项为准，不需要手工维护映射表。
 * 只有声明过的配置项才会从 .env / 环境变量 / -D 读取，无关的变量（PATH、java.version 等）不会混入配置。
 *
 * <p>每个配置项最终取自哪个来源会记录在 {@link LoadedConfig#entries()} 里，启动时打印出来。
 * 完整说明见 docs/configuration.md。
 *
 * <p>线程：{@link #load} 是阻塞式的（内部用 {@code future.await()} 等待文件读取），
 * 在虚拟线程或普通线程上调用，不能在 event loop 上调用。
 */
public final class ConfigLoader {

    public static final String DOTENV_FILE = ".env";
    public static final String BASE_FILE = "conf/application.yaml";
    private static final String EXTERNAL_FILE = "config/application.yaml";

    /** profile 决定加载哪个 yaml，所以不写在 yaml 里，但同样支持 .env / 环境变量 / -D。 */
    public static final String PROFILE_PATH = "app.profile";
    private static final String DEFAULT_PROFILE = "dev";

    /** 配置项名（路径最后一段）以这些词结尾时，启动打印时隐藏值，如 db.password、jwt.secret、oauth.clientSecret。 */
    private static final Pattern SECRET_KEY = Pattern.compile("(?i)(password|passwd|secret|token|apikey|privatekey)$");
    private static final Pattern CAMEL_CASE_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");

    private ConfigLoader() {
    }

    /**
     * 一个配置项的最终取值。
     *
     * @param value  合并后的值，可能为 {@code null}
     * @param source 生效的来源，如 {@code application.yaml}、{@code env HTTP_PORT}、{@code -D http.port}
     * @param secret 是否敏感，打印时隐藏
     */
    public record ConfigEntry(String path, Object value, String source, boolean secret) {
    }

    /**
     * @param json       合并后的完整配置
     * @param sources    实际参与合并的配置来源，按优先级从低到高
     * @param entries    每个配置项的取值和来源，按 application.yaml 里的顺序
     * @param envMapping 环境变量名 → 配置路径，按 application.yaml 里的顺序
     */
    public record LoadedConfig(
            JsonObject json,
            String profile,
            List<String> sources,
            List<ConfigEntry> entries,
            Map<String, String> envMapping) {

        public LoadedConfig {
            sources = List.copyOf(sources);
            entries = List.copyOf(entries);
            envMapping = Collections.unmodifiableMap(new LinkedHashMap<>(envMapping));
        }
    }

    /**
     * 一层配置来源。
     *
     * @param description 来源说明，出现在 {@link LoadedConfig#sources()} 里
     * @param origin      给出某个配置项在这一层里的来源说明，这一层没设置它时返回 {@code null}
     */
    private record Layer(String description, JsonObject json, Function<String, String> origin) {
    }

    /** 用进程的环境变量和 ./.env 加载配置。 */
    public static LoadedConfig load(Vertx vertx, JsonObject overrides) {
        return load(vertx, overrides, System.getenv(), DOTENV_FILE);
    }

    /**
     * 加载配置。
     *
     * @param overrides  部署 MainVerticle 时传入的 config，优先级最高
     * @param env        环境变量，测试里可以传入固定的值
     * @param dotenvFile .env 文件路径，不存在时跳过
     */
    public static LoadedConfig load(Vertx vertx, JsonObject overrides, Map<String, String> env, String dotenvFile) {
        JsonObject base = readYaml(vertx, BASE_FILE, false);
        List<String> paths = configPaths(base);
        Map<String, String> envMapping = envMapping(paths);

        Map<String, String> dotenv = readDotenv(vertx, dotenvFile);
        Map<String, String> sysProps = systemProperties(paths);
        String profile = profile(overrides, sysProps, env, dotenv);

        // 按优先级从低到高；没有设置任何配置项的层不参与合并，也不出现在 sources 里。
        List<Layer> layers = new ArrayList<>(yamlLayers(vertx, base, profile));
        layers.addAll(variableLayers(dotenvFile, dotenv, env, envMapping));
        layers.add(systemPropertiesLayer(sysProps));
        layers.add(overridesLayer(overrides));
        layers.removeIf(layer -> layer.json().isEmpty());

        JsonObject json = merge(layers, profile);
        normalizeLists(json, base, paths);

        List<ConfigEntry> entries = paths.stream().map(path -> entry(path, json, layers)).toList();
        List<String> sources = layers.stream().map(Layer::description).toList();
        return new LoadedConfig(json, profile, sources, entries, envMapping);
    }

    /**
     * 配置路径 → 环境变量名：按 {@code .} 分段，驼峰处加下划线，全部大写。
     * 例如 {@code http.port} → {@code HTTP_PORT}，{@code cors.allowedHeaders} → {@code CORS_ALLOWED_HEADERS}。
     */
    public static String envName(String path) {
        return Stream.of(ConfigPaths.segments(path))
                .map(segment -> CAMEL_CASE_BOUNDARY.matcher(segment).replaceAll("$1_$2").toUpperCase(Locale.ROOT))
                .collect(Collectors.joining("_"));
    }

    /** application.yaml 里声明的所有配置路径（叶子节点，列表算一个配置项），加上 {@link #PROFILE_PATH}。 */
    public static List<String> configPaths(JsonObject baseYaml) {
        List<String> paths = new ArrayList<>();
        collectLeafPaths("", baseYaml, paths);
        if (!paths.contains(PROFILE_PATH)) {
            paths.add(profilePathIndex(paths), PROFILE_PATH);
        }
        return List.copyOf(paths);
    }

    /** 环境变量名 → 配置路径。两个配置项推导出同一个变量名时直接报错。 */
    public static Map<String, String> envMapping(List<String> paths) {
        Map<String, List<String>> pathsByEnvName = paths.stream()
                .collect(Collectors.groupingBy(ConfigLoader::envName, LinkedHashMap::new, Collectors.toList()));
        String conflicts = pathsByEnvName.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> entry.getKey() + " <- " + String.join(", ", entry.getValue()))
                .collect(Collectors.joining("; "));
        if (!conflicts.isEmpty()) {
            throw new ConfigException(
                    "Invalid configuration: config paths map to the same environment variable: " + conflicts);
        }
        Map<String, String> mapping = new LinkedHashMap<>();
        pathsByEnvName.forEach((name, list) -> mapping.put(name, list.getFirst()));
        return Collections.unmodifiableMap(mapping);
    }

    /** application.yaml 里声明的所有配置路径，测试和文档检查用。阻塞，不能在 event loop 上调用。 */
    static List<String> declaredPaths(Vertx vertx) {
        return configPaths(readYaml(vertx, BASE_FILE, false));
    }

    /**
     * 解析 .env 文件：每行 {@code KEY=VALUE}，支持 {@code #} 注释行、{@code export } 前缀和成对的单 / 双引号。
     * 不支持行尾注释和多行值。同一个变量出现多次时，后面的覆盖前面的。
     */
    static Map<String, String> parseDotenv(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        text.lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .map(line -> removePrefix(line, "export ").strip())
                .forEach(line -> {
                    int index = line.indexOf('=');
                    if (index > 0) {
                        values.put(line.substring(0, index).strip(), unquote(line.substring(index + 1).strip()));
                    }
                });
        return Collections.unmodifiableMap(values);
    }

    /** 启动打印用的值：列表展开、敏感值隐藏。 */
    public static String display(ConfigEntry entry) {
        Object value = entry.value();
        if (entry.secret() && value != null) {
            return "******";
        }
        return switch (value) {
            case null -> "(null)";
            case JsonArray array -> array.stream().map(String::valueOf).collect(Collectors.joining(", ", "[", "]"));
            default -> value.toString();
        };
    }

    /** 配置路径 → 值，转换成嵌套结构，例如 http.port=9090 → {"http":{"port":"9090"}}。 */
    static JsonObject toConfig(Map<String, String> values) {
        JsonObject json = new JsonObject();
        values.forEach((path, value) -> {
            String[] keys = ConfigPaths.segments(path);
            JsonObject current = json;
            for (int i = 0; i < keys.length - 1; i++) {
                current = childObject(current, keys[i]);
            }
            current.put(keys[keys.length - 1], value);
        });
        return json;
    }

    // ---- 配置来源 ----

    /** application.yaml、application-{profile}.yaml（存在时）、./config/application.yaml（存在时）。 */
    private static List<Layer> yamlLayers(Vertx vertx, JsonObject base, String profile) {
        List<Layer> layers = new ArrayList<>();
        layers.add(yamlLayer(fileName(BASE_FILE), base));

        String profileYaml = "conf/application-" + profile + ".yaml";
        if (resourceExists(vertx, profileYaml)) {
            layers.add(yamlLayer(fileName(profileYaml), readYaml(vertx, profileYaml, true)));
        }
        if (vertx.fileSystem().exists(EXTERNAL_FILE).await()) {
            layers.add(yamlLayer("./" + EXTERNAL_FILE, readYaml(vertx, EXTERNAL_FILE, true)));
        }
        return layers;
    }

    /** .env 和环境变量，只取 application.yaml 里声明过的配置项对应的变量。 */
    private static List<Layer> variableLayers(
            String dotenvFile, Map<String, String> dotenv, Map<String, String> env, Map<String, String> envMapping) {
        String dotenvLabel = dotenvFile.startsWith("/") ? dotenvFile : "./" + dotenvFile;
        String envLabel = "env(" + declaredNames(env, envMapping) + ")";
        return List.of(
                variablesLayer(dotenvLabel, ".env ", dotenv, envMapping),
                variablesLayer(envLabel, "env ", env, envMapping));
    }

    private static Layer yamlLayer(String name, JsonObject json) {
        return new Layer(name, json, path -> ConfigPaths.valueAt(json, path) != null ? name : null);
    }

    /**
     * @param originPrefix 配置项来源说明的前缀，后面接变量名，如 {@code env HTTP_PORT}
     */
    private static Layer variablesLayer(
            String description, String originPrefix, Map<String, String> vars, Map<String, String> envMapping) {
        Map<String, String> values = new LinkedHashMap<>();   // 配置路径 → 值
        Map<String, String> names = new LinkedHashMap<>();    // 配置路径 → 变量名
        envMapping.forEach((name, path) -> {
            String value = vars.get(name);
            if (value != null) {
                values.put(path, value);
                names.put(path, name);
            }
        });
        return new Layer(description, toConfig(values), path -> names.containsKey(path) ? originPrefix + names.get(path) : null);
    }

    private static Layer systemPropertiesLayer(Map<String, String> sysProps) {
        String description = "-D(" + String.join(",", sysProps.keySet()) + ")";
        return new Layer(description, toConfig(sysProps), path -> sysProps.containsKey(path) ? "-D " + path : null);
    }

    private static Layer overridesLayer(JsonObject overrides) {
        return new Layer("deploy config", overrides,
                path -> ConfigPaths.valueAt(overrides, path) != null ? "deploy config" : null);
    }

    /** 环境变量里出现的、对应声明过的配置项的变量名，按字母排序，逗号分隔。 */
    private static String declaredNames(Map<String, String> env, Map<String, String> envMapping) {
        return env.keySet().stream().filter(envMapping::containsKey).sorted().collect(Collectors.joining(","));
    }

    /** 声明过的配置路径中，设置了 JVM 系统属性的那些，按 application.yaml 里的顺序。 */
    private static Map<String, String> systemProperties(List<String> paths) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String path : paths) {
            String value = System.getProperty(path);
            if (value != null) {
                values.put(path, value);
            }
        }
        return values;
    }

    /** profile 按优先级从高到低取第一个非空白的值：部署 config、-D、环境变量、.env，都没有时用 dev。 */
    private static String profile(
            JsonObject overrides, Map<String, String> sysProps, Map<String, String> env, Map<String, String> dotenv) {
        String name = envName(PROFILE_PATH);
        Object fromOverrides = ConfigPaths.valueAt(overrides, PROFILE_PATH);
        return Stream.of(
                        fromOverrides == null ? null : fromOverrides.toString(),
                        sysProps.get(PROFILE_PATH),
                        env.get(name),
                        dotenv.get(name))
                .filter(value -> value != null && !value.isBlank())
                .map(String::strip)
                .findFirst()
                .orElse(DEFAULT_PROFILE);
    }

    // ---- 合并 ----

    /** 按优先级从低到高深度合并各层，再写入最终的 profile。 */
    private static JsonObject merge(List<Layer> layers, String profile) {
        JsonObject json = new JsonObject();
        for (Layer layer : layers) {
            json.mergeIn(layer.json().copy(), true);
        }
        childObject(json, "app").put("profile", profile);
        return json;
    }

    /**
     * 基础 yaml 里是列表的配置项，在 .env / 环境变量 / -D 里写成逗号分隔的字符串，
     * 这里统一转换成列表，保证不管来自哪个来源，合并后的类型都一致。
     */
    private static void normalizeLists(JsonObject json, JsonObject base, List<String> paths) {
        for (String path : paths) {
            if (ConfigPaths.valueAt(base, path) instanceof JsonArray
                    && ConfigPaths.valueAt(json, path) instanceof String text) {
                parentObject(json, path).put(lastSegment(path), new JsonArray(ConfigReader.splitList(text)));
            }
        }
    }

    /** 某个配置项的最终取值和来源：从优先级最高的一层往下找，第一个设置了它的层就是来源。 */
    private static ConfigEntry entry(String path, JsonObject json, List<Layer> layers) {
        // 只有 app.profile 可能没有任何来源（不在 yaml 里），此时用默认值 dev。
        String source = layers.reversed().stream()
                .map(layer -> layer.origin().apply(path))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse("default");
        Object value = ConfigPaths.valueAt(json, path);
        boolean secret = !(value instanceof Boolean) && SECRET_KEY.matcher(lastSegment(path)).find();
        return new ConfigEntry(path, value, source, secret);
    }

    // ---- 路径与 JSON 小工具 ----

    private static void collectLeafPaths(String prefix, JsonObject json, List<String> paths) {
        for (Map.Entry<String, Object> field : json) {
            String path = prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey();
            if (field.getValue() instanceof JsonObject child && !child.isEmpty()) {
                collectLeafPaths(path, child, paths);
            } else {
                paths.add(path);
            }
        }
    }

    /** app.profile 放在第一个 app.* 配置项后面；没有 app.* 时放在最前面。 */
    private static int profilePathIndex(List<String> paths) {
        for (int i = 0; i < paths.size(); i++) {
            if (paths.get(i).startsWith("app.")) {
                return i + 1;
            }
        }
        return 0;
    }

    /** 取子对象，不存在时创建并放进去。 */
    private static JsonObject childObject(JsonObject json, String key) {
        JsonObject child = json.getJsonObject(key);
        if (child == null) {
            child = new JsonObject();
            json.put(key, child);
        }
        return child;
    }

    /** 配置项所在的对象：{@code cors.allowedHeaders} → {@code cors} 对象，顶层配置项 → {@code json} 本身。 */
    private static JsonObject parentObject(JsonObject json, String path) {
        int index = path.lastIndexOf('.');
        if (index < 0) {
            return json;
        }
        return ConfigPaths.valueAt(json, path.substring(0, index)) instanceof JsonObject parent ? parent : json;
    }

    private static String lastSegment(String path) {
        return path.substring(path.lastIndexOf('.') + 1);
    }

    /** 资源路径里的文件名：{@code conf/application.yaml} → {@code application.yaml}。 */
    private static String fileName(String path) {
        return path.substring(path.indexOf('/') + 1);
    }

    private static String removePrefix(String text, String prefix) {
        return text.startsWith(prefix) ? text.substring(prefix.length()) : text;
    }

    /** 去掉成对的单引号或双引号。 */
    private static String unquote(String raw) {
        boolean quoted = raw.length() >= 2
                && raw.charAt(0) == raw.charAt(raw.length() - 1)
                && (raw.charAt(0) == '"' || raw.charAt(0) == '\'');
        return quoted ? raw.substring(1, raw.length() - 1) : raw;
    }

    // ---- 读取文件（阻塞） ----

    private static boolean resourceExists(Vertx vertx, String path) {
        return ConfigLoader.class.getResource("/" + path) != null || vertx.fileSystem().exists(path).await();
    }

    private static JsonObject readYaml(Vertx vertx, String path, boolean optional) {
        ConfigStoreOptions store = new ConfigStoreOptions()
                .setType("file")
                .setFormat("yaml")
                .setOptional(optional)
                .setConfig(new JsonObject().put("path", path));
        ConfigRetrieverOptions options = new ConfigRetrieverOptions()
                .setScanPeriod(0)
                .setIncludeDefaultStores(false)
                .addStore(store);
        ConfigRetriever retriever = ConfigRetriever.create(vertx, options);
        try {
            return retriever.getConfig().await();
        } finally {
            retriever.close();
        }
    }

    private static Map<String, String> readDotenv(Vertx vertx, String path) {
        FileSystem fs = vertx.fileSystem();
        if (!fs.exists(path).await()) {
            return Map.of();
        }
        return parseDotenv(fs.readFile(path).await().toString(StandardCharsets.UTF_8));
    }
}
