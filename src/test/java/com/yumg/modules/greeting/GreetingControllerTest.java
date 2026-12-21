package com.yumg.modules.greeting;

import static com.yumg.support.TestApp.data;
import static com.yumg.support.TestApp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.yumg.support.TestApp;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class GreetingControllerTest {

    private WebClient client;

    @BeforeEach
    void setUp(Vertx vertx) {
        client = TestApp.start(vertx);
    }

    private HttpResponse<Buffer> create(JsonObject body) {
        return client.post("/api/v1/greetings").sendJsonObject(body).await();
    }

    private static JsonObject fieldError(String field, String message) {
        return new JsonObject().put("field", field).put("message", message);
    }

    @Test
    void helloReadsQueryParam() {
        HttpResponse<Buffer> response = client.get("/api/v1/greetings/hello").addQueryParam("name", "Java").send().await();

        assertEquals("Hello, Java!", data(response).getString("message"));
    }

    @Test
    void createGetListAndDelete() {
        HttpResponse<Buffer> created = create(new JsonObject().put("name", "Vert.x").put("times", 2));
        assertEquals(201, created.statusCode());
        String id = data(created).getString("id");
        assertEquals("Hello, Vert.x! Hello, Vert.x!", data(created).getString("message"));

        HttpResponse<Buffer> fetched = client.get("/api/v1/greetings/" + id).send().await();
        assertEquals(200, fetched.statusCode());
        assertEquals(id, data(fetched).getString("id"));

        HttpResponse<Buffer> list = client.get("/api/v1/greetings")
            .addQueryParam("page", "1").addQueryParam("size", "10").send().await();
        assertEquals(1, data(list).getJsonArray("items").size());
        assertEquals(1, data(list).getLong("total"));
        assertEquals(10, data(list).getInteger("size"));

        HttpResponse<Buffer> deleted = client.delete("/api/v1/greetings/" + id).send().await();
        assertEquals(200, deleted.statusCode());
        assertFalse(json(deleted).containsKey("data"));

        HttpResponse<Buffer> missing = client.get("/api/v1/greetings/" + id).send().await();
        assertEquals(404, missing.statusCode());
        assertEquals("GREETING_NOT_FOUND", json(missing).getString("code"));
    }

    @Test
    void timesIsOptionalAndDefaultsToOne() {
        HttpResponse<Buffer> omitted = create(new JsonObject().put("name", "Ann"));
        assertEquals(201, omitted.statusCode());
        assertEquals(1, data(omitted).getInteger("times"));
        assertEquals("Hello, Ann!", data(omitted).getString("message"));

        HttpResponse<Buffer> explicitNull = create(new JsonObject().put("name", "Ann").putNull("times"));
        assertEquals(201, explicitNull.statusCode());
        assertEquals(1, data(explicitNull).getInteger("times"));
    }

    @Test
    void invalidBodyReturnsFieldErrors() {
        HttpResponse<Buffer> missingField = create(new JsonObject().put("times", 1));
        assertEquals(400, missingField.statusCode());
        assertEquals("INVALID_REQUEST_BODY", json(missingField).getString("code"));
        assertEquals("Invalid request body: name is required", json(missingField).getString("message"));
        assertEquals(JsonArray.of(fieldError("name", "is required")), json(missingField).getJsonArray("errors"));

        HttpResponse<Buffer> wrongType = create(new JsonObject().put("name", "x").put("times", "many"));
        assertEquals(400, wrongType.statusCode());
        assertEquals("INVALID_REQUEST_BODY", json(wrongType).getString("code"));
        assertEquals(JsonArray.of(fieldError("times", "must be an integer")), json(wrongType).getJsonArray("errors"));

        HttpResponse<Buffer> invalid = create(new JsonObject().put("name", " ").put("times", 99));
        assertEquals(400, invalid.statusCode());
        assertEquals("VALIDATION_FAILED", json(invalid).getString("code"));
        assertEquals(
            JsonArray.of(fieldError("name", "must not be blank"), fieldError("times", "must be between 1 and 10")),
            json(invalid).getJsonArray("errors"));
        assertEquals("Validation failed: name must not be blank; times must be between 1 and 10",
            json(invalid).getString("message"));
    }

    @Test
    void requiredFieldRejectsMissingAndExplicitNull() {
        for (JsonObject body : new JsonObject[] {new JsonObject(), new JsonObject().putNull("name").put("times", 1)}) {
            HttpResponse<Buffer> response = create(body);
            assertEquals(400, response.statusCode(), body.encode());
            assertEquals("INVALID_REQUEST_BODY", json(response).getString("code"), body.encode());
            assertEquals(JsonArray.of(fieldError("name", "is required")), json(response).getJsonArray("errors"),
                body.encode());
        }
    }

    @Test
    void nonNumericTimesMustBeAnInteger() {
        for (Object times : new Object[] {"abc", true, new JsonObject(), new JsonArray()}) {
            HttpResponse<Buffer> response = create(new JsonObject().put("name", "x").put("times", times));
            assertEquals(400, response.statusCode(), String.valueOf(times));
            assertEquals("INVALID_REQUEST_BODY", json(response).getString("code"), String.valueOf(times));
            assertEquals("Invalid request body: times must be an integer", json(response).getString("message"),
                String.valueOf(times));
            assertEquals(JsonArray.of(fieldError("times", "must be an integer")), json(response).getJsonArray("errors"),
                String.valueOf(times));
        }
    }

    @Test
    void invalidPaginationParametersAreRejected() {
        HttpResponse<Buffer> response = client.get("/api/v1/greetings")
            .addQueryParam("page", "0").addQueryParam("size", "1000").send().await();

        assertEquals(400, response.statusCode());
        assertEquals("VALIDATION_FAILED", json(response).getString("code"));
        assertEquals(JsonArray.of("page", "size"), new JsonArray(json(response).getJsonArray("errors").stream()
            .map(error -> ((JsonObject) error).getString("field"))
            .toList()));
    }
}
