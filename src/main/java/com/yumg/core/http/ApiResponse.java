package com.yumg.core.http;

import com.fasterxml.jackson.core.JsonGenerator;
import com.yumg.core.json.JsonSupport;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * 统一的 JSON 响应格式：
 * <ul>
 *   <li>成功：{@code {"code": "OK", "message": "ok", "data": ...}}</li>
 *   <li>失败：{@code {"code": "VALIDATION_FAILED", "message": "...", "errors": [{"field", "message"}], "traceId": "..."}}</li>
 * </ul>
 *
 * code 为 {@code OK} 表示成功；失败时为 {@link ErrorCode} 的字符串标识，HTTP 状态码同步设置。
 * {@code data}、{@code errors} 没有内容时不出现；{@code traceId} 只在错误响应里出现。列表接口的 data 见 {@link Page}。
 *
 * <p>响应体由 Jackson 直接写进 {@link Buffer}：不经过 JsonObject / Map 中转，也不先生成 String。
 * data 可以是 record、普通对象、Map、List、JsonObject、JsonArray 或基本类型。
 *
 * <p>handler 的返回值由框架自动包装，一般不需要直接调用这里的方法；
 * 需要返回错误码又要带上 data 时（如就绪检查失败返回检查报告），调用 {@link #writeError} 后让 handler 返回即可。
 */
public final class ApiResponse {

    public static final String OK = "OK";

    /** 大多数响应在 1KB 以内，Buffer 不够时自动扩容。 */
    private static final int INITIAL_BUFFER_BYTES = 512;

    /** 预先编码好的响应头值，Netty 写响应头时不用每次重新编码。 */
    private static final CharSequence JSON_UTF8 = HttpHeaders.createOptimized("application/json; charset=utf-8");

    private ApiResponse() {
    }

    /** 成功响应的响应体。 */
    public static Buffer encode(Object data) {
        return encode(OK, "ok", data, List.of(), null);
    }

    /** 序列化一个响应体。{@code data} 为 null 时不输出，{@code errors} 为空时不输出，{@code traceId} 为 null 时不输出。 */
    public static Buffer encode(String code, String message, Object data, List<FieldError> errors, String traceId) {
        Buffer buffer = Buffer.buffer(INITIAL_BUFFER_BYTES);
        try (JsonGenerator json = JsonSupport.mapper().createGenerator(new BufferOutputStream(buffer))) {
            json.writeStartObject();
            json.writeStringField("code", code);
            json.writeStringField("message", message);
            if (data != null) {
                json.writeFieldName("data");
                JsonSupport.mapper().writeValue(json, data);
            }
            if (!errors.isEmpty()) {
                writeErrors(json, errors);
            }
            if (traceId != null) {
                json.writeStringField("traceId", traceId);
            }
            json.writeEndObject();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to serialize response", e);
        }
        return buffer;
    }

    /** 写成功响应。 */
    public static Future<Void> write(RoutingContext ctx, int httpStatus, Object data) {
        return send(ctx, httpStatus, encode(data));
    }

    public static Future<Void> writeError(RoutingContext ctx, ErrorCode errorCode) {
        return writeError(ctx, errorCode, errorCode.defaultMessage(), null, List.of());
    }

    public static Future<Void> writeError(RoutingContext ctx, ErrorCode errorCode, String message) {
        return writeError(ctx, errorCode, message, null, List.of());
    }

    public static Future<Void> writeError(RoutingContext ctx, ErrorCode errorCode, String message, Object data) {
        return writeError(ctx, errorCode, message, data, List.of());
    }

    /** 写错误响应，额外带上 traceId，方便根据用户反馈直接定位日志。 */
    public static Future<Void> writeError(
        RoutingContext ctx, ErrorCode errorCode, String message, Object data, List<FieldError> errors) {
        Buffer body = encode(errorCode.code(), message, data, errors, TraceId.of(ctx));
        return send(ctx, errorCode.httpStatus(), body);
    }

    /** 写一个已经序列化好的 JSON 响应体。响应已经结束时什么也不做。 */
    static Future<Void> send(RoutingContext ctx, int httpStatus, Buffer body) {
        HttpServerResponse response = ctx.response();
        if (response.ended()) {
            return Future.succeededFuture();
        }
        return response
            .setStatusCode(httpStatus)
            .putHeader(HttpHeaders.CONTENT_TYPE, JSON_UTF8)
            .end(body);
    }

    private static void writeErrors(JsonGenerator json, List<FieldError> errors) throws IOException {
        json.writeArrayFieldStart("errors");
        for (FieldError error : errors) {
            json.writeStartObject();
            json.writeStringField("field", error.field());
            json.writeStringField("message", error.message());
            json.writeEndObject();
        }
        json.writeEndArray();
    }

    /** 让 Jackson 直接写进 Vert.x Buffer。Jackson 自己有写缓冲，这里收到的是成块的字节。 */
    private static final class BufferOutputStream extends OutputStream {

        private final Buffer buffer;

        BufferOutputStream(Buffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public void write(int b) {
            buffer.appendByte((byte) b);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            buffer.appendBytes(bytes, offset, length);
        }
    }
}
