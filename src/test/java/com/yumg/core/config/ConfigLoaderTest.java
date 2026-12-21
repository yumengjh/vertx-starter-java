package com.yumg.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

@ExtendWith(VertxExtension.class)
class ConfigLoaderTest {

    @TempDir
    Path tempDir;

    @Test
    void defaultsComeFromApplicationYamlAndDevProfile(Vertx vertx) {
        ConfigLoader.LoadedConfig loaded = load(vertx, Map.of());
        AppConfig config = AppConfig.from(loaded.json());

        assertEquals("dev", config.profile());
        assertEquals("127.0.0.1", config.http().host());      // application-dev.yaml
        assertEquals(8080, config.http().port());             // application.yaml
        assertEquals("/api/v1", config.http().apiPrefix());
        assertEquals(List.of("application.yaml", "application-dev.yaml"), loaded.sources());
    }

    @Test
    void profileSelectsProfileYaml(Vertx vertx) {
        ConfigLoader.LoadedConfig loaded = load(vertx, Map.of("APP_PROFILE", "prod"));
        AppConfig config = AppConfig.from(loaded.json());

        assertEquals("prod", config.profile());
        assertEquals("0.0.0.0", config.http().host());
        assertEquals(Runtime.getRuntime().availableProcessors(), config.http().instances());  // prod 是 0：按 CPU 核数
    }

    @Test
    void priorityIsYamlThenDotenvThenEnvThenDeployOverrides(Vertx vertx) throws IOException {
        Path dotenv = tempDir.resolve(".env");
        Files.writeString(dotenv, """
                # comment
                export HTTP_PORT=9001
                HTTP_INSTANCES="3"
                HTTP_API_PREFIX='/api/v2'
                UNRELATED=ignored
                """);
        Map<String, String> env = Map.of("HTTP_PORT", "9002", "PATH", "/usr/bin");
        JsonObject overrides = new JsonObject().put("http", new JsonObject().put("instances", 5));

        ConfigLoader.LoadedConfig loaded = ConfigLoader.load(vertx, overrides, env, dotenv.toString());
        AppConfig config = AppConfig.from(loaded.json());

        assertEquals(9002, config.http().port());              // 环境变量覆盖 .env
        assertEquals(5, config.http().instances());            // 部署 config 覆盖 .env
        assertEquals("/api/v2", config.http().apiPrefix());    // 来自 .env
        assertEquals(
                List.of("application.yaml", "application-dev.yaml", dotenv.toString(), "env(HTTP_PORT)", "deploy config"),
                loaded.sources());

        // 每个配置项记录实际生效的来源
        Map<String, String> sources = loaded.entries().stream()
                .collect(Collectors.toMap(ConfigLoader.ConfigEntry::path, ConfigLoader.ConfigEntry::source));
        assertEquals("application.yaml", sources.get("app.name"));
        assertEquals("default", sources.get("app.profile"));
        assertEquals("application-dev.yaml", sources.get("http.host"));
        assertEquals("env HTTP_PORT", sources.get("http.port"));
        assertEquals("deploy config", sources.get("http.instances"));
        assertEquals(".env HTTP_API_PREFIX", sources.get("http.apiPrefix"));
    }

    @Test
    void everyDeclaredItemCanBeSetFromEnvIncludingLists(Vertx vertx) {
        Map<String, String> env = Map.of(
                "CORS_ALLOWED_HEADERS", "Content-Type, X-Tenant-Id",
                "CORS_MAX_AGE_SECONDS", "600",
                "LOGGING_LEVEL", "debug",
                "CONSOLE_BANNER", "false");
        ConfigLoader.LoadedConfig loaded = load(vertx, env);
        AppConfig config = AppConfig.from(loaded.json());

        assertEquals(List.of("Content-Type", "X-Tenant-Id"), config.cors().allowedHeaders());
        assertEquals(600, config.cors().maxAgeSeconds());
        assertEquals("DEBUG", config.logging().level());
        assertFalse(config.console().banner());
        assertEquals("env CORS_ALLOWED_HEADERS", entry(loaded, "cors.allowedHeaders").source());
        // 逗号分隔的字符串统一转换成列表，和 yaml 里的类型一致
        assertEquals(
                new JsonArray(List.of("Content-Type", "X-Tenant-Id")),
                loaded.json().getJsonObject("cors").getValue("allowedHeaders"));
        // 每个声明的配置项都有对应的环境变量
        assertEquals(
                loaded.entries().stream().map(ConfigLoader.ConfigEntry::path).collect(Collectors.toSet()),
                new HashSet<>(loaded.envMapping().values()));
    }

    @Test
    void systemPropertiesOverrideEnv(Vertx vertx) {
        System.setProperty("cors.maxAgeSeconds", "120");
        try {
            ConfigLoader.LoadedConfig loaded = load(vertx, Map.of("CORS_MAX_AGE_SECONDS", "600"));
            assertEquals(120, AppConfig.from(loaded.json()).cors().maxAgeSeconds());
            assertEquals("-D cors.maxAgeSeconds", entry(loaded, "cors.maxAgeSeconds").source());
        } finally {
            System.clearProperty("cors.maxAgeSeconds");
        }
    }

    @Test
    void envNamesAreDerivedFromConfigPaths() {
        assertEquals("HTTP_PORT", ConfigLoader.envName("http.port"));
        assertEquals("HTTP_API_PREFIX", ConfigLoader.envName("http.apiPrefix"));
        assertEquals("CORS_ALLOWED_ORIGIN_PATTERNS", ConfigLoader.envName("cors.allowedOriginPatterns"));
        assertEquals("CORS_MAX_AGE_SECONDS", ConfigLoader.envName("cors.maxAgeSeconds"));

        ConfigException conflict = assertThrows(ConfigException.class,
                () -> ConfigLoader.envMapping(List.of("http.apiPrefix", "http.api.prefix")));
        assertTrue(conflict.getMessage().contains("HTTP_API_PREFIX <- http.apiPrefix, http.api.prefix"), conflict.getMessage());
    }

    @Test
    void secretValuesAreMaskedWhenPrinted(Vertx vertx) {
        ConfigLoader.ConfigEntry entry = new ConfigLoader.ConfigEntry("db.password", "hunter2", "env DB_PASSWORD", true);
        assertEquals("******", ConfigLoader.display(entry));

        ConfigLoader.LoadedConfig loaded = load(vertx, Map.of());
        assertFalse(entry(loaded, "cors.allowCredentials").secret());   // 布尔值不隐藏
    }

    @Test
    void dotenvParserHandlesCommentsExportAndQuotes() {
        Map<String, String> parsed = ConfigLoader.parseDotenv("""
                # comment

                A=1
                export B = two
                C="quoted value"
                D='single'
                E=a=b
                invalid line
                """);

        assertEquals(Map.of("A", "1", "B", "two", "C", "quoted value", "D", "single", "E", "a=b"), parsed);
    }

    @Test
    void invalidValuesFailFastWithAllProblemsListed() {
        JsonObject json = new JsonObject().put("http", new JsonObject()
                .put("port", "abc")
                .put("instances", -1)
                .put("apiPrefix", "api"));

        String message = assertThrows(ConfigException.class, () -> AppConfig.from(json)).getMessage();

        assertTrue(message.contains("http.port: must be an integer, got 'abc'"), message);
        assertTrue(message.contains("http.instances: must be between 0 and 256, got -1"), message);
        assertTrue(message.contains("http.apiPrefix: must start with '/'"), message);
    }

    @Test
    void configReaderConvertsStringValues() {
        ConfigReader reader = new ConfigReader(new JsonObject()
                .put("feature", new JsonObject().put("enabled", "true").put("size", " 16 ")));

        assertTrue(reader.bool("feature.enabled", false));
        assertEquals(16, reader.integer("feature.size", 1));
        assertEquals(7, reader.integer("feature.missing", 7));
        reader.throwIfInvalid();
    }

    /** 不读取 .env（指向不存在的文件），环境变量只用传入的值。 */
    private ConfigLoader.LoadedConfig load(Vertx vertx, Map<String, String> env) {
        String noDotenv = tempDir.resolve("missing.env").toString();
        return ConfigLoader.load(vertx, new JsonObject(), env, noDotenv);
    }

    private static ConfigLoader.ConfigEntry entry(ConfigLoader.LoadedConfig loaded, String path) {
        return loaded.entries().stream().filter(entry -> entry.path().equals(path)).findFirst().orElseThrow();
    }
}
