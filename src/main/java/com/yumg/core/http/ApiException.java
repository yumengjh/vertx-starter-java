package com.yumg.core.http;

import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 业务异常：在 handler / service 里直接抛出，由 {@link ErrorHandlers} 转成统一 JSON 响应。
 *
 * <pre>{@code
 * throw new ApiException(GreetingErrorCode.GREETING_NOT_FOUND, "Greeting " + id + " not found");
 * throw ApiException.notFound("User " + id + " not found");   // 通用错误码的快捷写法
 * }</pre>
 *
 * 不记录堆栈：业务异常是预期内的流程控制，堆栈没有排查价值，省掉填充堆栈的开销。
 */
public final class ApiException extends RuntimeException {

    private final transient ErrorCode errorCode;
    private final transient List<FieldError> errors;

    public ApiException(ErrorCode errorCode) {
        this(errorCode, errorCode.defaultMessage());
    }

    public ApiException(ErrorCode errorCode, String message) {
        this(errorCode, message, List.of());
    }

    /** @param errors 字段级错误，非空时出现在响应的 {@code errors} 里，见 {@link Validation} */
    public ApiException(ErrorCode errorCode, String message, List<FieldError> errors) {
        super(message, null, false, false);
        this.errorCode = errorCode;
        this.errors = List.copyOf(errors);
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    public List<FieldError> errors() {
        return errors;
    }

    public int httpStatus() {
        return errorCode.httpStatus();
    }

    public static ApiException badRequest(String message) {
        return new ApiException(CommonErrorCode.BAD_REQUEST, message);
    }

    public static ApiException unauthorized() {
        return new ApiException(CommonErrorCode.UNAUTHORIZED);
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(CommonErrorCode.UNAUTHORIZED, message);
    }

    public static ApiException forbidden() {
        return new ApiException(CommonErrorCode.FORBIDDEN);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(CommonErrorCode.FORBIDDEN, message);
    }

    public static ApiException notFound() {
        return new ApiException(CommonErrorCode.NOT_FOUND);
    }

    public static ApiException notFound(String message) {
        return new ApiException(CommonErrorCode.NOT_FOUND, message);
    }

    public static ApiException conflict(String message) {
        return new ApiException(CommonErrorCode.CONFLICT, message);
    }

    /** 字段校验失败，一般通过 {@link Validation#validate} 抛出。 */
    public static ApiException validation(List<FieldError> errors) {
        String summary = errors.stream()
            .map(error -> error.field() + " " + error.message())
            .collect(Collectors.joining("; "));
        return new ApiException(CommonErrorCode.VALIDATION_FAILED, "Validation failed: " + summary, errors);
    }

    /**
     * 不针对具体字段的校验：条件不满足时抛出 VALIDATION_FAILED（400），用法同 {@code Objects.requireNonNull}。
     * 针对请求字段的校验请用 {@link Validation#validate}，响应里会带上字段名。
     */
    public static void ensure(boolean condition, Supplier<String> message) {
        if (!condition) {
            throw new ApiException(CommonErrorCode.VALIDATION_FAILED, message.get());
        }
    }
}
