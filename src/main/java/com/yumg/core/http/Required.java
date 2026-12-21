package com.yumg.core.http;

import com.fasterxml.jackson.annotation.JacksonAnnotationsInside;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 请求体里的必填字段：缺失或为 {@code null} 时，{@code Requests.bodyAs} 返回 400，
 * 响应里带上 {@code {"field": "name", "message": "is required"}}。
 *
 * <pre>{@code
 * public record CreateUserRequest(@Required String name, @Required String email, String nickname) {}
 * }</pre>
 *
 * 只检查"有没有"，格式和取值范围用 {@link Validation} 校验。
 */
@Target({ElementType.RECORD_COMPONENT, ElementType.PARAMETER, ElementType.FIELD, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@JacksonAnnotationsInside
@JsonProperty(required = true)
@JsonSetter(nulls = Nulls.FAIL)
public @interface Required {
}
