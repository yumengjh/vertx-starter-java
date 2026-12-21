package com.yumg.core.http;

import io.vertx.core.Context;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import java.util.concurrent.ThreadFactory;
import org.slf4j.MDC;

/**
 * 把声明好的路由注册到 Router，并负责每个请求的线程切换：
 *
 * <ol>
 *   <li>event loop 上：路由匹配后，为这个请求启动一个虚拟线程</li>
 *   <li>虚拟线程上：设置 MDC 里的 traceId，依次执行中间件和 handler，把 {@code ctx.json(...)} 的数据序列化成响应体</li>
 *   <li>回到 event loop：写响应；出错时交给 {@link ErrorHandlers}</li>
 * </ol>
 *
 * 业务代码因此可以写成普通的同步代码、直接调用阻塞 API，event loop 只做网络 I/O，不会被业务逻辑阻塞。
 * 每个请求一个虚拟线程（而不是 Vert.x 的 VIRTUAL_THREAD 部署模式）：同一个 Verticle 里的请求互相独立，
 * 一个请求阻塞等待时，其他请求照常并行执行。
 */
final class RouteDispatcher {

    /** 请求线程命名为 http-N，日志里能和 event loop 线程区分开。 */
    private static final ThreadFactory REQUEST_THREADS = Thread.ofVirtual().name("http-", 0).factory();

    private RouteDispatcher() {
    }

    /** 注册一个控制器的全部路由，返回路由表。 */
    static List<RouteDefinition> mount(Router router, String basePath, Controller controller) {
        return Routes.declare(basePath, controller::routes).stream()
            .map(route -> {
                router.route(route.method(), route.path()).handler(ctx -> dispatch(ctx, route));
                List<String> middleware = route.middleware().stream().map(Middleware::name).toList();
                return new RouteDefinition(route.method(), route.path(), controller.name(), middleware);
            })
            .toList();
    }

    /** 运行在 event loop 上。 */
    private static void dispatch(RoutingContext ctx, Routes.DeclaredRoute route) {
        Routes.markRouteTemplate(ctx, route.path());
        Context eventLoop = ctx.vertx().getOrCreateContext();
        String traceId = TraceId.of(ctx);
        REQUEST_THREADS.newThread(() -> handle(ctx, route, eventLoop, traceId)).start();
    }

    /** 运行在请求自己的虚拟线程上，线程随请求结束，MDC 不需要清理。 */
    private static void handle(RoutingContext routing, Routes.DeclaredRoute route, Context eventLoop, String traceId) {
        if (traceId != null) {
            MDC.put(TraceId.MDC_KEY, traceId);
        }
        Ctx ctx = new Ctx(routing, route.status());
        try {
            for (Middleware middleware : route.middleware()) {
                middleware.apply(ctx);
                if (ctx.finished()) {
                    break;   // 中间件给出了响应或调用了 ctx.routing().fail()，不再往下执行
                }
            }
            if (!ctx.finished()) {
                route.handler().handle(ctx);
            }
            if (routing.response().ended() || routing.failed()) {
                return;   // 自己写了响应，或者已经交给错误处理
            }
            // 在虚拟线程上序列化，event loop 只负责写出。
            Buffer body = ctx.encodeResponse();
            int status = ctx.responseStatus();
            eventLoop.runOnContext(ignored -> ApiResponse.send(routing, status, body));
        } catch (Throwable failure) {
            eventLoop.runOnContext(ignored -> routing.fail(failure));
        }
    }
}
