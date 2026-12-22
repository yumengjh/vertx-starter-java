package com.yumg.core.http;

import static com.yumg.support.TestApp.data;
import static com.yumg.support.TestApp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumg.core.console.StartupConsole;
import com.yumg.support.TestApp;
import io.vertx.core.Future;
import io.vertx.core.VerticleBase;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class RoutesTest {

    /** 记录经过的中间件，handler 里读出来验证执行顺序。 */
    private static Middleware trace(String name) {
        return Middleware.of(name, ctx -> {
            String trail = ctx.get("trail");
            ctx.put("trail", (trail == null ? "" : trail) + name + ">");
        });
    }

    private static final Middleware DENY = Middleware.of("deny", ctx -> {
        throw ApiException.unauthorized();
    });

    private static final Middleware TEAPOT = Middleware.of("teapot",
        ctx -> ctx.response().setStatusCode(418).end("short-circuit"));

    private static final Middleware CACHED = Middleware.of("cached", ctx -> ctx.json(Map.of("from", "middleware")));

    static final class TestController extends Controller {

        TestController() {
            super("/");
        }

        @Override
        protected void routes(Routes routes) {
            // 写在 use 之前，同样会经过 outer：use 对整个作用域生效
            routes.get("/public", ctx -> ctx.json(Map.of("trail", ctx.get("trail"))));
            routes.use(trace("outer"));

            routes.group("/items/:id", trace("inner"), item -> {
                item.get(ctx -> ctx.json(Map.of("id", ctx.path("id"), "trail", ctx.get("trail"))));
                item.group(DENY, denied -> denied.delete(TestController::mustNotRun));
            });
            routes.group(TEAPOT, teapot -> teapot.get("/teapot", TestController::mustNotRun));
            routes.group(CACHED, cached -> cached.get("/cached", TestController::mustNotRun));

            routes.get("/sleep", ctx -> {
                Thread.sleep(200);   // 阻塞调用：只占用这个请求的虚拟线程
                ctx.json(Map.of("slept", true));
            });
            routes.get("/context", this::context);
            routes.get("/await", ctx -> {
                long fired = ctx.routing().vertx().timer(10).map(ignored -> System.nanoTime()).await();
                ctx.json(Map.of("fired", fired > 0));
            });
            routes.post("/void", ctx -> { });
            routes.post("/accepted", ctx -> ctx.status(202).json(Map.of("job", 1)));
            routes.get("/unavailable", ctx -> ctx.error(CommonErrorCode.SERVICE_UNAVAILABLE, "Not yet", Map.of("retry", 5)));
            routes.get("/twice", ctx -> {
                ctx.json(1);
                ctx.json(2);
            });
            routes.get("/boom", ctx -> {
                throw new java.io.IOException("disk on fire");
            });
        }

        private void context(Ctx ctx) {
            Thread thread = Thread.currentThread();
            ctx.json(Map.of(
                "virtual", thread.isVirtual(),
                "thread", thread.getName(),
                "mdcTraceId", String.valueOf(TraceId.current()),
                "traceId", ctx.traceId()));
        }

        private static void mustNotRun(Ctx ctx) {
            throw new IllegalStateException("handler must not run after the chain stopped");
        }
    }

    private List<RouteDefinition> definitions;

    private WebClient start(Vertx vertx) {
        int port = TestApp.freePort();
        RoutesVerticle verticle = new RoutesVerticle(port);
        vertx.deployVerticle(verticle).await();
        definitions = verticle.definitions;
        return TestApp.client(vertx, port);
    }

    @Test
    void groupsNestPathsAndMiddlewareRunsOuterToInner(Vertx vertx) {
        WebClient client = start(vertx);

        HttpResponse<Buffer> item = client.get("/api/items/42").send().await();
        assertEquals(200, item.statusCode());
        assertEquals("42", data(item).getString("id"));
        assertEquals("outer>inner>", data(item).getString("trail"));

        HttpResponse<Buffer> open = client.get("/api/public").send().await();
        assertEquals("outer>", data(open).getString("trail"));
    }

    @Test
    void middlewareRejectsWithErrorCodeAndStopsTheChain(Vertx vertx) {
        WebClient client = start(vertx);

        HttpResponse<Buffer> denied = client.delete("/api/items/42").send().await();
        assertEquals(401, denied.statusCode());
        assertEquals("UNAUTHORIZED", json(denied).getString("code"));

        HttpResponse<Buffer> teapot = client.get("/api/teapot").send().await();
        assertEquals(418, teapot.statusCode());
        assertEquals("short-circuit", teapot.bodyAsString());

        // 中间件调用 ctx.json 也会结束这次请求，handler 不再执行
        HttpResponse<Buffer> cached = client.get("/api/cached").send().await();
        assertEquals(200, cached.statusCode());
        assertEquals("middleware", data(cached).getString("from"));
    }

    @Test
    void routeDefinitionsListMiddlewareInExecutionOrder(Vertx vertx) {
        start(vertx);

        List<String> table = definitions.stream()
            .limit(5)
            .map(route -> route.method() + " " + route.path() + " " + route.middleware())
            .toList();
        assertEquals(List.of(
            "GET /api/public [outer]",
            "GET /api/items/:id [outer, inner]",
            "DELETE /api/items/:id [outer, inner, deny]",
            "GET /api/teapot [outer, teapot]",
            "GET /api/cached [outer, cached]"), table);
        assertTrue(definitions.stream().allMatch(route -> route.controller().equals("TestController")));

        // 启动时的路由表：中间件按路径对齐显示在末尾
        String printed = StartupConsole.routeTable(definitions.subList(0, 4));
        assertTrue(printed.contains("DELETE  /api/items/:id  [outer, inner, deny]"), printed);
        assertTrue(printed.contains("GET     /api/public     [outer]"), printed);
    }

    @Test
    void handlersRunOnVirtualThreadsWithTraceIdInMdc(Vertx vertx) {
        WebClient client = start(vertx);

        HttpResponse<Buffer> response = client.get("/api/context").putHeader(TraceId.HEADER, "trace-abc").send().await();
        assertEquals(true, data(response).getBoolean("virtual"));
        assertTrue(data(response).getString("thread").startsWith("http-"), data(response).encode());
        assertEquals("trace-abc", data(response).getString("traceId"));
        assertEquals("trace-abc", data(response).getString("mdcTraceId"));

        HttpResponse<Buffer> awaited = client.get("/api/await").send().await();
        assertEquals(true, data(awaited).getBoolean("fired"));
    }

    @Test
    void blockingHandlersDoNotBlockEachOther(Vertx vertx) {
        WebClient client = start(vertx);
        int requests = 20;

        long start = System.nanoTime();
        List<Future<HttpResponse<Buffer>>> responses = IntStream.range(0, requests)
            .mapToObj(i -> client.get("/api/sleep").send())
            .toList();
        Future.all(responses).await();
        long millis = (System.nanoTime() - start) / 1_000_000;

        // 20 个各阻塞 200ms 的请求在同一个 event loop 上：并行执行约 200ms，串行要 4 秒。
        assertTrue(millis < 1500, "took " + millis + "ms");
        responses.forEach(response -> assertEquals(200, response.result().statusCode()));
    }

    @Test
    void handlersWithoutJsonRespondWithoutData(Vertx vertx) {
        WebClient client = start(vertx);

        HttpResponse<Buffer> created = client.post("/api/void").send().await();
        assertEquals(201, created.statusCode());
        assertEquals("OK", json(created).getString("code"));
        assertFalse(json(created).containsKey("data"));
    }

    @Test
    void statusAndErrorOverrideTheDefaultResponse(Vertx vertx) {
        WebClient client = start(vertx);

        HttpResponse<Buffer> accepted = client.post("/api/accepted").send().await();
        assertEquals(202, accepted.statusCode());
        assertEquals(1, data(accepted).getInteger("job"));

        HttpResponse<Buffer> unavailable = client.get("/api/unavailable").putHeader(TraceId.HEADER, "u-1").send().await();
        assertEquals(503, unavailable.statusCode());
        assertEquals("SERVICE_UNAVAILABLE", json(unavailable).getString("code"));
        assertEquals("Not yet", json(unavailable).getString("message"));
        assertEquals(5, data(unavailable).getInteger("retry"));
        assertEquals("u-1", json(unavailable).getString("traceId"));
    }

    @Test
    void callingJsonTwiceIsAnError(Vertx vertx) {
        WebClient client = start(vertx);

        HttpResponse<Buffer> response = client.get("/api/twice").send().await();
        assertEquals(500, response.statusCode());
        assertEquals("INTERNAL_ERROR", json(response).getString("code"));
    }

    @Test
    void checkedExceptionsBecomeInternalErrors(Vertx vertx) {
        WebClient client = start(vertx);

        HttpResponse<Buffer> response = client.get("/api/boom").putHeader(TraceId.HEADER, "boom-1").send().await();
        assertEquals(500, response.statusCode());
        assertEquals("INTERNAL_ERROR", json(response).getString("code"));
        assertEquals("boom-1", json(response).getString("traceId"));
        assertNotEquals(true, response.bodyAsString().contains("disk on fire"));
    }

    /** 只挂测试路由和全局错误处理的最小服务。 */
    private static final class RoutesVerticle extends VerticleBase {

        private final int port;
        private List<RouteDefinition> definitions;

        RoutesVerticle(int port) {
            this.port = port;
        }

        @Override
        public Future<?> start() {
            Router router = Router.router(vertx);
            router.route().handler(TraceId.handler());
            definitions = RouteDispatcher.mount(router, "/api", new TestController());
            ErrorHandlers.install(router);
            return vertx.createHttpServer().requestHandler(router).listen(port, "127.0.0.1");
        }
    }
}
