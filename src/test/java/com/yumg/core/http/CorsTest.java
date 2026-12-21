package com.yumg.core.http;

import static com.yumg.support.TestApp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumg.core.config.AppConfig;
import com.yumg.core.config.ConfigException;
import com.yumg.support.TestApp;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class CorsTest {

    private static final String FRONTEND = "https://app.example.com";

    private static WebClient start(Vertx vertx, JsonObject cors) {
        return TestApp.start(vertx, withCors(cors));
    }

    private static JsonObject withCors(JsonObject cors) {
        return new JsonObject().put("cors", cors);
    }

    private static JsonObject allowFrontend() {
        return new JsonObject().put("allowedOrigins", array(FRONTEND));
    }

    private static JsonArray array(String... values) {
        return new JsonArray(List.of(values));
    }

    private static String header(HttpResponse<Buffer> response, String name) {
        return Objects.requireNonNullElse(response.getHeader(name), "");
    }

    @Test
    void noOriginsConfiguredMeansSameOriginOnly(Vertx vertx) {
        WebClient client = TestApp.start(vertx);   // test profile：没有配置任何来源

        HttpResponse<Buffer> response = client.get("/health").putHeader("Origin", FRONTEND).send().await();

        assertEquals(200, response.statusCode());
        assertNull(response.getHeader("Access-Control-Allow-Origin"));   // 浏览器会拦截，只允许同源
    }

    @Test
    void preflightFromAllowedOrigin(Vertx vertx) {
        WebClient client = start(vertx, allowFrontend());

        HttpResponse<Buffer> response = client.request(HttpMethod.OPTIONS, "/api/v1/greetings")
            .putHeader("Origin", FRONTEND)
            .putHeader("Access-Control-Request-Method", "POST")
            .putHeader("Access-Control-Request-Headers", "Content-Type")
            .send().await();

        assertEquals(204, response.statusCode());
        assertEquals(FRONTEND, response.getHeader("Access-Control-Allow-Origin"));
        assertTrue(header(response, "Access-Control-Allow-Methods").contains("POST"));
        assertTrue(header(response, "Access-Control-Allow-Headers").contains("X-Request-Id"));
        assertEquals("3600", response.getHeader("Access-Control-Max-Age"));
    }

    @Test
    void actualRequestExposesTraceHeader(Vertx vertx) {
        WebClient client = start(vertx, allowFrontend());

        HttpResponse<Buffer> response = client.get("/health").putHeader("Origin", FRONTEND).send().await();

        assertEquals(200, response.statusCode());
        assertEquals(FRONTEND, response.getHeader("Access-Control-Allow-Origin"));
        assertTrue(header(response, "Access-Control-Expose-Headers").contains("X-Request-Id"));
        assertNull(response.getHeader("Access-Control-Allow-Credentials"));
    }

    @Test
    void disallowedOriginIsRejectedWithCorsRejected(Vertx vertx) {
        WebClient client = start(vertx, allowFrontend());

        HttpResponse<Buffer> response = client.get("/health").putHeader("Origin", "https://evil.example.org").send().await();

        assertEquals(403, response.statusCode());
        assertEquals("CORS_REJECTED", json(response).getString("code"));
        assertNull(response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void originPatternsMatchWholeOrigin(Vertx vertx) {
        WebClient client = start(vertx,
            new JsonObject().put("allowedOriginPatterns", array("http://(localhost|127\\.0\\.0\\.1)(:\\d+)?")));

        HttpResponse<Buffer> vite = client.get("/health").putHeader("Origin", "http://localhost:5173").send().await();
        assertEquals("http://localhost:5173", vite.getHeader("Access-Control-Allow-Origin"));

        HttpResponse<Buffer> lookalike = client.get("/health").putHeader("Origin", "http://localhost.evil.com").send().await();
        assertEquals(403, lookalike.statusCode());
    }

    @Test
    void wildcardOriginReturnsStar(Vertx vertx) {
        WebClient client = start(vertx, new JsonObject().put("allowedOrigins", "*"));   // 也可以写成字符串（环境变量的形式）

        HttpResponse<Buffer> response = client.get("/health").putHeader("Origin", "https://anyone.example.net").send().await();

        assertEquals("*", response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void credentialsEchoExactOrigin(Vertx vertx) {
        WebClient client = start(vertx, new JsonObject()
            .put("allowedOrigins", FRONTEND + ",https://admin.example.com")
            .put("allowCredentials", "true"));

        HttpResponse<Buffer> response = client.get("/health").putHeader("Origin", "https://admin.example.com").send().await();

        assertEquals("https://admin.example.com", response.getHeader("Access-Control-Allow-Origin"));
        assertEquals("true", response.getHeader("Access-Control-Allow-Credentials"));
    }

    @Test
    void errorResponsesStillCarryCorsHeaders(Vertx vertx) {
        WebClient client = start(vertx, allowFrontend());

        HttpResponse<Buffer> response = client.get("/api/v1/greetings/missing").putHeader("Origin", FRONTEND).send().await();

        assertEquals(404, response.statusCode());
        assertEquals(FRONTEND, response.getHeader("Access-Control-Allow-Origin"));   // 前端才能读到错误 JSON
    }

    @Test
    void disabledCorsIgnoresConfiguredOrigins(Vertx vertx) {
        WebClient client = start(vertx, allowFrontend().put("enabled", false));

        HttpResponse<Buffer> response = client.get("/health").putHeader("Origin", FRONTEND).send().await();

        assertEquals(200, response.statusCode());
        assertNull(response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void unsafeOrInvalidCorsConfigFailsFast() {
        ConfigException credentialsWithStar = assertThrows(ConfigException.class, () -> AppConfig.from(withCors(
            new JsonObject().put("allowedOrigins", array("*")).put("allowCredentials", true))));
        assertTrue(credentialsWithStar.getMessage().contains("cannot be true when cors.allowedOrigins is '*'"),
            credentialsWithStar.getMessage());

        String invalid = assertThrows(ConfigException.class, () -> AppConfig.from(withCors(new JsonObject()
            .put("allowedOrigins", array("https://app.example.com/", "*"))
            .put("allowedOriginPatterns", array("http://(oops"))
            .put("allowedMethods", array("GET", "FETCH"))))).getMessage();
        assertTrue(invalid.contains("'https://app.example.com/' is not a valid origin"), invalid);
        assertTrue(invalid.contains("'*' cannot be combined with other origins"), invalid);
        assertTrue(invalid.contains("'http://(oops' is not a valid regex"), invalid);
        assertTrue(invalid.contains("'FETCH' is not a supported HTTP method"), invalid);
    }
}
