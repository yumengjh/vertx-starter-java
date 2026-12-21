package com.yumg.modules.greeting;

import com.yumg.core.http.Controller;
import com.yumg.core.http.Routes;
import com.yumg.modules.greeting.GreetingDtos.CreateGreetingRequest;

/**
 * /api/v1/greetings 下的所有路由都在这里。
 * Controller 只负责解析请求、调用 Service，业务逻辑放在 Service 里。
 */
public final class GreetingController extends Controller {

    private final GreetingService service;

    public GreetingController(GreetingService service) {
        super("/greetings");
        this.service = service;
    }

    @Override
    protected void routes(Routes r) {
        // GET /api/v1/greetings/hello?name=xxx
        r.get("/hello", ctx -> ctx.json(service.hello(ctx.query("name"))));

        // GET /api/v1/greetings?page=1&size=20  -> data: {items, page, size, total, totalPages}
        r.get(ctx -> ctx.json(service.list(ctx.page())));

        // POST /api/v1/greetings  -> 201
        r.post(ctx -> ctx.json(service.create(ctx.body(CreateGreetingRequest.class))));

        // 同一资源的路由放在一个分组里；需要鉴权等中间件时：r.group("/:id", requireToken, id -> { ... })
        r.group("/:id", id -> {
            // GET /api/v1/greetings/:id
            id.get(ctx -> ctx.json(service.get(ctx.path("id"))));

            // DELETE /api/v1/greetings/:id  -> 不调用 json，响应里没有 data
            id.delete(ctx -> service.delete(ctx.path("id")));
        });
    }
}
