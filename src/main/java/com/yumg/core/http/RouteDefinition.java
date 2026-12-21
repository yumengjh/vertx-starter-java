package com.yumg.core.http;

import io.vertx.core.http.HttpMethod;
import java.util.List;

/**
 * 一条已注册的路由，用于启动时打印路由表。
 *
 * @param middleware 这条路由经过的中间件名称，按执行顺序
 */
public record RouteDefinition(HttpMethod method, String path, String controller, List<String> middleware) {

    public RouteDefinition {
        middleware = List.copyOf(middleware);
    }
}
