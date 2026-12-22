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
    protected void routes(Routes routes) {
        // GET /api/v1/greetings/hello?name=xxx
        routes.get("/hello", ctx -> {
            String name = ctx.query("name");
            ctx.json(service.hello(name));
        });

        // GET /api/v1/greetings?page=1&size=20  -> data: {items, page, size, total, totalPages}
        routes.get(ctx -> ctx.json(service.list(ctx.page())));

        // POST /api/v1/greetings  -> 201
        routes.post(ctx -> {
            CreateGreetingRequest request = ctx.body(CreateGreetingRequest.class);
            ctx.json(service.create(request));
        });

        // GET /api/v1/greetings/:id
        routes.get("/:id", ctx -> ctx.json(service.get(ctx.path("id"))));

        // DELETE /api/v1/greetings/:id  -> 不调用 json，响应里没有 data
        routes.delete("/:id", ctx -> service.delete(ctx.path("id")));
    }
}
