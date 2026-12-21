package com.yumg.core.http;

/**
 * 路由的处理函数：{@code ctx -> ctx.json(service.get(ctx.path("id")))}。
 *
 * <p>运行在请求自己的虚拟线程上，可以直接调用阻塞 API；允许抛出受检异常（如 JDBC 的 SQLException），
 * 由全局错误处理转成 500。逻辑较多时可以抽成方法，写成方法引用 {@code this::create}。
 */
@FunctionalInterface
public interface RouteHandler {

    void handle(Ctx ctx) throws Exception;
}
