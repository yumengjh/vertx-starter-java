package com.yumg.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.yumg.modules.greeting.GreetingConfig;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * 真实模块配置段（greeting）和配置加载的配合：默认值来自 application.yaml，环境变量可以覆盖。
 * 配置段本身的读取和校验规则见 {@link ResolvedConfigTest}。
 */
@ExtendWith(VertxExtension.class)
class ModuleConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void moduleSectionsReadDefaultsFromYamlAndAcceptEnvOverrides(Vertx vertx) {
        ConfigLoader.LoadedConfig loaded = ConfigLoader.load(
            vertx,
            new JsonObject(),
            Map.of("GREETING_MAX_TIMES", "3"),
            tempDir.resolve("missing.env").toString());
        GreetingConfig config = ResolvedConfig.resolve(loaded.json(), List.of(GreetingConfig.SECTION)).get(GreetingConfig.SECTION);

        assertEquals(new GreetingConfig(3, "Vert.x"), config);
        String source = loaded.entries().stream()
            .filter(entry -> entry.path().equals("greeting.maxTimes"))
            .findFirst()
            .orElseThrow()
            .source();
        assertEquals("env GREETING_MAX_TIMES", source);
    }
}
