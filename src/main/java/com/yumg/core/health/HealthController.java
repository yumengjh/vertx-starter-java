package com.yumg.core.health;

import com.yumg.core.http.ApiResponse;
import com.yumg.core.http.CommonErrorCode;
import com.yumg.core.http.Controller;
import com.yumg.core.http.Routes;
import io.vertx.ext.web.RoutingContext;
import java.util.Map;

/**
 * 健康检查接口，不带 API 版本前缀，由框架自动挂载：
 *
 * <table>
 *   <caption>健康检查接口</caption>
 *   <tr><th>路径</th><th>用途</th><th>返回</th></tr>
 *   <tr><td>{@code GET /health/live}</td><td>存活探针（k8s livenessProbe）</td><td>进程能响应就返回 200</td></tr>
 *   <tr><td>{@code GET /health/ready}</td><td>就绪探针（k8s readinessProbe、负载均衡健康检查）</td>
 *       <td>所有 critical 检查通过返回 200，否则 503</td></tr>
 *   <tr><td>{@code GET /health}</td><td>同 {@code /health/ready}，方便人工查看</td><td>同上</td></tr>
 * </table>
 */
public final class HealthController extends Controller {

    private final HealthService health;

    public HealthController(HealthService health) {
        super("/health", false);
        this.health = health;
    }

    @Override
    protected void routes(Routes routes) {
        routes.get("/live", this::live);
        routes.get("/ready", this::readiness);
        routes.get(this::readiness);
    }

    private Map<String, String> live(RoutingContext ctx) {
        return Map.of("status", HealthService.UP);
    }

    /** 就绪时返回检查报告；未就绪时返回 503，报告放在错误响应的 data 里。 */
    private HealthService.Report readiness(RoutingContext ctx) {
        HealthService.Report report = health.readiness();
        if (report.up()) {
            return report;
        }
        ApiResponse.writeError(ctx, CommonErrorCode.SERVICE_UNAVAILABLE, "Service is not ready", report);
        return null;
    }
}
