package com.yumg.modules.greeting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.yumg.core.http.ApiException;
import com.yumg.core.http.CommonErrorCode;
import com.yumg.core.http.FieldError;
import com.yumg.core.http.Page;
import com.yumg.core.http.PageRequest;
import com.yumg.modules.greeting.GreetingDtos.CreateGreetingRequest;
import com.yumg.modules.greeting.GreetingDtos.Greeting;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Service 不依赖 HTTP 和 Vert.x，可以直接做单元测试。
 */
class GreetingServiceTest {

    private final GreetingService service =
        new GreetingService(new InMemoryGreetingRepository(), new GreetingConfig(5, "World"));

    @Test
    void helloFallsBackToConfiguredDefaultName() {
        assertEquals("Hello, World!", service.hello(null).message());
        assertEquals("Hello, World!", service.hello(" ").message());
        assertEquals("Hello, Java!", service.hello("Java").message());
    }

    @Test
    void createRepeatsMessage() {
        Greeting greeting = service.create(new CreateGreetingRequest(" Ann ", 3));

        assertEquals("Hello, Ann! Hello, Ann! Hello, Ann!", greeting.message());
        assertEquals(3, greeting.times());
        assertEquals(greeting, service.get(greeting.id()));
    }

    @Test
    void timesDefaultsToOne() {
        assertEquals(1, new CreateGreetingRequest("Ann", null).times());
        assertEquals("Hello, Ann!", service.create(new CreateGreetingRequest("Ann", null)).message());
    }

    @Test
    void createReportsEveryInvalidField() {
        ApiException error = assertThrows(ApiException.class,
            () -> service.create(new CreateGreetingRequest(" ", 6)));

        assertEquals(CommonErrorCode.VALIDATION_FAILED, error.errorCode());
        assertEquals(
            List.of(new FieldError("name", "must not be blank"), new FieldError("times", "must be between 1 and 5")),
            error.errors());
    }

    @Test
    void listIsPaginatedInCreationOrder() {
        List<Greeting> created = IntStream.rangeClosed(1, 5)
            .mapToObj(i -> service.create(new CreateGreetingRequest("n" + i, null)))
            .toList();

        Page<Greeting> page = service.list(new PageRequest(2, 2));
        assertEquals(created.subList(2, 4), page.items());
        assertEquals(5, page.total());
        assertEquals(3, page.totalPages());
    }

    @Test
    void getUnknownIdIs404() {
        ApiException error = assertThrows(ApiException.class, () -> service.get("missing"));
        assertEquals(GreetingErrorCode.GREETING_NOT_FOUND, error.errorCode());
        assertEquals(404, error.httpStatus());
    }

    @Test
    void deleteUnknownIdIs404() {
        ApiException error = assertThrows(ApiException.class, () -> service.delete("missing"));
        assertEquals(GreetingErrorCode.GREETING_NOT_FOUND, error.errorCode());
    }
}
