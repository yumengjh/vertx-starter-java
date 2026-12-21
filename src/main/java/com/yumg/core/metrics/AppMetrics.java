package com.yumg.core.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;
import io.micrometer.core.instrument.binder.system.UptimeMetrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

/**
 * 应用的 Prometheus 指标，全局一份，所有 HTTP 实例共享。
 *
 * <table>
 *   <caption>指标</caption>
 *   <tr><th>指标</th><th>说明</th></tr>
 *   <tr><td>{@code http_server_requests_seconds}</td>
 *       <td>每个接口的请求数、耗时（count / sum / max / 直方图桶），标签 method、route（路由模板）、status</td></tr>
 *   <tr><td>{@code vertx_eventloop_delay_seconds}</td>
 *       <td>event loop 调度延迟，标签 loop。持续偏高说明有代码阻塞了 event loop，或者 CPU 不够</td></tr>
 *   <tr><td>{@code jvm_*}、{@code process_*}、{@code system_*}</td>
 *       <td>JVM 内存、GC（原生二进制没有）、线程、类加载，进程 CPU、启动时长</td></tr>
 * </table>
 *
 * 所有指标都带 {@code application} 标签（app.name）。业务代码可以用 {@link #registry()} 注册自己的指标。
 */
public final class AppMetrics implements AutoCloseable {

    /** 原生二进制运行时 GraalVM 会设置这个系统属性。 */
    private static final boolean NATIVE_IMAGE = System.getProperty("org.graalvm.nativeimage.imagecode") != null;

    /** 直方图桶：可以用 histogram_quantile 算 p99，也能直接看“多少请求在 100ms 以内”。 */
    private static final Duration[] REQUEST_BUCKETS = millis(5, 10, 25, 50, 100, 250, 500, 1000, 2500, 5000, 10000);
    private static final Duration[] EVENT_LOOP_BUCKETS = millis(1, 5, 10, 25, 50, 100, 250, 500, 1000);

    private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

    /** GC 指标靠 JVM 的 GC 通知，原生二进制（GraalVM native image）不提供，不注册，免得启动时打印警告。 */
    private final JvmGcMetrics gcMetrics = NATIVE_IMAGE ? null : new JvmGcMetrics();

    /** 每个 (method, route, status) 一个 Timer。Micrometer 每次按名字和标签查找都要构建 Meter.Id，这里先缓存。 */
    private final Map<RequestKey, Timer> requestTimers = new ConcurrentHashMap<>();

    private record RequestKey(String method, String route, int status) {
    }

    public AppMetrics(String applicationName) {
        registry.config().commonTags("application", applicationName);
        new JvmMemoryMetrics().bindTo(registry);
        if (gcMetrics != null) {
            gcMetrics.bindTo(registry);
        }
        new JvmThreadMetrics().bindTo(registry);
        new ClassLoaderMetrics().bindTo(registry);
        new ProcessorMetrics().bindTo(registry);
        new UptimeMetrics().bindTo(registry);
    }

    /** 业务代码可以在这里注册自己的指标。 */
    public MeterRegistry registry() {
        return registry;
    }

    /**
     * 记录一个 HTTP 请求。
     *
     * @param route 路由模板（如 {@code /api/v1/greetings/:id}），不是实际路径，避免每个 id 产生一组时间序列
     */
    public void recordRequest(String method, String route, int status, long nanos) {
        requestTimers.computeIfAbsent(new RequestKey(method, route, status), this::requestTimer)
            .record(nanos, TimeUnit.NANOSECONDS);
    }

    /** event loop 调度延迟的 Timer，每个 event loop 一个。 */
    public Timer eventLoopDelay(String loopName) {
        return Timer.builder("vertx.eventloop.delay")
            .description("Delay between when a task was scheduled to run on the event loop and when it actually ran")
            .tag("loop", loopName)
            .serviceLevelObjectives(EVENT_LOOP_BUCKETS)
            .register(registry);
    }

    /** Prometheus 文本格式的全部指标。 */
    public String scrape() {
        return registry.scrape();
    }

    @Override
    public void close() {
        if (gcMetrics != null) {
            gcMetrics.close();
        }
        registry.close();
    }

    private Timer requestTimer(RequestKey key) {
        return Timer.builder("http.server.requests")
            .description("HTTP server requests")
            .tags(Tags.of("method", key.method(), "route", key.route(), "status", String.valueOf(key.status())))
            .serviceLevelObjectives(REQUEST_BUCKETS)
            .register(registry);
    }

    private static Duration[] millis(long... values) {
        return LongStream.of(values).mapToObj(Duration::ofMillis).toArray(Duration[]::new);
    }
}
