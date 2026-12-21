package com.yumg.core.http;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 字段校验：检查完所有字段后，有错误时抛出 VALIDATION_FAILED（400），响应里带上全部字段错误。
 *
 * <pre>{@code
 * Validation.validate(v -> {
 *     v.check("name", !request.name().isBlank(), "must not be blank");
 *     v.check("times", request.times() >= 1 && request.times() <= 10, "must be between 1 and 10");
 * });
 * }</pre>
 *
 * 响应：
 * <pre>{@code
 * {"code":"VALIDATION_FAILED","message":"Validation failed: name must not be blank",
 *  "errors":[{"field":"name","message":"must not be blank"}],"traceId":"..."}
 * }</pre>
 */
public final class Validation {

    private final List<FieldError> errors = new ArrayList<>();

    private Validation() {
    }

    /** 执行校验，有错误时抛出 {@link ApiException}。 */
    public static void validate(Consumer<Validation> checks) {
        Validation validation = new Validation();
        checks.accept(validation);
        if (!validation.errors.isEmpty()) {
            throw ApiException.validation(validation.errors);
        }
    }

    /** 条件不满足时记录一条字段错误。 */
    public Validation check(String field, boolean condition, String message) {
        if (!condition) {
            errors.add(new FieldError(field, message));
        }
        return this;
    }

    /** 直接记录一条字段错误。 */
    public Validation reject(String field, String message) {
        errors.add(new FieldError(field, message));
        return this;
    }
}
