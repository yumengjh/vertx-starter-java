package com.yumg;

import com.yumg.core.config.AppConfig;
import com.yumg.core.config.ConfigLoader;
import com.yumg.core.config.ConfigSection;
import com.yumg.core.config.ResolvedConfig;
import com.yumg.core.console.Ansi;
import com.yumg.core.console.StartupConsole;
import com.yumg.core.health.HealthCheck;
import com.yumg.core.health.HealthController;
import com.yumg.core.health.HealthService;
import com.yumg.core.http.Controller;
import com.yumg.core.http.HttpServerVerticle;
import com.yumg.core.logging.LoggingSetup;
import com.yumg.core.metrics.AppMetrics;
import com.yumg.core.metrics.MetricsController;
import com.yumg.core.module.AppModule;
import com.yumg.core.module.ModuleContext;
import com.yumg.modules.AppModules;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.ThreadingModel;
import io.vertx.core.VerticleBase;
import io.vertx.core.transport.Transport;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 根 Verticle，负责整个应用的生命周期：
 *
 * <p>启动：加载并校验配置 → 创建模块（全局一次）→ 按顺序 start → 部署 http.instances 个 HttpServerVerticle → 标记就绪
 *
 * <p>停机：标记为未就绪（/health/ready 返回 503）→ 停止 HTTP 服务并等待处理中的请求完成 → 逆序 stop 模块
 *
 * <p>以 {@link ThreadingModel#VIRTUAL_THREAD} 部署（见 {@link #deploymentOptions}），start / stop 运行在虚拟线程上，
 * 可以用 {@code future.await()} 写成顺序代码，模块的 start / stop 也可以直接阻塞。
 * 构造参数默认使用 {@link AppModules}，测试里可以传入自定义的模块。
 */
public final class MainVerticle extends VerticleBase {

    private static final Logger LOG = LoggerFactory.getLogger(MainVerticle.class);

    private final Function<ModuleContext, List<AppModule>> moduleFactory;
    private final List<ConfigSection<?>> configSections;

    private final List<AppModule> startedModules = new ArrayList<>();
    private String httpDeploymentId;
    private HealthService health;
    private AppMetrics metrics;

    /** 停机时等待处理中请求的时间，启动后按配置更新，供 Application 的停机钩子使用。 */
    private volatile int shutdownTimeoutSeconds = 30;

    public MainVerticle() {
        this(AppModules::create, AppModules.CONFIG_SECTIONS);
    }

    public MainVerticle(Function<ModuleContext, List<AppModule>> moduleFactory, List<ConfigSection<?>> configSections) {
        this.moduleFactory = moduleFactory;
        this.configSections = List.copyOf(configSections);
    }

    /** 部署 MainVerticle 时必须使用的选项。{@code config} 优先级最高，测试里用它覆盖端口等配置。 */
    public static DeploymentOptions deploymentOptions() {
        return new DeploymentOptions().setThreadingModel(ThreadingModel.VIRTUAL_THREAD);
    }

    public int shutdownTimeoutSeconds() {
        return shutdownTimeoutSeconds;
    }

    @Override
    public Future<?> start() throws Exception {
        ConfigLoader.LoadedConfig loaded = ConfigLoader.load(vertx, config());
        // 框架配置和所有模块配置一起校验，有错误时抛出 ConfigException，列出全部问题。
        ResolvedConfig resolved = ResolvedConfig.resolve(loaded.json(), configSections);
        AppConfig appConfig = resolved.app();
        shutdownTimeoutSeconds = appConfig.http().shutdownTimeoutSeconds();
        applyConsoleAndLogging(appConfig);

        if (appConfig.console().banner() && !appConfig.logging().json()) {
            StartupConsole.printBanner();
        }
        LOG.info(StartupConsole.configTable(loaded.entries()));

        try {
            List<AppModule> modules = moduleFactory.apply(new ModuleContext(vertx, resolved));
            for (AppModule module : modules) {
                module.start();
                startedModules.add(module);
            }

            List<HealthCheck> checks = modules.stream().flatMap(module -> module.healthChecks().stream()).toList();
            health = new HealthService(appConfig, checks);
            metrics = appConfig.metrics().enabled() ? new AppMetrics(appConfig.name()) : null;
            List<Controller> controllers = controllers(appConfig, modules);

            deployHttpServers(appConfig, controllers);

            health.markRunning();
            long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
            List<String> moduleNames = modules.stream().map(AppModule::name).toList();
            LOG.info(StartupConsole.readySummary(appConfig, moduleNames, loaded.sources(), transportName(), uptime));
        } catch (Exception e) {
            // 启动失败时释放已经启动的模块，不留下半启动的状态。
            stopModules();
            closeMetrics();
            throw e;
        }
        return Future.succeededFuture();
    }

    /**
     * 停机第一步：标记为未就绪，负载均衡探测到 /health/ready 返回 503 后停止转发新请求。
     * Application 的停机钩子会在关闭 Vert.x 之前调用它。
     */
    public void beginShutdown() {
        HealthService current = health;
        if (current != null) {
            current.markStopping();
        }
    }

    @Override
    public Future<?> stop() {
        beginShutdown();
        // 先停止 HTTP 服务：不再接受新连接，等待处理中的请求完成（最多 http.shutdownTimeoutSeconds 秒）。
        // Vert.x 关闭时可能已经先停止了子 Verticle，这时 undeploy 会失败，忽略即可。
        if (httpDeploymentId != null) {
            try {
                vertx.undeploy(httpDeploymentId).await();
            } catch (Exception ignored) {
                // 已经被 Vert.x 停止
            }
        }
        stopModules();
        closeMetrics();
        return Future.succeededFuture();
    }

    private List<Controller> controllers(AppConfig appConfig, List<AppModule> modules) {
        List<Controller> controllers = new ArrayList<>();
        controllers.add(new HealthController(health));
        if (metrics != null) {
            controllers.add(new MetricsController(metrics, appConfig.metrics().path()));
        }
        modules.forEach(module -> controllers.addAll(module.controllers()));
        return controllers;
    }

    /** 每个 HTTP 实例共享同一组控制器（以及背后的 Service），各自在自己的 event loop 上处理请求。 */
    private void deployHttpServers(AppConfig appConfig, List<Controller> controllers) {
        AtomicBoolean routeTablePrinted = new AtomicBoolean(false);
        DeploymentOptions options = new DeploymentOptions().setInstances(appConfig.http().instances());
        httpDeploymentId = vertx.deployVerticle(
            () -> new HttpServerVerticle(appConfig, controllers, metrics, routes -> {
                if (routeTablePrinted.compareAndSet(false, true)) {
                    LOG.info(StartupConsole.routeTable(routes));
                }
            }),
            options
        ).await();
    }

    /** 实际使用的网络传输：epoll 或 JDK NIO，epoll 加载失败时带上原因。 */
    private String transportName() {
        if (vertx.isNativeTransportEnabled()) {
            Transport transport = Transport.nativeTransport();
            return transport != null ? transport.name() : "native";
        }
        Throwable cause = vertx.unavailableNativeTransportCause();
        if (cause == null) {
            return "nio";
        }
        String reason = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
        return "nio (native unavailable: " + reason + ")";
    }

    private void stopModules() {
        for (AppModule module : startedModules.reversed()) {
            try {
                module.stop();
            } catch (Exception e) {
                LOG.warn("Failed to stop module {}", module.name(), e);
            }
        }
        startedModules.clear();
    }

    private void closeMetrics() {
        if (metrics != null) {
            metrics.close();
            metrics = null;
        }
    }

    /** 控制台颜色和日志格式、级别需要在配置加载后才能生效，这之前的输出按默认值（auto / text / INFO）。 */
    private static void applyConsoleAndLogging(AppConfig config) {
        // JSON 日志里不能混入 ANSI 颜色码。
        Ansi.setMode(config.logging().json()
            ? Ansi.Mode.NEVER
            : Ansi.Mode.valueOf(config.console().color().toUpperCase(Locale.ROOT)));
        LoggingSetup.apply(config.logging());
    }
}
