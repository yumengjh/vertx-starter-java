package com.yumg.core.health;

import static com.yumg.support.TestApp.data;
import static com.yumg.support.TestApp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.yumg.MainVerticle;
import com.yumg.core.module.AppModule;
import com.yumg.support.TestApp;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * 健康检查接口的集成测试：完整启动应用，通过 HTTP 访问 /health、/health/live、/health/ready。
 * 检查的执行细节（并行、超时等）见 {@link HealthServiceTest}。
 */
@ExtendWith(VertxExtension.class)
class HealthTest {

    /** 只提供健康检查的测试模块。 */
    private record Checks(List<HealthCheck> healthChecks) implements AppModule {
    }

    private static MainVerticle app(HealthCheck... checks) {
        return new MainVerticle(ctx -> List.of(new Checks(List.of(checks))), List.of());
    }

    @Test
    void liveAndReadyReportUpWithModuleChecks(Vertx vertx) {
        WebClient client = TestApp.start(vertx);   // 完整应用，包含 greeting 模块的检查

        HttpResponse<Buffer> live = client.get("/health/live").send().await();
        assertEquals(200, live.statusCode());
        assertEquals("UP", data(live).getString("status"));

        HttpResponse<Buffer> ready = client.get("/health/ready").send().await();
        assertEquals(200, ready.statusCode());
        assertEquals("UP", data(ready).getString("status"));
        assertEquals("RUNNING", data(ready).getString("state"));
        assertEquals("test", data(ready).getString("profile"));
        assertEquals("UP", data(ready).getJsonObject("checks").getJsonObject("greeting-repository").getString("status"));
        assertNotNull(ready.getHeader("x-response-time"));

        assertEquals(200, client.get("/health").send().await().statusCode());
    }

    @Test
    void failingCriticalCheckMakesTheAppNotReady(Vertx vertx) {
        WebClient client = TestApp.start(vertx, new JsonObject(), app(
            HealthCheck.of("database", () -> {
                throw new IllegalStateException("connection refused");
            }),
            HealthCheck.nonCritical("cache", () -> { })));

        HttpResponse<Buffer> ready = client.get("/health/ready").send().await();
        assertEquals(503, ready.statusCode());
        assertEquals("SERVICE_UNAVAILABLE", json(ready).getString("code"));
        JsonObject database = data(ready).getJsonObject("checks").getJsonObject("database");
        assertEquals("DOWN", database.getString("status"));
        assertEquals("connection refused", database.getString("error"));

        // 存活检查不看外部依赖
        assertEquals(200, client.get("/health/live").send().await().statusCode());
    }

    @Test
    void failingNonCriticalCheckIsReportedButAppStaysReady(Vertx vertx) {
        WebClient client = TestApp.start(vertx, new JsonObject(), app(
            HealthCheck.nonCritical("search", () -> {
                throw new IllegalStateException("timeout");
            })));

        HttpResponse<Buffer> ready = client.get("/health/ready").send().await();
        assertEquals(200, ready.statusCode());
        assertEquals("UP", data(ready).getString("status"));
        assertEquals("DOWN", data(ready).getJsonObject("checks").getJsonObject("search").getString("status"));
    }

    @Test
    void appIsNotReadyOnceShutdownBegins(Vertx vertx) {
        MainVerticle main = app();
        WebClient client = TestApp.start(vertx, new JsonObject(), main);

        main.beginShutdown();

        HttpResponse<Buffer> ready = client.get("/health/ready").send().await();
        assertEquals(503, ready.statusCode());
        assertEquals("STOPPING", data(ready).getString("state"));
        assertEquals(200, client.get("/health/live").send().await().statusCode());
    }
}
