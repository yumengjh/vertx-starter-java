package com.yumg.core.console;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 构建与运行时信息。name / version 由 Gradle 在打包时写入 build-info.properties。
 */
public final class BuildInfo {

    private static final Properties PROPERTIES = loadProperties("/build-info.properties");

    private static final String NAME = PROPERTIES.getProperty("name", "app");
    private static final String VERSION = PROPERTIES.getProperty("version", "dev");
    private static final String VERTX_VERSION = readResource("/META-INF/vertx/vertx-version.txt", "unknown");
    private static final String JAVA_VERSION = System.getProperty("java.version", "unknown");

    private BuildInfo() {
    }

    public static String name() {
        return NAME;
    }

    public static String version() {
        return VERSION;
    }

    public static String vertxVersion() {
        return VERTX_VERSION;
    }

    public static String javaVersion() {
        return JAVA_VERSION;
    }

    /** 读取 classpath 上的 properties 文件，不存在时返回空的 Properties。 */
    private static Properties loadProperties(String path) {
        Properties properties = new Properties();
        try (InputStream in = BuildInfo.class.getResourceAsStream(path)) {
            if (in != null) {
                properties.load(in);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + path, e);
        }
        return properties;
    }

    /** 读取 classpath 上的文本文件并去掉首尾空白，不存在时返回 {@code fallback}。 */
    private static String readResource(String path, String fallback) {
        try (InputStream in = BuildInfo.class.getResourceAsStream(path)) {
            return in == null ? fallback : new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + path, e);
        }
    }
}
