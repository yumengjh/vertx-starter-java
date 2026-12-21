package com.yumg.core.config;

import java.util.Objects;
import java.util.function.Function;

/**
 * 模块自己的配置段：配置写在 application.yaml 的 {@code prefix:} 下面，由模块定义强类型的配置类，
 * 框架配置 {@link AppConfig} 不需要因为业务模块而修改。
 *
 * <pre>{@code
 * public record GreetingConfig(int maxTimes, String defaultName) {
 *     public static final ConfigSection<GreetingConfig> SECTION = ConfigSection.of("greeting", reader -> new GreetingConfig(
 *             reader.integer("maxTimes", 10, 1, 100),      // greeting.maxTimes
 *             reader.string("defaultName", "Vert.x")));    // greeting.defaultName
 * }
 * }</pre>
 *
 * <p>在 {@code AppModules.configSections} 里登记后：启动时和框架配置一起读取、一起校验（所有错误一次列出），
 * 模块里用 {@code ctx.config(GreetingConfig.SECTION)} 取得；环境变量 {@code GREETING_MAX_TIMES}、
 * {@code -Dgreeting.maxTimes} 自动可用。
 *
 * <p>按对象身份区分（{@link ResolvedConfig} 用它作 key），所以每个配置段只创建一个实例，放在静态常量里。
 *
 * @param <T> 配置类，通常是 record
 */
public final class ConfigSection<T> {

    private final String prefix;
    private final Function<ConfigReader, T> reader;

    private ConfigSection(String prefix, Function<ConfigReader, T> reader) {
        this.prefix = prefix;
        this.reader = reader;
    }

    /**
     * @param prefix application.yaml 里的顶层 key，用模块名
     * @param reader 用带前缀的读取器读取本配置段，路径写相对路径（不带前缀）。
     *               不要在这里抛异常，错误交给读取器收集。
     */
    public static <T> ConfigSection<T> of(String prefix, Function<ConfigReader, T> reader) {
        return new ConfigSection<>(Objects.requireNonNull(prefix), Objects.requireNonNull(reader));
    }

    public String prefix() {
        return prefix;
    }

    /** 读取本配置段。{@code reader} 已经带上了前缀（由 {@link ResolvedConfig#resolve} 传入）。 */
    public T read(ConfigReader reader) {
        T value = this.reader.apply(reader);
        return Objects.requireNonNull(value, () -> "Config section '" + prefix + "' read null");
    }

    @Override
    public String toString() {
        return "ConfigSection(" + prefix + ")";
    }
}
