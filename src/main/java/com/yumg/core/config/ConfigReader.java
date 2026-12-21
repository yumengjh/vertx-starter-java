package com.yumg.core.config;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 从合并后的配置里按路径读取强类型的值，并收集校验错误。
 *
 * <pre>{@code
 * int poolSize = reader.integer("database.poolSize", 8, 1, 64);
 * }</pre>
 *
 * <p>规则：配置项不存在时使用默认值；存在但类型或取值不合法时记为错误，最后由 {@link #throwIfInvalid()} 一次性抛出。
 * 环境变量、.env 里的值都是字符串，这里会按需要转换成数字或布尔值。
 *
 * <p>{@link #section(String)} 返回一个带前缀的读取器（模块配置用），它和父读取器共享错误列表，
 * 所以框架配置和所有模块配置的错误会在启动时一起列出来。
 *
 * <p>只在启动时由一个线程使用，不是线程安全的。
 */
public final class ConfigReader {

    private final JsonObject json;
    private final String prefix;
    private final List<String> errors;
    /** 读取过的配置路径（完整路径），用于测试检查每个配置项都写在了 application.yaml 里。 */
    private final Set<String> readPaths;

    public ConfigReader(JsonObject json) {
        this(json, "", new ArrayList<>(), new LinkedHashSet<>());
    }

    private ConfigReader(JsonObject json, String prefix, List<String> errors, Set<String> readPaths) {
        this.json = json;
        this.prefix = prefix;
        this.errors = errors;
        this.readPaths = readPaths;
    }

    /** 带前缀的读取器：{@code section("greeting").integer("maxTimes", ...)} 读取的是 {@code greeting.maxTimes}。 */
    public ConfigReader section(String prefix) {
        return new ConfigReader(json, fullPath(prefix), errors, readPaths);
    }

    /** 字符串，去掉首尾空白。存在但为空白时记为错误。 */
    public String string(String key, String defaultValue) {
        String path = fullPath(key);
        Object value = valueAt(path);
        if (value == null) {
            return defaultValue;
        }
        String text = value.toString().strip();
        if (text.isEmpty()) {
            errors.add(path + ": must not be blank");
            return defaultValue;
        }
        return text;
    }

    /** 整数。字符串形式（如环境变量里的 {@code "8080"}）会被转换；小数、超出 int 范围的数记为错误。 */
    public int integer(String key, int defaultValue) {
        Integer value = readInteger(fullPath(key));
        return value == null ? defaultValue : value;
    }

    /** 取值范围为 [{@code min}, {@code max}]（含两端）的整数。 */
    public int integer(String key, int defaultValue, int min, int max) {
        String path = fullPath(key);
        Integer value = readInteger(path);
        if (value == null) {
            return defaultValue;
        }
        if (value < min || value > max) {
            errors.add(path + ": must be between " + min + " and " + max + ", got " + value);
            return defaultValue;
        }
        return value;
    }

    /** 布尔值。字符串只接受 {@code true} / {@code false}（不区分大小写）。 */
    public boolean bool(String key, boolean defaultValue) {
        String path = fullPath(key);
        Object value = valueAt(path);
        if (value == null) {
            return defaultValue;
        }
        Boolean result = toBoolean(value);
        if (result == null) {
            errors.add(path + ": must be true or false, got '" + value + "'");
            return defaultValue;
        }
        return result;
    }

    /**
     * 字符串列表。yaml 里写成数组；环境变量、.env、-D 里写成逗号分隔的字符串，如 {@code a,b,c}。
     * 空白项会被去掉。
     */
    public List<String> stringList(String key, List<String> defaultValue) {
        String path = fullPath(key);
        return switch (valueAt(path)) {
            case null -> defaultValue;
            case JsonArray array -> nonBlankItems(array.stream().map(item -> item == null ? "" : item.toString()));
            case String text -> splitList(text);
            case Object other -> {
                errors.add(path + ": must be a list or comma-separated string, got '" + other + "'");
                yield defaultValue;
            }
        };
    }

    /**
     * 取值必须是 {@code allowed} 之一（不区分大小写），返回小写形式。
     * {@code allowed} 里的值请写小写；错误消息按它的迭代顺序列出可选值，需要固定顺序时传入有序集合。
     */
    public String oneOf(String key, String defaultValue, Set<String> allowed) {
        String value = string(key, defaultValue).toLowerCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            errors.add(fullPath(key) + ": must be one of " + allowed + ", got '" + value + "'");
            return defaultValue;
        }
        return value;
    }

    /** 自定义校验，条件不满足时记录错误。消息里请写完整的配置路径。 */
    public void check(boolean condition, Supplier<String> message) {
        if (!condition) {
            errors.add(message.get());
        }
    }

    /** 有任何错误时抛出 {@link ConfigException}，一次列出全部问题。 */
    public void throwIfInvalid() {
        if (errors.isEmpty()) {
            return;
        }
        String details = errors.stream().map(error -> "  - " + error).collect(Collectors.joining("\n"));
        throw new ConfigException("Invalid configuration:\n" + details);
    }

    /** 读取过的配置路径（完整路径，按读取顺序），包括不存在、用了默认值的。只读视图。 */
    public Set<String> readPaths() {
        return Collections.unmodifiableSet(readPaths);
    }

    /** 逗号分隔的字符串 → 列表，去掉每项首尾空白和空项。 */
    static List<String> splitList(String text) {
        return nonBlankItems(Arrays.stream(text.split(",")));
    }

    private static List<String> nonBlankItems(Stream<String> items) {
        return items.map(String::strip).filter(item -> !item.isEmpty()).toList();
    }

    /** 读取整数：不存在时返回 {@code null}；不合法时记录错误并返回 {@code null}。 */
    private Integer readInteger(String path) {
        Object value = valueAt(path);
        if (value == null) {
            return null;
        }
        Long number = toLong(value);
        if (number == null || number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            errors.add(path + ": must be an integer, got '" + value + "'");
            return null;
        }
        return number.intValue();
    }

    /** 转换成 long：整数值的数字（含 {@code 8080.0}）或数字字符串，其他返回 {@code null}。 */
    private static Long toLong(Object value) {
        return switch (value) {
            case Number number -> wholeNumber(number);
            case String text -> parseLong(text.strip());
            default -> null;
        };
    }

    private static Long wholeNumber(Number number) {
        long whole = number.longValue();
        if (whole != number.doubleValue()) {
            return null;
        }
        return whole;
    }

    private static Long parseLong(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean toBoolean(Object value) {
        return switch (value) {
            case Boolean bool -> bool;
            case String text -> parseBoolean(text.strip().toLowerCase(Locale.ROOT));
            default -> null;
        };
    }

    private static Boolean parseBoolean(String text) {
        return switch (text) {
            case "true" -> Boolean.TRUE;
            case "false" -> Boolean.FALSE;
            default -> null;
        };
    }

    private String fullPath(String key) {
        return prefix.isEmpty() ? key : prefix + "." + key;
    }

    private Object valueAt(String path) {
        readPaths.add(path);
        return ConfigPaths.valueAt(json, path);
    }
}
