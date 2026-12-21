package com.yumg.core.json;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.vertx.core.json.jackson.DatabindCodec;

/**
 * Vert.x 全局共用的 Jackson ObjectMapper。
 *
 * <p>统一响应、{@code Requests.bodyAs} 和 {@code JsonObject.mapTo / mapFrom} 都用它，序列化规则一致：
 * <ul>
 *   <li>record 和普通 Java 对象按字段读写；Vert.x 已经注册了 JsonObject / JsonArray / Instant / Buffer 的序列化器</li>
 *   <li>支持 {@code java.time}（LocalDate、OffsetDateTime 等），输出 ISO-8601 字符串而不是时间戳</li>
 *   <li>请求体里多出的字段忽略，不报错，方便接口向后兼容</li>
 * </ul>
 */
public final class JsonSupport {

    private static final ObjectMapper MAPPER = configure(DatabindCodec.mapper());

    private JsonSupport() {
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    private static ObjectMapper configure(ObjectMapper mapper) {
        return mapper
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }
}
