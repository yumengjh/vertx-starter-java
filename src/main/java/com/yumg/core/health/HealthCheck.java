package com.yumg.core.health;

/**
 * 模块提供的健康检查，通过 {@code AppModule.healthChecks()} 暴露，由 {@code /health/ready} 统一执行。
 *
 * <pre>{@code
 * @Override
 * public List<HealthCheck> healthChecks() {
 *     return List.of(
 *         HealthCheck.of("database", () -> pool.query("SELECT 1").execute().await()),
 *         HealthCheck.nonCritical("search", searchClient::ping));
 * }
 * }</pre>
 *
 * <ul>
 *   <li>检查函数正常返回表示健康，抛出任何异常表示不健康，异常消息会出现在返回结果里</li>
 *   <li>每个检查运行在自己的虚拟线程上，可以直接阻塞；最多执行 {@link HealthService#CHECK_TIMEOUT_MILLIS} 毫秒，超时算不健康</li>
 *   <li>critical 的检查失败时，就绪检查返回 503，负载均衡会停止转发流量；
 *       {@link #nonCritical} 的检查失败时只在结果里标记 DOWN，不影响整体状态（适合可降级的依赖）</li>
 * </ul>
 */
public final class HealthCheck {

    /** 检查逻辑，允许抛出受检异常。 */
    @FunctionalInterface
    public interface Check {
        void run() throws Exception;
    }

    private final String name;
    private final boolean critical;
    private final Check check;

    private HealthCheck(String name, boolean critical, Check check) {
        this.name = name;
        this.critical = critical;
        this.check = check;
    }

    /** 关键依赖：失败时就绪检查返回 503。 */
    public static HealthCheck of(String name, Check check) {
        return new HealthCheck(name, true, check);
    }

    /** 可降级的依赖：失败时只标记 DOWN，不影响整体状态。 */
    public static HealthCheck nonCritical(String name, Check check) {
        return new HealthCheck(name, false, check);
    }

    public String name() {
        return name;
    }

    public boolean critical() {
        return critical;
    }

    public void run() throws Exception {
        check.run();
    }
}
