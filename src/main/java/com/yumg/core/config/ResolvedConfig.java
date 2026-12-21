package com.yumg.core.config;

import io.vertx.core.json.JsonObject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 读取、校验完成的全部配置：框架配置 + 各模块配置段。
 */
public final class ResolvedConfig {

    /** 框架自己的配置段，模块配置不能使用这些前缀。 */
    private static final Set<String> RESERVED_PREFIXES = Set.of("app", "http", "cors", "logging", "metrics", "console");

    private final AppConfig app;
    private final Map<ConfigSection<?>, Object> sections;

    private ResolvedConfig(AppConfig app, Map<ConfigSection<?>, Object> sections) {
        this.app = app;
        this.sections = sections;
    }

    /** 读取框架配置和所有模块配置段，有任何错误时抛出 {@link ConfigException}，列出全部问题。 */
    public static ResolvedConfig resolve(JsonObject json, List<ConfigSection<?>> sections) {
        ConfigReader reader = new ConfigReader(json);
        AppConfig app = AppConfig.read(reader);
        checkPrefixes(sections, reader);
        Map<ConfigSection<?>, Object> values = readSections(sections, reader);
        reader.throwIfInvalid();
        return new ResolvedConfig(app, values);
    }

    public AppConfig app() {
        return app;
    }

    /**
     * 取得模块配置段的值。
     *
     * @throws IllegalStateException 配置段没有在 {@code AppModules.configSections} 里登记
     */
    @SuppressWarnings("unchecked") // resolve 时由 section.read 读出，类型一定是 T
    public <T> T get(ConfigSection<T> section) {
        Object value = sections.get(section);
        if (value == null) {
            throw new IllegalStateException(
                    "Config section '" + section.prefix() + "' is not registered, add it to AppModules.configSections");
        }
        return (T) value;
    }

    /** 前缀不能重复登记，也不能和框架配置冲突或带 {@code .}。 */
    private static void checkPrefixes(List<ConfigSection<?>> sections, ConfigReader reader) {
        Map<String, Long> countByPrefix = sections.stream()
                .collect(Collectors.groupingBy(ConfigSection::prefix, LinkedHashMap::new, Collectors.counting()));
        countByPrefix.forEach((prefix, count) ->
                reader.check(count == 1, () -> "config section '" + prefix + "' is registered more than once"));

        for (ConfigSection<?> section : sections) {
            String prefix = section.prefix();
            boolean valid = !RESERVED_PREFIXES.contains(prefix) && !prefix.isBlank() && !prefix.contains(".");
            reader.check(valid, () -> "config section '" + prefix + "' is reserved or invalid, use the module name as prefix");
        }
    }

    private static Map<ConfigSection<?>, Object> readSections(List<ConfigSection<?>> sections, ConfigReader reader) {
        Map<ConfigSection<?>, Object> values = new HashMap<>();
        for (ConfigSection<?> section : sections) {
            values.put(section, section.read(reader.section(section.prefix())));
        }
        return Map.copyOf(values);
    }
}
