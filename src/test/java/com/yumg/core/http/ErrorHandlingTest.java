package com.yumg.core.http;

import static com.yumg.support.TestApp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.yumg.core.json.JsonSupport;
import com.yumg.support.TestApp;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class ErrorHandlingTest {

    private WebClient client;

    @BeforeEach
    void setUp(Vertx vertx) {
        client = TestApp.start(vertx);
    }

    private HttpResponse<Buffer> postGreeting(String body) {
        return client.post("/api/v1/greetings")
            .putHeader("Content-Type", "application/json")
            .sendBuffer(Buffer.buffer(body))
            .await();
    }

    @Test
    void unknownRouteReturnsJson404() {
        HttpResponse<Buffer> response = client.get("/nope").send().await();

        assertEquals(404, response.statusCode());
        assertEquals("NOT_FOUND", json(response).getString("code"));
        assertEquals("Not Found", json(response).getString("message"));
    }

    @Test
    void wrongMethodReturnsJson405() {
        HttpResponse<Buffer> response = client.put("/health").send().await();

        assertEquals(405, response.statusCode());
        assertEquals("METHOD_NOT_ALLOWED", json(response).getString("code"));
        assertEquals("Method Not Allowed", json(response).getString("message"));
    }

    @Test
    void malformedJsonReturns400() {
        HttpResponse<Buffer> response = postGreeting("{oops");

        assertEquals(400, response.statusCode());
        assertEquals("INVALID_REQUEST_BODY", json(response).getString("code"));
        assertEquals("Request body must be valid JSON", json(response).getString("message"));
    }

    @Test
    void bodyMustBeASingleJsonObject() {
        // 顶层不是对象、对象后面还有多余内容、对象不完整
        List<String> notAnObject = List.of(
            "[1, 2]", "[{\"name\": \"a\"}]", "\"text\"", "42", "true",
            "{\"name\": \"a\"} trailing", "{\"name\": \"a\"}{}", "{\"name\": \"a\"} []", "{\"name\": \"a\"");
        for (String body : notAnObject) {
            HttpResponse<Buffer> response = postGreeting(body);
            assertEquals(400, response.statusCode(), body);
            assertEquals("INVALID_REQUEST_BODY", json(response).getString("code"), body);
            assertEquals("Request body must be valid JSON", json(response).getString("message"), body);
        }
        // 空体、只有空白、顶层 null 都视为没有请求体
        for (String body : List.of("", "   ", "null", " null \n")) {
            HttpResponse<Buffer> response = postGreeting(body);
            assertEquals(400, response.statusCode(), body);
            assertEquals("INVALID_REQUEST_BODY", json(response).getString("code"), body);
            assertEquals("Request body is required", json(response).getString("message"), body);
        }
        // 空白和注释（Vert.x 的 JSON 解析允许 C 风格注释）不影响解析。
        assertEquals(201, postGreeting(" { \"name\": \"a\" /* comment */ } \n").statusCode());
    }

    @Test
    void joinPathNormalizesSlashes() {
        assertEquals("/api/v1/users/:id", Routes.joinPath("/api/v1/", "/users", ":id"));
        assertEquals("/health", Routes.joinPath("", "health/", ""));
        assertEquals("/", Routes.joinPath("/", ""));
    }

    record Order(@Required Address address, List<Line> lines) {
    }

    record Address(@Required String city) {
    }

    record Line(@Required String sku, int qty) {
    }

    /** 嵌套字段用 {@code .}，数组下标用 {@code [i]}。 */
    @Test
    void fieldErrorPathsUseDotsAndArrayIndexes() {
        assertEquals(
            new FieldError("address.city", "is required"),
            singleFieldError("{\"address\": {}}"));
        assertEquals(
            new FieldError("address.city", "is required"),
            singleFieldError("{\"address\": {\"city\": null}}"));
        assertEquals(
            new FieldError("lines[1].qty", "must be an integer"),
            singleFieldError("{\"address\": {\"city\": \"x\"}, \"lines\": [{\"sku\": \"a\", \"qty\": 1}, {\"sku\": \"b\", \"qty\": \"many\"}]}"));
        assertEquals(
            new FieldError("lines[0].sku", "is required"),
            singleFieldError("{\"address\": {\"city\": \"x\"}, \"lines\": [{\"qty\": 1}]}"));
        assertEquals(
            new FieldError("lines", "must be an array"),
            singleFieldError("{\"address\": {\"city\": \"x\"}, \"lines\": {}}"));
    }

    /** 用 Jackson 解析出映射异常，再经过 {@code Requests.invalidBody} 转换，返回唯一的字段错误。 */
    private static FieldError singleFieldError(String body) {
        JsonMappingException mapping = assertThrows(JsonMappingException.class,
            () -> JsonSupport.mapper().readValue(body, Order.class), body);
        ApiException error = Requests.invalidBody(mapping);
        assertEquals(CommonErrorCode.INVALID_REQUEST_BODY, error.errorCode(), body);
        assertEquals(1, error.errors().size(), () -> body + " -> " + error.getMessage());
        FieldError field = error.errors().getFirst();
        assertEquals("Invalid request body: " + field.field() + " " + field.message(), error.getMessage(), body);
        return field;
    }
}
