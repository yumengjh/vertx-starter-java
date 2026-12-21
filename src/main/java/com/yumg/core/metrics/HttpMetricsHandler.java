package com.yumg.core.metrics;

import com.yumg.core.http.Routes;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.PlatformHandler;

/**
 * 记录每个请求的耗时到 {@code http_server_requests_seconds}，标签用路由模板（如 {@code /api/v1/greetings/:id}）。
 * 没有匹配到控制器路由的请求（404、跨域预检等）记为 {@link #UNMATCHED}，防止任意路径产生大量时间序列。
 *
 * <p>运行在 event loop 上，只做计时和查表，不阻塞。
 */
public final class HttpMetricsHandler implements PlatformHandler {

    public static final String UNMATCHED = "UNMATCHED";

    private final AppMetrics metrics;

    public HttpMetricsHandler(AppMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    public void handle(RoutingContext ctx) {
        long start = System.nanoTime();
        ctx.addBodyEndHandler(ignored -> record(ctx, System.nanoTime() - start));
        ctx.next();
    }

    private void record(RoutingContext ctx, long nanos) {
        String route = Routes.routeTemplate(ctx);
        metrics.recordRequest(
            ctx.request().method().name(),
            route != null ? route : UNMATCHED,
            ctx.response().getStatusCode(),
            nanos);
    }
}
