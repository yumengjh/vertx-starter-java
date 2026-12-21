package com.yumg.core.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumg.modules.greeting.GreetingErrorCode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 错误码规范检查。新增模块错误码枚举后，把它加进 {@link #ALL_ERROR_CODES}。
 */
class ErrorCodeTest {

    private static final List<ErrorCode> ALL_ERROR_CODES = Stream.of(
            CommonErrorCode.values(),
            GreetingErrorCode.values())
        .flatMap(Arrays::stream)
        .map(ErrorCode.class::cast)
        .toList();

    @Test
    void errorCodesAreGloballyUnique() {
        List<String> duplicates = ALL_ERROR_CODES.stream()
            .collect(Collectors.groupingBy(ErrorCode::code, Collectors.counting()))
            .entrySet().stream()
            .filter(entry -> entry.getValue() > 1)
            .map(Map.Entry::getKey)
            .toList();
        assertTrue(duplicates.isEmpty(), "Duplicate error codes: " + duplicates);
    }

    @Test
    void errorCodesFollowNamingConvention() {
        Pattern pattern = Pattern.compile("^[A-Z][A-Z0-9_]*$");
        ALL_ERROR_CODES.forEach(error ->
            assertTrue(pattern.matcher(error.code()).matches(), "Invalid error code: " + error.code()));
        assertTrue(ALL_ERROR_CODES.stream().noneMatch(error -> error.code().equals(ApiResponse.OK)),
            "'" + ApiResponse.OK + "' is reserved for success");
    }

    @Test
    void frameworkStatusesMapToCommonCodes() {
        assertEquals(CommonErrorCode.NOT_FOUND, CommonErrorCode.fromStatus(404));
        assertEquals(CommonErrorCode.BAD_REQUEST, CommonErrorCode.fromStatus(418));
        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE, CommonErrorCode.fromStatus(503));
        assertEquals(CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.fromStatus(502));
    }
}
