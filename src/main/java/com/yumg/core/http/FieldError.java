package com.yumg.core.http;

/**
 * 字段级的校验错误，出现在错误响应的 {@code errors} 数组里，前端可以据此把错误显示在对应的表单项旁边。
 *
 * @param field   字段路径，嵌套字段用 {@code .}，数组用 {@code [i]}，如 {@code address.city}、{@code items[0].qty}
 * @param message 错误描述，不包含字段名，如 {@code must not be blank}
 */
public record FieldError(String field, String message) {
}
