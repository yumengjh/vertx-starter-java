package com.yumg.core.config;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumg.modules.AppModules;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * 保证配置项在各处同步：application.yaml 是唯一清单，AppConfig、.env.example、docs/configuration.md 必须和它一致。
 * 新增配置项漏改任何一处，这里都会失败并指出缺了什么。
 */
@ExtendWith(VertxExtension.class)
class ConfigConsistencyTest {

    private final Path projectDir = Path.of(Objects.requireNonNull(System.getProperty("project.dir"), "project.dir is not set"));

    @Test
    void everyItemReadByAppConfigAndModuleConfigSectionsIsDeclaredInApplicationYaml(Vertx vertx) {
        Set<String> declared = Set.copyOf(ConfigLoader.declaredPaths(vertx));
        ConfigReader reader = new ConfigReader(new JsonObject());
        AppConfig.read(reader);
        AppModules.CONFIG_SECTIONS.forEach(section -> section.read(reader.section(section.prefix())));

        Set<String> undeclared = new HashSet<>(reader.readPaths());
        undeclared.removeAll(declared);
        assertTrue(undeclared.isEmpty(), "Declare these items in conf/application.yaml: " + undeclared);
    }

    @Test
    void everyItemIsDocumentedInEnvExampleAndConfigurationDocs(Vertx vertx) throws IOException {
        List<String> paths = ConfigLoader.declaredPaths(vertx);
        String envExample = Files.readString(projectDir.resolve(".env.example"));
        String docs = Files.readString(projectDir.resolve("docs/configuration.md"));

        List<String> missingInEnvExample = paths.stream()
            .map(ConfigLoader::envName)
            .filter(name -> !envExample.contains(name + "="))
            .toList();
        assertTrue(missingInEnvExample.isEmpty(), "Add these variables to .env.example: " + missingInEnvExample);

        List<String> missingInDocs = paths.stream()
            .filter(path -> !docs.contains("`" + path + "`") || !docs.contains("`" + ConfigLoader.envName(path) + "`"))
            .toList();
        assertTrue(missingInDocs.isEmpty(), "Document these items (path and env name) in docs/configuration.md: " + missingInDocs);
    }
}
