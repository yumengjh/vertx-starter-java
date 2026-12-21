package com.yumg.core.health;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.yumg.core.config.AppConfig;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 应用的运行状态和健康检查。
 *
 * <ul>
 *   <li><b>存活</b>（liveness）：进程能响应就算存活，不检查外部依赖，避免数据库抖动导致容器被反复重启</li>
 *   <li><b>就绪</b>（readiness）：应用处于 RUNNING 状态，并且所有 critical 检查通过，才可以接收流量</li>
 * </ul>
 */
public final class HealthService {

    public static final String UP = "UP";
    public static final String DOWN = "DOWN";
    public static final long CHECK_TIMEOUT_MILLIS = 3_000;

    private static final String TIMEOUT_ERROR = "timed out after " + CHECK_TIMEOUT_MILLIS + "ms";

    /** 每个检查一个虚拟线程，命名为 health-check-N，日志里能看出来。 */
    private static final ExecutorService CHECK_THREADS =
        Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("health-check-", 0).factory());

    public enum State { STARTING, RUNNING, STOPPING }

    /**
     * 一个检查的结果。
     *
     * @param error 失败原因，健康时为 null
     */
    public record CheckResult(String status, boolean critical, long durationMs, String error) {
    }

    /**
     * 就绪检查的报告。
     *
     * @param checks 每个检查的结果，按检查注册的顺序
     */
    public record Report(
        String status, String state, String app, String profile, String startedAt, Map<String, CheckResult> checks) {

        @JsonIgnore
        public boolean up() {
            return status.equals(UP);
        }
    }

    private final AppConfig config;
    private final List<HealthCheck> checks;
    private final Instant startedAt = Instant.now();

    /** 启动完成后为 RUNNING；收到停机信号后立即变为 STOPPING，就绪检查随之返回 503。 */
    private volatile State state = State.STARTING;

    public HealthService(AppConfig config, List<HealthCheck> checks) {
        this.config = config;
        this.checks = List.copyOf(checks);
    }

    public State state() {
        return state;
    }

    public void markRunning() {
        state = State.RUNNING;
    }

    public void markStopping() {
        state = State.STOPPING;
    }

    /**
     * 并行执行所有检查，阻塞到全部完成或超时，在请求的虚拟线程上调用。
     * 非 RUNNING 状态下不执行检查，直接返回 DOWN。
     */
    public Report readiness() {
        State current = state;
        if (current != State.RUNNING) {
            return report(DOWN, current, Map.of());
        }
        Map<String, CheckResult> results = runChecks();
        boolean healthy = results.values().stream().noneMatch(result -> result.critical() && result.status().equals(DOWN));
        return report(healthy ? UP : DOWN, current, results);
    }

    /** 先启动全部检查，再按注册顺序收集结果。 */
    private Map<String, CheckResult> runChecks() {
        Map<String, CompletableFuture<CheckResult>> running = new LinkedHashMap<>();
        for (HealthCheck check : checks) {
            running.put(check.name(), runAsync(check));
        }
        Map<String, CheckResult> results = new LinkedHashMap<>();
        running.forEach((name, result) -> results.put(name, result.join()));
        return Collections.unmodifiableMap(results);
    }

    /**
     * 在新的虚拟线程上执行一个检查，最多等 {@link #CHECK_TIMEOUT_MILLIS} 毫秒。
     * 超时后直接给出结果，不再等待；检查本身的线程可能还在运行，结束后自行退出。
     */
    private CompletableFuture<CheckResult> runAsync(HealthCheck check) {
        long start = System.nanoTime();
        return CompletableFuture.supplyAsync(() -> errorOf(check), CHECK_THREADS)
            .completeOnTimeout(TIMEOUT_ERROR, CHECK_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .thenApply(error -> result(check, error, start));
    }

    /** 执行检查，返回失败原因；健康时返回 null。 */
    private static String errorOf(HealthCheck check) {
        try {
            check.run();
            return null;
        } catch (Exception e) {
            return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        }
    }

    private static CheckResult result(HealthCheck check, String error, long startNanos) {
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        return new CheckResult(error == null ? UP : DOWN, check.critical(), millis, error);
    }

    private Report report(String status, State state, Map<String, CheckResult> checks) {
        return new Report(status, state.name(), config.name(), config.profile(), startedAt.toString(), checks);
    }
}
