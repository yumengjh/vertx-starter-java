package com.yumg;

import com.yumg.core.config.ConfigException;
import com.yumg.core.logging.LoggingSetup;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 程序入口：创建 Vertx 实例，部署 {@link MainVerticle}，并注册优雅停机。
 *
 * <p>收到 SIGTERM / SIGINT 时：标记为未就绪 → 停止 HTTP 服务并等待处理中的请求 → 逆序停止模块 → 写完剩余日志后退出。
 */
public final class Application {

    private static final Logger LOG = LoggerFactory.getLogger(Application.class);

    /** 比 HTTP 的等待时间多留一些，给模块的 stop 用。 */
    private static final int MODULE_STOP_GRACE_SECONDS = 10;

    private Application() {
    }

    public static void main(String[] args) {
        // Linux 上优先使用 Netty 的 epoll 原生传输：比 JDK NIO 少一层封装、产生的垃圾更少，还支持 SO_REUSEPORT 等选项。
        // 其他系统（macOS、Windows，只用于开发）没有带原生库，直接用 NIO；epoll 加载失败时 Vert.x 也会自动退回 NIO。
        // 启动信息的 Transport 一行显示实际使用的传输，退回 NIO 时带上原因。
        Vertx vertx = Vertx.builder()
            .with(new VertxOptions().setPreferNativeTransport(true))
            .build();
        MainVerticle main = new MainVerticle();
        AtomicBoolean startupFailed = new AtomicBoolean(false);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (!startupFailed.get()) {
                shutdown(vertx, main);
            }
        }, "vertx-shutdown"));

        // 等待启动完成再返回：MainVerticle 运行在虚拟线程上（守护线程），main 提前返回时 JVM 会直接退出。
        // 启动成功后，HTTP 服务的 event loop 线程会让进程一直运行。
        try {
            vertx.deployVerticle(main, MainVerticle.deploymentOptions()).await();
        } catch (Exception failure) {
            startupFailed.set(true);
            if (failure instanceof ConfigException) {
                // 配置错误只输出问题列表，不打印堆栈。
                LOG.error("Application failed to start. {}", failure.getMessage());
            } else {
                LOG.error("Application failed to start", failure);
            }
            vertx.close().await();
            LoggingSetup.shutdown();
            System.exit(1);
        }
    }

    private static void shutdown(Vertx vertx, MainVerticle main) {
        LOG.info("Shutting down...");
        main.beginShutdown();
        int timeout = main.shutdownTimeoutSeconds() + MODULE_STOP_GRACE_SECONDS;
        try {
            vertx.close().toCompletionStage().toCompletableFuture().get(timeout, TimeUnit.SECONDS);
            LOG.info("Bye.");
        } catch (Exception e) {
            LOG.warn("Vert.x did not close cleanly within {}s", timeout, e);
        }
        LoggingSetup.shutdown();
    }
}
