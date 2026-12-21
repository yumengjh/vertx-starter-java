package com.yumg.core.http;

import io.vertx.ext.web.RoutingContext;

/**
 * 路由级中间件，类似 NestJS 的 Guard，在 handler 之前执行，用 {@link Routes#use} 或 {@link Routes#group} 挂载。
 *
 * <ul>
 *   <li>和 handler 运行在同一个虚拟线程上，可以直接做阻塞调用（查库、调用鉴权服务），日志自动带 traceId</li>
 *   <li><b>拒绝请求</b>：抛出 {@link ApiException}，比如 {@code throw ApiException.unauthorized()}，由全局错误处理返回统一 JSON</li>
 *   <li><b>传值给 handler</b>：{@code ctx.put("userId", id)}，handler 里 {@code ctx.get("userId")}</li>
 *   <li>也可以自己结束响应（{@code ctx.response().end()}），之后的中间件和 handler 都不会执行</li>
 * </ul>
 *
 * 全局的、与路由无关的处理（traceId、访问日志、跨域等）仍然写成 Vert.x handler，挂在 HttpServerVerticle 里。
 *
 * <pre>{@code
 * Middleware requireToken = Middleware.of("requireToken", ctx -> {
 *     String token = ctx.request().getHeader("Authorization");
 *     if (token == null) throw ApiException.unauthorized();
 *     ctx.put("userId", authService.verify(token));
 * });
 * }</pre>
 */
public final class Middleware {

    /** 中间件的逻辑。允许抛出受检异常。 */
    @FunctionalInterface
    public interface Body {
        void apply(RoutingContext ctx) throws Exception;
    }

    private final String name;
    private final Body body;

    private Middleware(String name, Body body) {
        this.name = name;
        this.body = body;
    }

    /** @param name 显示在启动时的路由表里，方便确认每个接口挂了哪些中间件 */
    public static Middleware of(String name, Body body) {
        return new Middleware(name, body);
    }

    public String name() {
        return name;
    }

    void apply(RoutingContext ctx) throws Exception {
        body.apply(ctx);
    }

    @Override
    public String toString() {
        return "Middleware(" + name + ")";
    }
}
