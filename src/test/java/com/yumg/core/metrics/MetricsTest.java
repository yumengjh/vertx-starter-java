package com.yumg.core.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumg.support.TestApp;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class MetricsTest {

    @Test
    void metricsEndpointExposesRequestMetricsByRouteTemplate(Vertx vertx) throws InterruptedException {
        WebClient client = TestApp.start(vertx);

        assertEquals(200, client.get("/api/v1/greetings/hello").send().await().statusCode());
        assertEquals(404, client.get("/api/v1/greetings/no-such-id").send().await().statusCode());
        assertEquals(404, client.get("/no/such/path").send().await().statusCode());
        // 让 event loop 延迟探针至少跑一次。
        Thread.sleep(EventLoopDelayProbe.DEFAULT_INTERVAL_MS * 3);

        HttpResponse<Buffer> response = client.get("/metrics").send().await();
        assertEquals(200, response.statusCode());
        assertTrue(Objects.requireNonNullElse(response.getHeader("Content-Type"), "").startsWith("text/plain"));
        List<String> lines = Objects.requireNonNullElse(response.bodyAsString(), "").lines().toList();

        // 标签是路由模板，不是实际路径。
        assertEquals(1.0, requestCount(lines, "route=\"/api/v1/greetings/hello\"", "status=\"200\""));
        assertEquals(1.0, requestCount(lines, "route=\"/api/v1/greetings/:id\"", "status=\"404\""));
        assertEquals(1.0, requestCount(lines, "route=\"" + HttpMetricsHandler.UNMATCHED + "\"", "status=\"404\""));
        assertTrue(lines.stream().noneMatch(line -> line.contains("no-such-id") || line.contains("/no/such/path")));

        assertTrue(lines.stream().anyMatch(line ->
            line.startsWith("http_server_requests_seconds_bucket{") && line.contains("le=\"0.1\"")));
        assertTrue(lines.stream().anyMatch(line ->
            line.startsWith("vertx_eventloop_delay_seconds_count{") && line.contains("loop=\"vert.x-eventloop-thread-")));
        assertTrue(lines.stream().anyMatch(line ->
            line.startsWith("jvm_memory_used_bytes{") && line.contains("application=\"vertx-starter-java\"")));
    }

    @Test
    void metricsPathIsConfigurable(Vertx vertx) {
        WebClient client = TestApp.start(vertx, new JsonObject().put("metrics", new JsonObject().put("path", "/internal/prometheus")));

        assertEquals(200, client.get("/internal/prometheus").send().await().statusCode());
        assertEquals(404, client.get("/metrics").send().await().statusCode());
    }

    @Test
    void disabledMetricsHasNoEndpoint(Vertx vertx) {
        WebClient client = TestApp.start(vertx, new JsonObject().put("metrics", new JsonObject().put("enabled", false)));

        assertEquals(404, client.get("/metrics").send().await().statusCode());
    }

    /** 同时带有所有 {@code labels} 的那一条请求计数，必须恰好有一条。 */
    private static double requestCount(List<String> lines, String... labels) {
        List<String> matching = lines.stream()
            .filter(line -> line.startsWith("http_server_requests_seconds_count{"))
            .filter(line -> Arrays.stream(labels).allMatch(line::contains))
            .toList();
        assertEquals(1, matching.size(), () -> "Expected one series with " + Arrays.toString(labels) + ", got " + matching);
        String line = matching.getFirst();
        return Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
    }
}
