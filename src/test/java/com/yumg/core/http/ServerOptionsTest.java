package com.yumg.core.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.yumg.MainVerticle;
import com.yumg.support.TestApp;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class ServerOptionsTest {

    /** 用不自动解压的 HttpClient 请求，返回 Content-Encoding 响应头。 */
    private static String contentEncoding(Vertx vertx, int port, String path) {
        HttpClient client = vertx.createHttpClient();
        try {
            HttpClientRequest request = client.request(new RequestOptions()
                .setMethod(HttpMethod.GET)
                .setHost("127.0.0.1")
                .setPort(port)
                .setURI(path)).await();
            HttpClientResponse response = request.putHeader("Accept-Encoding", "gzip").send().await();
            assertEquals(200, response.statusCode());
            response.body().await();
            return response.getHeader("Content-Encoding");
        } finally {
            client.close().await();
        }
    }

    @Test
    void compressionAppliesToLargeResponsesOnlyWhenEnabled(Vertx vertx) {
        TestApp.Running compressed = TestApp.deploy(
            vertx, new JsonObject().put("http", new JsonObject().put("compression", true)), new MainVerticle());
        int port = compressed.port();
        // /metrics 有几 KB，超过 1KB 的阈值；/health/live 只有几十字节。
        assertEquals("gzip", contentEncoding(vertx, port, "/metrics"));
        assertNull(contentEncoding(vertx, port, "/health/live"));
    }

    @Test
    void compressionIsOffByDefault(Vertx vertx) {
        TestApp.Running app = TestApp.deploy(vertx, new JsonObject(), new MainVerticle());

        assertNull(contentEncoding(vertx, app.port(), "/metrics"));
    }

    @Test
    void idleConnectionsAreClosedAfterTheIdleTimeout(Vertx vertx) throws TimeoutException {
        TestApp.Running app = TestApp.deploy(
            vertx, new JsonObject().put("http", new JsonObject().put("idleTimeoutSeconds", 1)), new MainVerticle());
        HttpClient client = vertx.createHttpClient(new HttpClientOptions().setDefaultHost("127.0.0.1").setDefaultPort(app.port()));
        HttpClientRequest request = client.request(HttpMethod.GET, "/health/live").await();
        Promise<Void> closed = Promise.promise();
        request.connection().closeHandler(ignored -> closed.tryComplete());
        request.send().await().body().await();
        // 请求结束后连接保持空闲，1 秒后服务端关闭它。
        closed.future().await(5, TimeUnit.SECONDS);
        client.close().await();
    }
}
