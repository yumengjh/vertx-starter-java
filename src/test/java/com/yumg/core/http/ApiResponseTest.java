package com.yumg.core.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiResponseTest {

    record Item(String id, String note, List<String> tags) {
    }

    private static JsonObject encode(Object data) {
        return new JsonObject(ApiResponse.encode("OK", "ok", data, List.of(), null));
    }

    @Test
    void emptyDataErrorsAndTraceIdAreOmitted() {
        assertEquals(new JsonObject().put("code", "OK").put("message", "ok"), encode(null));
        // 无返回值的 handler 走的是单参数的成功响应
        assertEquals(new JsonObject().put("code", "OK").put("message", "ok"), new JsonObject(ApiResponse.encode(null)));
    }

    @Test
    void recordsAreSerializedDirectlyWithNullFieldsKept() {
        JsonObject body = encode(new Item("1", null, List.of("a", "b")));
        assertEquals(
            new JsonObject().put("id", "1").putNull("note").put("tags", JsonArray.of("a", "b")),
            body.getJsonObject("data"));
        assertFalse(body.containsKey("errors"));
        assertFalse(body.containsKey("traceId"));
    }

    @Test
    void jsonTypesMapsListsAndScalarsAreSupported() {
        assertEquals(new JsonObject().put("a", 1), encode(new JsonObject().put("a", 1)).getJsonObject("data"));
        assertEquals(JsonArray.of(1, "x"), encode(JsonArray.of(1, "x")).getJsonArray("data"));
        assertEquals(
            new JsonObject().put("item", new JsonObject().put("id", "2").put("note", "n").put("tags", JsonArray.of())),
            encode(Map.of("item", new Item("2", "n", List.of()))).getJsonObject("data"));
        assertEquals(
            JsonArray.of(new JsonObject().put("id", "3").putNull("note").put("tags", JsonArray.of())),
            encode(List.of(new Item("3", null, List.of()))).getJsonArray("data"));
        assertEquals("text", encode("text").getString("data"));
        assertEquals(42, encode(42).getInteger("data"));
        assertEquals(true, encode(true).getBoolean("data"));
    }

    @Test
    void pageIncludesTotalPages() {
        Page<String> page = Page.of(List.of("a", "b"), new PageRequest(1, 2), 5);
        assertEquals(
            new JsonObject()
                .put("items", JsonArray.of("a", "b"))
                .put("page", 1)
                .put("size", 2)
                .put("total", 5)
                .put("totalPages", 3),
            encode(page).getJsonObject("data"));
    }

    @Test
    void errorsAndTraceIdAreWrittenForErrorResponses() {
        JsonObject body = new JsonObject(ApiResponse.encode(
            "VALIDATION_FAILED", "bad", null, List.of(new FieldError("name", "is required")), "abc"));
        assertEquals(
            new JsonObject()
                .put("code", "VALIDATION_FAILED")
                .put("message", "bad")
                .put("errors", JsonArray.of(new JsonObject().put("field", "name").put("message", "is required")))
                .put("traceId", "abc"),
            body);
    }

    @Test
    void stringsAreEscaped() {
        assertEquals("line\n\"quoted\" 中文", encode("line\n\"quoted\" 中文").getString("data"));
    }
}
