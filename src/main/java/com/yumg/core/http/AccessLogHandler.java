package com.yumg.core.http;

import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.PlatformHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * 访问日志：响应结束时输出一行 {@code GET /path 200 128B 3ms}，并带上 traceId。
 * 2xx/3xx 为 INFO，4xx 为 WARN，5xx 为 ERROR；logger 名为 {@code http.access}，可在 logback.xml 里单独调整。
 *
 * <p>同时以键值对附带 method、path、status、bytes、durationMs，{@code logging.format = json} 时会作为独立字段输出，
 * 日志系统可以直接按状态码、耗时统计和过滤。
 */
public final class AccessLogHandler implements PlatformHandler {

    private static final Logger LOG = LoggerFactory.getLogger("http.access");

    @Override
    public void handle(RoutingContext ctx) {
        long start = System.nanoTime();
        ctx.addBodyEndHandler(ignored -> log(ctx, (System.nanoTime() - start) / 1_000_000));
        ctx.next();
    }

    private static void log(RoutingContext ctx, long millis) {
        HttpServerRequest request = ctx.request();
        HttpServerResponse response = ctx.response();
        int status = response.getStatusCode();
        long bytes = response.bytesWritten();
        Level level = status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO;
        String line = request.method() + " " + request.uri() + " " + status + " " + bytes + "B " + millis + "ms";

        TraceId.withMdc(TraceId.of(ctx), () -> LOG.atLevel(level)
            .addKeyValue("method", request.method().name())
            .addKeyValue("path", request.path())
            .addKeyValue("status", status)
            .addKeyValue("bytes", bytes)
            .addKeyValue("durationMs", millis)
            .log(line));
    }
}
