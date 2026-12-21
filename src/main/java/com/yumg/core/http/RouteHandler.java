package com.yumg.core.http;

import io.vertx.ext.web.RoutingContext;

/**
 * 有返回值的 handler：返回值作为响应的 {@code data}。一般写成方法引用 {@code this::get}。
 *
 * <p>允许抛出受检异常（如 JDBC 的 SQLException），由全局错误处理转成 500。
 */
@FunctionalInterface
public interface RouteHandler {

    Object handle(RoutingContext ctx) throws Exception;
}
