package com.yumg.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.vertx.core.json.JsonObject;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * 模块配置段的读取和校验。用测试里自己定义的配置段，不依赖具体的业务模块。
 */
class ResolvedConfigTest {

    private record SampleConfig(int size, String label) {
    }

    private static final ConfigSection<SampleConfig> SAMPLE = ConfigSection.of("sample", reader -> new SampleConfig(
            reader.integer("size", 4, 1, 10),
            reader.string("label", "default")));

    @Test
    void sectionReadsRelativePathsUnderItsPrefix() {
        JsonObject json = new JsonObject().put("sample", new JsonObject().put("size", "7"));

        ResolvedConfig resolved = ResolvedConfig.resolve(json, List.of(SAMPLE));

        assertEquals(new SampleConfig(7, "default"), resolved.get(SAMPLE));
        assertEquals(8080, resolved.app().http().port());
    }

    @Test
    void frameworkAndSectionErrorsAreReportedTogether() {
        JsonObject json = new JsonObject()
                .put("http", new JsonObject().put("port", "abc"))
                .put("sample", new JsonObject().put("size", 0));

        String message = assertThrows(ConfigException.class, () -> ResolvedConfig.resolve(json, List.of(SAMPLE))).getMessage();

        assertTrue(message.contains("http.port: must be an integer, got 'abc'"), message);
        assertTrue(message.contains("sample.size: must be between 1 and 10, got 0"), message);
    }

    @Test
    void reservedAndDuplicatePrefixesAreRejected() {
        ConfigSection<String> metrics = ConfigSection.of("metrics", reader -> reader.string("anything", "x"));

        String message = assertThrows(ConfigException.class,
                () -> ResolvedConfig.resolve(new JsonObject(), List.of(metrics, SAMPLE, SAMPLE))).getMessage();

        assertTrue(message.contains("config section 'metrics' is reserved"), message);
        assertTrue(message.contains("config section 'sample' is registered more than once"), message);
    }

    @Test
    void unregisteredSectionFailsWithClearMessage() {
        ResolvedConfig resolved = ResolvedConfig.resolve(new JsonObject(), List.of());

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> resolved.get(SAMPLE));
        assertTrue(error.getMessage().contains("add it to AppModules.configSections"), error.getMessage());
    }

    @Test
    void readerRecordsFullPathsOfSections() {
        ConfigReader reader = new ConfigReader(new JsonObject());
        SAMPLE.read(reader.section(SAMPLE.prefix()));

        assertEquals(Set.of("sample.size", "sample.label"), reader.readPaths());
    }
}
