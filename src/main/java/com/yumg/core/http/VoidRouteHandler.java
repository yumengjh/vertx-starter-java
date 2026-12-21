package com.yumg.core.http;

import io.vertx.ext.web.RoutingContext;

/**
 * 没有返回值的 handler（删除、触发操作等）：响应里没有 {@code data}。一般写成方法引用 {@code this::delete}。
 *
 * <p>和 {@link RouteHandler} 分开声明，是为了让 {@code void} 方法也能直接写方法引用。
 * 注意：路由表里要用方法引用，不要写 lambda，否则编译器无法判断该用哪个接口。
 */
@FunctionalInterface
public interface VoidRouteHandler {

    void handle(RoutingContext ctx) throws Exception;
}
