package com.yumg.support;

import com.yumg.MainVerticle;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.util.Objects;

/**
 * 集成测试工具：用随机端口部署完整应用，返回指向它的 WebClient。
 * 配合 VertxExtension 使用，用例结束后 Vertx 会被自动关闭。
 *
 * <p>测试方法运行在普通的 JUnit 线程上，可以直接用 {@code future.await()} 等待结果。
 */
public final class TestApp {

    /** 已启动的应用：客户端、端口和 MainVerticle 的部署 ID（测试停机流程时用来 undeploy）。 */
    public record Running(WebClient client, String deploymentId, int port) {
    }

    private TestApp() {
    }

    public static WebClient start(Vertx vertx) {
        return deploy(vertx, new JsonObject(), new MainVerticle()).client();
    }

    public static WebClient start(Vertx vertx, JsonObject extraConfig) {
        return deploy(vertx, extraConfig, new MainVerticle()).client();
    }

    /** @param main 默认是完整应用；测试框架行为时可以传入只包含测试模块的 MainVerticle */
    public static WebClient start(Vertx vertx, JsonObject extraConfig, MainVerticle main) {
        return deploy(vertx, extraConfig, main).client();
    }

    public static Running deploy(Vertx vertx, JsonObject extraConfig, MainVerticle main) {
        int port = freePort();
        JsonObject config = new JsonObject()
            .put("app", new JsonObject().put("profile", "test"))
            .put("http", new JsonObject().put("host", "127.0.0.1").put("port", port).put("instances", 1))
            .put("console", new JsonObject().put("banner", false))
            .mergeIn(extraConfig, true);

        String id = vertx.deployVerticle(main, MainVerticle.deploymentOptions().setConfig(config)).await();
        return new Running(client(vertx, port), id, port);
    }

    public static WebClient client(Vertx vertx, int port) {
        return WebClient.create(vertx, new WebClientOptions().setDefaultHost("127.0.0.1").setDefaultPort(port));
    }

    public static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 响应体 JSON（统一结构 {code, message, data}）。 */
    public static JsonObject json(HttpResponse<Buffer> response) {
        return Objects.requireNonNull(response.bodyAsJsonObject(), "Response body is empty");
    }

    /** 响应里的 data 对象。 */
    public static JsonObject data(HttpResponse<Buffer> response) {
        JsonObject json = json(response);
        return Objects.requireNonNull(json.getJsonObject("data"), () -> "Response has no data object: " + json);
    }

    /** 响应里的 data 数组。 */
    public static JsonArray dataArray(HttpResponse<Buffer> response) {
        JsonObject json = json(response);
        return Objects.requireNonNull(json.getJsonArray("data"), () -> "Response has no data array: " + json);
    }
}
