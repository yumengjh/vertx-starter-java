package com.yumg.core.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumg.core.config.AppConfig;
import com.yumg.core.json.JsonSupport;
import io.vertx.core.json.JsonObject;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * 就绪检查的执行：并行、超时、结果顺序、失败原因。不启动 Vert.x，直接调用 HealthService。
 */
class HealthServiceTest {

    private static final AppConfig CONFIG = AppConfig.from(new JsonObject());

    @Test
    void notRunningIsDownWithoutRunningChecks() {
        AtomicBoolean ran = new AtomicBoolean(false);
        HealthService health = new HealthService(CONFIG, List.of(HealthCheck.of("db", () -> ran.set(true))));

        HealthService.Report report = health.readiness();

        assertEquals(HealthService.DOWN, report.status());
        assertEquals("STARTING", report.state());
        assertTrue(report.checks().isEmpty());
        assertFalse(ran.get());
    }

    @Test
    void checksRunInParallel() {
        HealthService health = running(
            HealthCheck.of("a", () -> Thread.sleep(500)),
            HealthCheck.of("b", () -> Thread.sleep(500)),
            HealthCheck.of("c", () -> Thread.sleep(500)));

        long start = System.nanoTime();
        HealthService.Report report = health.readiness();
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(report.up());
        assertTrue(millis < 1200, "took " + millis + "ms");
    }

    @Test
    void resultsKeepRegistrationOrderAndReportErrors() {
        HealthService health = running(
            HealthCheck.of("db", () -> { }),
            HealthCheck.nonCritical("search", () -> {
                throw new IllegalStateException("connection refused");
            }),
            HealthCheck.nonCritical("cache", () -> {
                throw new IllegalStateException();
            }));

        HealthService.Report report = health.readiness();

        assertEquals(List.of("db", "search", "cache"), List.copyOf(report.checks().keySet()));
        assertEquals(HealthService.UP, report.status(), "non-critical failures don't affect readiness");
        assertEquals(HealthService.UP, report.checks().get("db").status());
        assertNull(report.checks().get("db").error());
        assertEquals("connection refused", report.checks().get("search").error());
        assertEquals("IllegalStateException", report.checks().get("cache").error());
        assertEquals(HealthService.DOWN, report.checks().get("cache").status());
    }

    @Test
    void criticalFailureMakesReportDown() {
        HealthService health = running(HealthCheck.of("db", () -> {
            throw new IOException("db down");
        }));

        HealthService.Report report = health.readiness();

        assertFalse(report.up());
        assertEquals(HealthService.DOWN, report.status());
        assertEquals("RUNNING", report.state());
    }

    @Test
    void hangingCheckTimesOutWithoutBlockingTheOthers() {
        HealthService health = running(
            HealthCheck.of("slow", () -> Thread.sleep(60_000)),
            HealthCheck.of("fast", () -> { }));

        long start = System.nanoTime();
        HealthService.Report report = health.readiness();
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        HealthService.CheckResult slow = report.checks().get("slow");
        assertEquals(HealthService.DOWN, slow.status());
        assertEquals("timed out after 3000ms", slow.error());
        assertTrue(slow.durationMs() >= HealthService.CHECK_TIMEOUT_MILLIS);
        assertEquals(HealthService.UP, report.checks().get("fast").status());
        assertTrue(millis < HealthService.CHECK_TIMEOUT_MILLIS + 1000, "took " + millis + "ms");
    }

    @Test
    void upIsNotSerialized() throws Exception {
        HealthService.Report report = running().readiness();

        JsonObject json = new JsonObject(JsonSupport.mapper().writeValueAsString(report));

        assertEquals(List.of("status", "state", "app", "profile", "startedAt", "checks"), List.copyOf(json.fieldNames()));
    }

    private static HealthService running(HealthCheck... checks) {
        HealthService health = new HealthService(CONFIG, List.of(checks));
        health.markRunning();
        return health;
    }
}
