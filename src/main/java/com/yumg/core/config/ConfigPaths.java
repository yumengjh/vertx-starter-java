package com.yumg.core.config;

import io.vertx.core.json.JsonObject;

/**
 * 配置路径（如 {@code cors.allowedHeaders}）的公共操作，{@link ConfigReader} 和 {@link ConfigLoader} 共用。
 */
final class ConfigPaths {

    private ConfigPaths() {
    }

    /** 按 {@code .} 拆分路径，保留空段（{@code "a."} 拆成 {@code ["a", ""]}）。 */
    static String[] segments(String path) {
        return path.split("\\.", -1);
    }

    /** 按路径取值，路径上任何一段不存在或不是对象时返回 {@code null}。 */
    static Object valueAt(JsonObject json, String path) {
        Object current = json;
        for (String key : segments(path)) {
            if (!(current instanceof JsonObject object)) {
                return null;
            }
            current = object.getValue(key);
        }
        return current;
    }
}
