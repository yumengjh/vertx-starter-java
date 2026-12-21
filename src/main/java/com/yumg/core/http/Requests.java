package com.yumg.core.http;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.exc.StreamReadException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.InvalidNullException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.yumg.core.json.JsonSupport;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.RoutingContext;
import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 读取请求参数和请求体，参数缺失或不合法时抛出 400，响应里说明是哪个参数、哪个字段。
 *
 * <p>Controller 里静态导入后使用：
 * <pre>{@code
 * import static com.yumg.core.http.Requests.*;
 *
 * private Greeting get(RoutingContext ctx) {
 *     return service.get(requirePathParam(ctx, "id"));
 * }
 * }</pre>
 */
public final class Requests {

    private static final Set<Class<?>> INTEGER_TYPES = Set.of(
        int.class, long.class, short.class, byte.class,
        Integer.class, Long.class, Short.class, Byte.class, BigInteger.class);

    private Requests() {
    }

    /**
     * 把 JSON 请求体解析成 {@code type}（一般是 record）。
     *
     * <p>体为空、不是合法 JSON、顶层不是对象时返回 INVALID_REQUEST_BODY（400）；
     * 缺少 {@link Required} 字段、字段类型不对时，响应里还会带上
     * {@code errors}，如 {@code [{"field": "times", "message": "must be an integer"}]}。
     *
     * <p>请求体直接由 Jackson 解析成目标类型，不经过 JsonObject 中转。
     */
    public static <T> T bodyAs(RoutingContext ctx, Class<T> type) {
        Buffer body = ctx.body().buffer();
        if (body == null || body.length() == 0) {
            throw bodyRequired();
        }
        try (JsonParser parser = JsonSupport.mapper().createParser(body.getBytes())) {
            JsonToken first = parser.nextToken();
            if (first == null || first == JsonToken.VALUE_NULL) {
                throw bodyRequired();
            }
            if (first != JsonToken.START_OBJECT) {
                throw invalidJson();
            }
            T value = JsonSupport.mapper().readValue(parser, type);
            if (parser.nextToken() != null) {
                throw invalidJson();   // 对象后面还有多余内容
            }
            return value;
        } catch (StreamReadException e) {
            throw invalidJson();       // 语法错误、内容不完整等，JSON 本身不合法
        } catch (JsonMappingException e) {
            throw invalidBody(e);      // JSON 合法，但和目标类型对不上
        } catch (IOException e) {
            throw invalidJson();
        }
    }

    /** 路由里声明的路径参数（如 {@code /users/:id} 中的 id），缺失或为空时返回 400。 */
    public static String requirePathParam(RoutingContext ctx, String name) {
        String value = ctx.pathParam(name);
        if (value == null || value.isBlank()) {
            throw new ApiException(CommonErrorCode.MISSING_PARAMETER, "Path parameter '" + name + "' is required");
        }
        return value;
    }

    /** 必填的查询参数，缺失或为空时返回 400。 */
    public static String requireQueryParam(RoutingContext ctx, String name) {
        String value = queryParam(ctx, name);
        if (value == null || value.isBlank()) {
            throw new ApiException(CommonErrorCode.MISSING_PARAMETER, "Query parameter '" + name + "' is required");
        }
        return value;
    }

    /** 可选的查询参数，没有传时返回 {@code null}；同名参数传了多次时取第一个。 */
    public static String queryParam(RoutingContext ctx, String name) {
        return ctx.queryParams().get(name);
    }

    /** 分页参数，见 {@link PageRequest}。参数不合法时返回 VALIDATION_FAILED，并标明是哪个参数。 */
    public static PageRequest pageRequest(RoutingContext ctx) {
        return pageRequest(ctx, PageRequest.DEFAULT_SIZE, PageRequest.MAX_SIZE);
    }

    /** 个别接口需要不同的默认每页条数或上限时使用。 */
    public static PageRequest pageRequest(RoutingContext ctx, int defaultSize, int maxSize) {
        String page = trimmed(queryParam(ctx, "page"));
        String size = trimmed(queryParam(ctx, "size"));
        Integer pageValue = parseInt(page);
        Integer sizeValue = parseInt(size);

        Validation.validate(v -> {
            if (page != null) {
                v.check("page", pageValue != null && pageValue >= 1, "must be an integer >= 1");
            }
            if (size != null) {
                v.check("size", sizeValue != null && sizeValue >= 1 && sizeValue <= maxSize,
                    "must be an integer between 1 and " + maxSize);
            }
        });
        return new PageRequest(pageValue != null ? pageValue : 1, sizeValue != null ? sizeValue : defaultSize);
    }

    /** 把 Jackson 的映射异常转成带字段信息的 INVALID_REQUEST_BODY。 */
    static ApiException invalidBody(JsonMappingException e) {
        String field = fieldPath(e);
        if (field.isEmpty()) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String reason = cause instanceof JsonMappingException mapping ? mapping.getOriginalMessage() : cause.getMessage();
            return new ApiException(CommonErrorCode.INVALID_REQUEST_BODY,
                "Invalid request body: " + firstLine(reason));
        }
        String message = describeProblem(e);
        return new ApiException(CommonErrorCode.INVALID_REQUEST_BODY,
            "Invalid request body: " + field + " " + message, List.of(new FieldError(field, message)));
    }

    private static String describeProblem(JsonMappingException e) {
        // 缺少 @Required 字段，或者给 @Required 字段传了 null。
        if (e instanceof InvalidNullException || e.getOriginalMessage().startsWith("Missing required creator property")) {
            return "is required";
        }
        if (e instanceof MismatchedInputException mismatch && mismatch.getTargetType() != null) {
            return "must be " + describeType(mismatch.getTargetType());
        }
        return "is invalid";
    }

    /** 字段路径：嵌套字段用 {@code .}，数组下标用 {@code [i]}，如 {@code items[0].qty}。 */
    private static String fieldPath(JsonMappingException e) {
        StringBuilder path = new StringBuilder();
        for (JsonMappingException.Reference ref : e.getPath()) {
            if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            } else if (ref.getFieldName() != null) {
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(ref.getFieldName());
            }
        }
        return path.toString();
    }

    private static String describeType(Class<?> type) {
        if (INTEGER_TYPES.contains(type)) {
            return "an integer";
        }
        if (Number.class.isAssignableFrom(type) || type == double.class || type == float.class) {
            return "a number";
        }
        if (type == boolean.class || type == Boolean.class) {
            return "a boolean";
        }
        if (type == String.class) {
            return "a string";
        }
        if (type.isEnum()) {
            return Arrays.stream(type.getEnumConstants()).map(String::valueOf)
                .collect(Collectors.joining(", ", "one of [", "]"));
        }
        if (type.isArray() || Collection.class.isAssignableFrom(type)) {
            return "an array";
        }
        return "an object";
    }

    private static ApiException bodyRequired() {
        return new ApiException(CommonErrorCode.INVALID_REQUEST_BODY, "Request body is required");
    }

    private static ApiException invalidJson() {
        return new ApiException(CommonErrorCode.INVALID_REQUEST_BODY, "Request body must be valid JSON");
    }

    private static String trimmed(String value) {
        return value == null ? null : value.trim();
    }

    private static Integer parseInt(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        int newline = text.indexOf('\n');
        return newline < 0 ? text : text.substring(0, newline);
    }
}
