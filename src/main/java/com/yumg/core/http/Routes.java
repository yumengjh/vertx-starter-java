package com.yumg.core.http;

import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * 路由声明，在 {@link Controller#routes} 里使用，写法和 Vert.x 官方示例的 {@code router.get(path).handler(ctx -> ...)} 一致：
 *
 * <pre>{@code
 * routes.get("/hello", ctx -> {
 *     String name = ctx.query("name");
 *     ctx.json(service.hello(name));
 * });
 * routes.get("/:id", ctx -> ctx.json(service.get(ctx.path("id"))));
 * routes.delete("/:id", ctx -> service.delete(ctx.path("id")));
 *
 * // 给一组路由挂中间件
 * routes.group("/admin", requireAdmin, admin -> {
 *     admin.get("/stats", ctx -> ctx.json(stats.summary()));
 * });
 * }</pre>
 *
 * <ul>
 *   <li>{@code get / post / put / patch / delete}：声明一条路由，路径可省略（即控制器或分组自身的路径）</li>
 *   <li>{@link #group}：分组，路径和中间件逐层继承，可以任意嵌套</li>
 *   <li>{@link #use}：给当前作用域（控制器或分组）里的<b>所有</b>路由加中间件，写在路由前后都一样</li>
 *   <li>中间件按"外层 → 内层、声明顺序"执行，全部通过后才执行 handler</li>
 * </ul>
 *
 * 默认状态码：POST 为 201，其他为 200，handler 里可以用 {@code ctx.status(...)} 修改。
 * 和 Vert.x 一样，静态路径要写在同级的参数路径之前，比如 {@code /hello} 要在 {@code /:id} 之前。
 * handler 逻辑较多时抽成私有方法，写成方法引用：{@code routes.post(this::create)}。
 */
public final class Routes {

    private static final String ROUTE_TEMPLATE_KEY = "routeTemplate";

    private final String basePath;
    private final Routes parent;
    private final List<PendingRoute> routes;
    private final List<Middleware> middlewares = new ArrayList<>();

    private Routes(String basePath, Routes parent, List<PendingRoute> routes) {
        this.basePath = basePath;
        this.parent = parent;
        this.routes = routes;
    }

    public Routes get(RouteHandler handler) {
        return add(HttpMethod.GET, "", 200, handler);
    }

    public Routes get(String path, RouteHandler handler) {
        return add(HttpMethod.GET, path, 200, handler);
    }

    public Routes post(RouteHandler handler) {
        return add(HttpMethod.POST, "", 201, handler);
    }

    public Routes post(String path, RouteHandler handler) {
        return add(HttpMethod.POST, path, 201, handler);
    }

    public Routes put(RouteHandler handler) {
        return add(HttpMethod.PUT, "", 200, handler);
    }

    public Routes put(String path, RouteHandler handler) {
        return add(HttpMethod.PUT, path, 200, handler);
    }

    public Routes patch(RouteHandler handler) {
        return add(HttpMethod.PATCH, "", 200, handler);
    }

    public Routes patch(String path, RouteHandler handler) {
        return add(HttpMethod.PATCH, path, 200, handler);
    }

    public Routes delete(RouteHandler handler) {
        return add(HttpMethod.DELETE, "", 200, handler);
    }

    public Routes delete(String path, RouteHandler handler) {
        return add(HttpMethod.DELETE, path, 200, handler);
    }

    /** 其他 HTTP 方法（HEAD、OPTIONS 等），默认状态码 200。 */
    public Routes route(HttpMethod method, String path, RouteHandler handler) {
        return add(method, path, 200, handler);
    }

    // ---- 中间件和分组 ----

    /** 给当前作用域里的所有路由（包括嵌套分组）加中间件。 */
    public Routes use(Middleware... middleware) {
        middlewares.addAll(Arrays.asList(middleware));
        return this;
    }

    /** 路径分组：{@code routes.group("/orders", orders -> { orders.get(...); orders.post(...); })}。 */
    public Routes group(String path, Consumer<Routes> block) {
        block.accept(new Routes(joinPath(basePath, path), this, routes));
        return this;
    }

    /** 带中间件的路径分组：{@code routes.group("/admin", requireAdmin, admin -> { ... })}。 */
    public Routes group(String path, Middleware middleware, Consumer<Routes> block) {
        Routes child = new Routes(joinPath(basePath, path), this, routes);
        child.use(middleware);
        block.accept(child);
        return this;
    }

    /** 只加中间件、不加路径的分组：{@code routes.group(requireAdmin, admin -> admin.delete("/:id", ctx -> ...))}。 */
    public Routes group(Middleware middleware, Consumer<Routes> block) {
        return group("", middleware, block);
    }

    /** 当前请求匹配到的路由模板（如 {@code /api/v1/greetings/:id}），用作指标标签；没有匹配到控制器路由时为 null。 */
    public static String routeTemplate(RoutingContext ctx) {
        return ctx.get(ROUTE_TEMPLATE_KEY);
    }

    /** 从最外层到当前作用域的所有中间件。 */
    private List<Middleware> middlewareChain() {
        List<Middleware> chain = parent == null ? new ArrayList<>() : parent.middlewareChain();
        chain.addAll(middlewares);
        return chain;
    }

    /**
     * 执行一个控制器的路由声明，返回声明的全部路由（按声明顺序），由 {@link RouteDispatcher} 注册到 Router。
     */
    static List<DeclaredRoute> declare(String basePath, Consumer<Routes> declaration) {
        List<PendingRoute> pending = new ArrayList<>();
        declaration.accept(new Routes(joinPath(basePath), null, pending));
        return pending.stream()
            .map(route -> new DeclaredRoute(route.method, route.path, route.status, route.handler,
                List.copyOf(route.scope.middlewareChain())))
            .toList();
    }

    static void markRouteTemplate(RoutingContext ctx, String path) {
        ctx.put(ROUTE_TEMPLATE_KEY, path);
    }

    /** 拼接路径片段，去掉多余的斜杠：{@code joinPath("/api/v1/", "/users")} → {@code /api/v1/users}。 */
    static String joinPath(String... parts) {
        StringBuilder path = new StringBuilder();
        for (String part : parts) {
            for (String segment : part.split("/")) {
                if (!segment.isBlank()) {
                    path.append('/').append(segment);
                }
            }
        }
        return path.isEmpty() ? "/" : path.toString();
    }

    private Routes add(HttpMethod method, String path, int status, RouteHandler handler) {
        routes.add(new PendingRoute(method, joinPath(basePath, path), status, handler, this));
        return this;
    }

    private record PendingRoute(HttpMethod method, String path, int status, RouteHandler handler, Routes scope) {
    }

    /** 声明完成、中间件链已经确定的路由。 */
    record DeclaredRoute(HttpMethod method, String path, int status, RouteHandler handler, List<Middleware> middleware) {
    }
}
