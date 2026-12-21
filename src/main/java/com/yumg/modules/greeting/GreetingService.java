package com.yumg.modules.greeting;

import com.yumg.core.http.ApiException;
import com.yumg.core.http.Page;
import com.yumg.core.http.PageRequest;
import com.yumg.core.http.Validation;
import com.yumg.modules.greeting.GreetingDtos.CreateGreetingRequest;
import com.yumg.modules.greeting.GreetingDtos.Greeting;
import com.yumg.modules.greeting.GreetingDtos.Hello;
import java.util.Collections;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 业务逻辑层：不依赖 HTTP，便于单元测试。
 * 模块全局只有一份，会被多个请求的虚拟线程并行调用，不要在这里保存可变状态。
 */
public final class GreetingService {

    private static final Logger LOG = LoggerFactory.getLogger(GreetingService.class);

    private final GreetingRepository repository;
    private final GreetingConfig config;

    public GreetingService(GreetingRepository repository, GreetingConfig config) {
        this.repository = repository;
        this.config = config;
    }

    public Hello hello(String name) {
        String who = name == null || name.isBlank() ? config.defaultName() : name;
        return new Hello("Hello, " + who + "!");
    }

    public Page<Greeting> list(PageRequest page) {
        return Page.of(repository.findPage(page.offset(), page.size()), page, repository.count());
    }

    public Greeting get(String id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }

    public Greeting create(CreateGreetingRequest request) {
        // 字段校验：所有字段检查完再一起返回，响应里带上每个字段的错误。
        Validation.validate(v -> v
            .check("name", !request.name().isBlank(), "must not be blank")
            .check("times", request.times() >= 1 && request.times() <= config.maxTimes(),
                "must be between 1 and " + config.maxTimes()));

        String message = String.join(" ", Collections.nCopies(request.times(), "Hello, " + request.name().trim() + "!"));
        Greeting greeting = repository.save(message, request.times());
        LOG.info("Created greeting {}", greeting.id());   // 日志会自动带上当前请求的 traceId
        return greeting;
    }

    public void delete(String id) {
        if (!repository.deleteById(id)) {
            throw notFound(id);
        }
    }

    // 业务错误用模块自己的错误码；字段格式问题用 Validation（VALIDATION_FAILED）。
    private static ApiException notFound(String id) {
        return new ApiException(GreetingErrorCode.GREETING_NOT_FOUND, "Greeting " + id + " not found");
    }
}
