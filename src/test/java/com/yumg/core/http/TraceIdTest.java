package com.yumg.core.http;

import static com.yumg.support.TestApp.data;
import static com.yumg.support.TestApp.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumg.support.TestApp;
import io.vertx.core.Future;
import io.vertx.core.VerticleBase;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.junit5.VertxExtension;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(VertxExtension.class)
class TraceIdTest {

    private static final String GENERATED = "[0-9a-f]{16}";

    @Test
    void generatesTraceIdAndReturnsItInHeader(Vertx vertx) {
        WebClient client = TestApp.start(vertx);

        String first = client.get("/health").send().await().getHeader(TraceId.HEADER);
        String second = client.get("/health").send().await().getHeader(TraceId.HEADER);

        assertTrue(String.valueOf(first).matches(GENERATED), "unexpected trace id: " + first);
        assertNotEquals(first, second);
    }

    @Test
    void reusesValidIncomingTraceIdAndRejectsUnsafeOnes(Vertx vertx) {
        WebClient client = TestApp.start(vertx);

        HttpResponse<Buffer> reused = client.get("/health").putHeader(TraceId.HEADER, "gateway-abc.123").send().await();
        assertEquals("gateway-abc.123", reused.getHeader(TraceId.HEADER));

        HttpResponse<Buffer> unsafe = client.get("/health").putHeader(TraceId.HEADER, "bad id; drop").send().await();
        assertTrue(String.valueOf(unsafe.getHeader(TraceId.HEADER)).matches(GENERATED));
    }

    @Test
    void errorBodyContainsTraceId(Vertx vertx) {
        WebClient client = TestApp.start(vertx);

        HttpResponse<Buffer> response = client.get("/nope").putHeader(TraceId.HEADER, "trace-404").send().await();

        assertEquals(404, response.statusCode());
        assertEquals("trace-404", json(response).getString("traceId"));
    }

    /**
     * 并发请求在 handler 中阻塞等待（虚拟线程挂起）再恢复后，MDC 里的 traceId 仍然是各自请求的，不会串。
     */
    @Test
    void mdcTraceIdSurvivesAwaitUnderConcurrency(Vertx vertx) {
        int port = TestApp.freePort();
        vertx.deployVerticle(new ProbeVerticle(port)).await();
        WebClient client = TestApp.client(vertx, port);

        List<String> ids = IntStream.rangeClosed(1, 50).mapToObj(i -> "req-" + i).toList();
        List<Future<HttpResponse<Buffer>>> responses = ids.stream()
            .map(id -> client.get("/probe").putHeader(TraceId.HEADER, id).send())
            .toList();
        Future.all(responses).await();

        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            HttpResponse<Buffer> response = responses.get(i).result();
            assertEquals(id, data(response).getString("before"));
            assertEquals(id, data(response).getString("after"));
            assertEquals(id, data(response).getString("context"));
        }
    }

    /** 只用于测试的控制器：在等待前后各读一次 MDC。 */
    static final class ProbeController extends Controller {

        ProbeController() {
            super("/");
        }

        @Override
        protected void routes(Routes routes) {
            routes.get("/probe", this::probe);
        }

        private Map<String, Object> probe(RoutingContext ctx) {
            String before = TraceId.current();
            ctx.vertx().timer(ThreadLocalRandom.current().nextLong(1, 30)).await();
            return Map.of("before", before, "after", TraceId.current(), "context", TraceId.of(ctx));
        }
    }

    /** 只挂 traceId 和探针路由的最小服务。 */
    private static final class ProbeVerticle extends VerticleBase {

        private final int port;

        ProbeVerticle(int port) {
            this.port = port;
        }

        @Override
        public Future<?> start() {
            Router router = Router.router(vertx);
            router.route().handler(TraceId.handler());
            RouteDispatcher.mount(router, "/", new ProbeController());
            ErrorHandlers.install(router);
            return vertx.createHttpServer().requestHandler(router).listen(port, "127.0.0.1");
        }
    }
}
