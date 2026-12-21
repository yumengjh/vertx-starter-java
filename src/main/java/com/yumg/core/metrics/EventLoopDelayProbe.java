package com.yumg.core.metrics;

import io.micrometer.core.instrument.Timer;
import io.vertx.core.Vertx;
import java.util.concurrent.TimeUnit;

/**
 * 测量 event loop 的调度延迟：每隔 {@code intervalMs} 在 event loop 上安排一个定时任务，记录它比预定时间晚了多久。
 *
 * <p>event loop 空闲时延迟接近 0；有代码阻塞了 event loop（同步 I/O、大计算、锁）或者 CPU 不够时，延迟会明显上升，
 * 所有请求的延迟都会跟着上升。这是 Vert.x 应用最重要的健康指标之一。
 *
 * <p>必须在 Verticle 的 start 里调用 {@link #start}，定时任务才会跑在这个 Verticle 的 event loop 上。
 * start、stop 和定时任务都在同一个 event loop 上执行，不需要同步。
 */
public final class EventLoopDelayProbe {

    public static final long DEFAULT_INTERVAL_MS = 100;

    private final Vertx vertx;
    private final Timer timer;
    private final long intervalMs;

    private long timerId = -1;
    private boolean stopped;

    public EventLoopDelayProbe(Vertx vertx, Timer timer) {
        this(vertx, timer, DEFAULT_INTERVAL_MS);
    }

    public EventLoopDelayProbe(Vertx vertx, Timer timer, long intervalMs) {
        this.vertx = vertx;
        this.timer = timer;
        this.intervalMs = intervalMs;
    }

    public void start() {
        schedule();
    }

    public void stop() {
        stopped = true;
        vertx.cancelTimer(timerId);
    }

    private void schedule() {
        long dueAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(intervalMs);
        timerId = vertx.setTimer(intervalMs, id -> fire(dueAt));
    }

    private void fire(long dueAt) {
        timer.record(Math.max(0, System.nanoTime() - dueAt), TimeUnit.NANOSECONDS);
        if (!stopped) {
            schedule();
        }
    }
}
