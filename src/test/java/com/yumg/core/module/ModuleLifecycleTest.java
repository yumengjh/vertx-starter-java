package com.yumg.core.module;

import static com.yumg.support.TestApp.data;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.yumg.MainVerticle;
import com.yumg.core.http.Controller;
import com.yumg.core.http.Routes;
import com.yumg.support.TestApp;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.junit5.VertxExtension;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * 模块生命周期：全局只创建一次、按顺序启动、停机时先等处理中的请求再逆序停止。
 */
@ExtendWith(VertxExtension.class)
class ModuleLifecycleTest {

    private final List<String> events = Collections.synchronizedList(new ArrayList<>());

    /** 记录 start / stop 的模块，可以让它启动失败。 */
    private final class Recording implements AppModule {

        private final String name;
        private final boolean failOnStart;

        Recording(String name) {
            this(name, false);
        }

        Recording(String name, boolean failOnStart) {
            this.name = name;
            this.failOnStart = failOnStart;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void start() {
            events.add(name + ".start");
            if (failOnStart) {
                throw new IllegalStateException(name + " failed to start");
            }
        }

        @Override
        public void stop() {
            events.add(name + ".stop");
        }
    }

    /** 带一个慢接口的模块，用来验证停机时会等处理中的请求完成。 */
    private final class Slow implements AppModule {

        @Override
        public List<Controller> controllers() {
            return List.of(new SlowController());
        }

        @Override
        public void stop() {
            events.add("slow.stop");
        }
    }

    private final class SlowController extends Controller {

        SlowController() {
            super("/slow");
        }

        @Override
        protected void routes(Routes routes) {
            routes.get(this::slow);
        }

        private Map<String, String> slow(RoutingContext ctx) throws InterruptedException {
            Thread.sleep(500);   // 阻塞调用：只占用这个请求的虚拟线程
            events.add("request.done");
            return Map.of("result", "done");
        }
    }

    private static MainVerticle app(Supplier<List<AppModule>> modules) {
        return new MainVerticle(ctx -> modules.get(), List.of());
    }

    @Test
    void modulesAreCreatedAndStartedOnceRegardlessOfHttpInstances(Vertx vertx) {
        AtomicInteger created = new AtomicInteger();
        TestApp.Running running = TestApp.deploy(
            vertx,
            new JsonObject().put("http", new JsonObject().put("instances", 3)),
            app(() -> {
                created.incrementAndGet();
                return List.of(new Recording("a"), new Recording("b"));
            }));

        assertEquals(1, created.get());
        assertEquals(List.of("a.start", "b.start"), events);
        for (int i = 0; i < 6; i++) {
            assertEquals(200, running.client().get("/health/live").send().await().statusCode());
        }

        vertx.undeploy(running.deploymentId()).await();
        assertEquals(List.of("a.start", "b.start", "b.stop", "a.stop"), events);
    }

    @Test
    void failedStartStopsTheModulesAlreadyStarted(Vertx vertx) {
        MainVerticle main = app(() -> List.of(new Recording("a"), new Recording("b", true), new Recording("c")));

        assertThrows(Exception.class, () -> TestApp.deploy(vertx, new JsonObject(), main));
        // b 启动失败，没有算作已启动；c 没有执行。只有 a 需要停止。
        assertEquals(List.of("a.start", "b.start", "a.stop"), events);
    }

    @Test
    void shutdownWaitsForInFlightRequestsBeforeStoppingModules(Vertx vertx) throws InterruptedException {
        TestApp.Running running = TestApp.deploy(vertx, new JsonObject(), app(() -> List.of(new Slow())));

        Future<HttpResponse<Buffer>> inFlight = running.client().get("/api/v1/slow").send();
        Thread.sleep(100);   // 确保请求已经在处理中
        vertx.undeploy(running.deploymentId()).await();

        HttpResponse<Buffer> response = inFlight.await();
        assertEquals(200, response.statusCode());
        assertEquals("done", data(response).getString("result"));
        assertEquals(List.of("request.done", "slow.stop"), events);
        assertThrows(Exception.class, () -> running.client().get("/health/live").send().await(), "server should be closed");
    }
}
