package com.yumg.core.http;

import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.PlatformHandler;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * 轻量的请求追踪 ID（traceId）。
 *
 * <ul>
 *   <li>入口：优先沿用请求头 {@code X-Request-Id}（网关 / 上游传入），没有或不合法时生成 16 位十六进制 ID</li>
 *   <li>出口：写回响应头 {@code X-Request-Id}，错误响应体里也带 {@code traceId} 字段</li>
 *   <li>日志：handler 运行的虚拟线程上，框架已经把 traceId 放进 MDC，业务代码的日志自动带上；
 *       访问日志、错误日志这类在 event loop 上写的日志用 {@link #withMdc}</li>
 * </ul>
 *
 * handler 实现 {@link PlatformHandler}：Vert.x 5 要求平台级 handler 排在 BodyHandler 等之前，普通 handler 放在前面会启动报错。
 */
public final class TraceId {

    public static final String HEADER = "X-Request-Id";
    public static final String MDC_KEY = "traceId";
    static final String CONTEXT_KEY = "traceId";

    /** 只接受常见字符，防止外部传入的值污染日志（换行注入等）。 */
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final HexFormat HEX = HexFormat.of();

    private TraceId() {
    }

    /** 全局 handler，需要挂在所有路由之前。 */
    public static PlatformHandler handler() {
        return ctx -> {
            String incoming = ctx.request().getHeader(HEADER);
            String traceId = incoming != null && VALID.matcher(incoming).matches() ? incoming : generate();
            ctx.put(CONTEXT_KEY, traceId);
            ctx.response().putHeader(HEADER, traceId);
            ctx.next();
        };
    }

    /** 16 位十六进制。 */
    public static String generate() {
        return HEX.toHexDigits(ThreadLocalRandom.current().nextLong());
    }

    /** 当前请求的 traceId，调用下游服务时可以放进 {@code X-Request-Id} 请求头继续传递。 */
    public static String of(RoutingContext ctx) {
        return ctx.get(CONTEXT_KEY);
    }

    /** 当前线程上的 traceId（handler、Service 里可用）；不在请求上下文中时为 null。 */
    public static String current() {
        return MDC.get(MDC_KEY);
    }

    /** 在设置了 traceId 的 MDC 下执行一段代码，结束后恢复。用于 event loop 上的日志（访问日志、错误处理等）。 */
    public static void withMdc(String traceId, Runnable block) {
        if (traceId == null) {
            block.run();
            return;
        }
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, traceId);
        try {
            block.run();
        } finally {
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        }
    }
}
