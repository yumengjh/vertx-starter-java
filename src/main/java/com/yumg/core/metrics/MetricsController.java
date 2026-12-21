package com.yumg.core.metrics;

import com.yumg.core.http.Controller;
import com.yumg.core.http.Routes;
import io.vertx.core.http.HttpHeaders;
import io.vertx.ext.web.RoutingContext;

/**
 * {@code GET /metrics}（路径由 metrics.path 配置），返回 Prometheus 文本格式，不经过统一 JSON 响应包装。
 * 生成指标文本时要遍历所有指标，handler 运行在请求自己的虚拟线程上，不占 event loop。
 */
public final class MetricsController extends Controller {

    private static final CharSequence CONTENT_TYPE =
        HttpHeaders.createOptimized("text/plain; version=0.0.4; charset=utf-8");

    private final AppMetrics metrics;

    public MetricsController(AppMetrics metrics, String path) {
        super(path, false);
        this.metrics = metrics;
    }

    @Override
    protected void routes(Routes routes) {
        routes.get(this::scrape);
    }

    private void scrape(RoutingContext ctx) {
        String text = metrics.scrape();
        ctx.response().putHeader(HttpHeaders.CONTENT_TYPE, CONTENT_TYPE).end(text);
    }
}
