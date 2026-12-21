package com.yumg.core.http;

import com.yumg.core.config.AppConfig;
import com.yumg.core.metrics.AppMetrics;
import com.yumg.core.metrics.EventLoopDelayProbe;
import com.yumg.core.metrics.HttpMetricsHandler;
import io.vertx.core.Future;
import io.vertx.core.VerticleBase;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.CompressionConfig;
import io.vertx.ext.web.Route;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.CorsHandler;
import io.vertx.ext.web.handler.ResponseTimeHandler;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * HTTP 服务：装配全局 handler、挂载控制器、统一错误处理。由 MainVerticle 部署，一般不需要改它。
 *
 * <p>部署 {@code http.instances} 个实例，每个实例运行在自己的 event loop 上（多 Reactor），Vert.x 在它们之间分发连接。
 * 所有实例共享同一组控制器，模块和 Service 只有一份（见 docs/modules.md），每个实例只是在自己的 Router 上注册一遍路由。
 * 这个类里的代码都运行在 event loop 上，不能阻塞；业务 handler 由 {@link RouteDispatcher} 交给虚拟线程执行。
 */
public final class HttpServerVerticle extends VerticleBase {

    private static final Logger LOG = LoggerFactory.getLogger(HttpServerVerticle.class);

    private static final long MAX_BODY_BYTES = 1024L * 1024;
    /** 很小的响应压缩后几乎不变小，反而白花 CPU，只压缩超过阈值的。 */
    private static final int COMPRESSION_MIN_BYTES = 1024;

    private final AppConfig appConfig;
    private final List<Controller> controllers;
    private final AppMetrics metrics;
    private final Consumer<List<RouteDefinition>> onRoutes;

    private HttpServer server;
    private EventLoopDelayProbe eventLoopProbe;

    /**
     * @param metrics  指标，{@code metrics.enabled=false} 时为 null
     * @param onRoutes 路由注册完成后的回调，用于打印路由表
     */
    public HttpServerVerticle(
        AppConfig appConfig, List<Controller> controllers, AppMetrics metrics, Consumer<List<RouteDefinition>> onRoutes) {
        this.appConfig = appConfig;
        this.controllers = List.copyOf(controllers);
        this.metrics = metrics;
        this.onRoutes = onRoutes;
    }

    @Override
    public Future<?> start() {
        Router router = createRouter();
        return vertx.createHttpServer(serverOptions(appConfig.http()))
            .requestHandler(router)
            .listen()
            .onSuccess(listening -> {
                server = listening;
                LOG.debug("HTTP server listening on {}:{}", appConfig.http().host(), listening.actualPort());
                // start() 运行在这个 Verticle 的 event loop 上，探针的定时任务也会跑在同一个 event loop 上。
                if (metrics != null) {
                    eventLoopProbe = new EventLoopDelayProbe(vertx, metrics.eventLoopDelay(Thread.currentThread().getName()));
                    eventLoopProbe.start();
                }
            });
    }

    /** 优雅停机：不再接受新连接，等待处理中的请求完成，最多等 http.shutdownTimeoutSeconds 秒，超时后强制关闭。 */
    @Override
    public Future<?> stop() {
        if (eventLoopProbe != null) {
            eventLoopProbe.stop();
        }
        if (server == null) {
            return Future.succeededFuture();
        }
        return server.shutdown(Duration.ofSeconds(appConfig.http().shutdownTimeoutSeconds()));
    }

    static HttpServerOptions serverOptions(AppConfig.Http http) {
        HttpServerOptions options = new HttpServerOptions()
            .setHost(http.host())
            .setPort(http.port())
            .setIdleTimeout(http.idleTimeoutSeconds());
        if (http.compression()) {
            options.setCompression(new CompressionConfig()
                .setCompressionEnabled(true)
                .setContentSizeThreshold(COMPRESSION_MIN_BYTES));
        }
        return options;
    }

    private Router createRouter() {
        Router router = Router.router(vertx);

        // 全局 handler：traceId、访问日志、指标、响应耗时头、跨域、请求体解析。
        // Vert.x 5 会校验顺序：平台类（PlatformHandler）→ 安全策略类（CorsHandler）→ BodyHandler。
        Route global = router.route().handler(TraceId.handler());
        if (appConfig.logging().accessLog()) {
            global.handler(new AccessLogHandler());
        }
        if (metrics != null) {
            global.handler(new HttpMetricsHandler(metrics));
        }
        global.handler(ResponseTimeHandler.create());
        CorsHandler cors = Cors.handler(appConfig.cors());
        if (cors != null) {
            global.handler(cors);
        }
        global.handler(BodyHandler.create(false).setBodyLimit(MAX_BODY_BYTES));

        List<RouteDefinition> definitions = new ArrayList<>();
        for (Controller controller : controllers) {
            String basePath = controller.versioned()
                ? Routes.joinPath(appConfig.http().apiPrefix(), controller.path())
                : Routes.joinPath(controller.path());
            definitions.addAll(RouteDispatcher.mount(router, basePath, controller));
        }

        ErrorHandlers.install(router);
        onRoutes.accept(List.copyOf(definitions));
        return router;
    }
}
