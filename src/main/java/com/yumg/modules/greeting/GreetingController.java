package com.yumg.modules.greeting;

import static com.yumg.core.http.Requests.bodyAs;
import static com.yumg.core.http.Requests.pageRequest;
import static com.yumg.core.http.Requests.queryParam;
import static com.yumg.core.http.Requests.requirePathParam;

import com.yumg.core.http.Controller;
import com.yumg.core.http.Page;
import com.yumg.core.http.Routes;
import com.yumg.modules.greeting.GreetingDtos.CreateGreetingRequest;
import com.yumg.modules.greeting.GreetingDtos.Greeting;
import com.yumg.modules.greeting.GreetingDtos.Hello;
import io.vertx.ext.web.RoutingContext;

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
        routes.get("/hello", this::hello);   // GET    /api/v1/greetings/hello?name=xxx
        routes.get(this::list);              // GET    /api/v1/greetings?page=1&size=20  -> data: {items, page, size, total, totalPages}
        routes.post(this::create);           // POST   /api/v1/greetings  -> 201

        // 同一资源的路由放在一个分组里；需要鉴权等中间件时：routes.group("/:id", requireToken, id -> { ... })
        routes.group("/:id", id -> {
            id.get(this::get);               // GET    /api/v1/greetings/:id
            id.delete(this::delete);         // DELETE /api/v1/greetings/:id
        });
    }

    private Hello hello(RoutingContext ctx) {
        return service.hello(queryParam(ctx, "name"));
    }

    private Page<Greeting> list(RoutingContext ctx) {
        return service.list(pageRequest(ctx));
    }

    private Greeting create(RoutingContext ctx) {
        return service.create(bodyAs(ctx, CreateGreetingRequest.class));
    }

    private Greeting get(RoutingContext ctx) {
        return service.get(requirePathParam(ctx, "id"));
    }

    private void delete(RoutingContext ctx) {
        service.delete(requirePathParam(ctx, "id"));
    }
}
