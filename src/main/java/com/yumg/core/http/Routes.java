package com.yumg.core.http;

import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * 路由声明，在 {@link Controller#routes} 里使用。
 *
 * <ul>
 *   <li>{@code get / post / put / patch / delete}：声明一条路由，路径可省略（即控制器或分组自身的路径）</li>
 *   <li>{@link #group}：分组，路径和中间件逐层继承，可以任意嵌套</li>
 *   <li>{@link #use}：给当前作用域（控制器或分组）里的<b>所有</b>路由加中间件，写在路由前后都一样</li>
 *   <li>中间件按"外层 → 内层、声明顺序"执行，全部通过后才执行 handler</li>
 * </ul>
 *
 * 默认状态码：POST 为 201，其他为 200；需要别的状态码时用 {@link #route}。
 * 和 Vert.x 一样，静态路径要写在同级的参数路径之前，比如 {@code /hello} 要在 {@code /:id} 之前。
 *
 * <p>handler 要写成方法引用（{@code this::get}），不要写 lambda：有返回值和无返回值的 handler 是两个重载，
 * lambda 会让编译器报"引用不明确"。同理，handler 方法本身不要重载。
 */
@SuppressWarnings("overloads")   // 有返回值 / 无返回值两种 handler 的重载是有意设计的，方法引用能正确区分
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

    // ---- GET ----

    public Routes get(RouteHandler handler) {
        return route(HttpMethod.GET, "", 200, handler);
    }

    public Routes get(VoidRouteHandler handler) {
        return route(HttpMethod.GET, "", 200, handler);
    }

    public Routes get(String path, RouteHandler handler) {
        return route(HttpMethod.GET, path, 200, handler);
    }

    public Routes get(String path, VoidRouteHandler handler) {
        return route(HttpMethod.GET, path, 200, handler);
    }

    // ---- POST（默认 201）----

    public Routes post(RouteHandler handler) {
        return route(HttpMethod.POST, "", 201, handler);
    }

    public Routes post(VoidRouteHandler handler) {
        return route(HttpMethod.POST, "", 201, handler);
    }

    public Routes post(String path, RouteHandler handler) {
        return route(HttpMethod.POST, path, 201, handler);
    }

    public Routes post(String path, VoidRouteHandler handler) {
        return route(HttpMethod.POST, path, 201, handler);
    }

    // ---- PUT ----

    public Routes put(RouteHandler handler) {
        return route(HttpMethod.PUT, "", 200, handler);
    }

    public Routes put(VoidRouteHandler handler) {
        return route(HttpMethod.PUT, "", 200, handler);
    }

    public Routes put(String path, RouteHandler handler) {
        return route(HttpMethod.PUT, path, 200, handler);
    }

    public Routes put(String path, VoidRouteHandler handler) {
        return route(HttpMethod.PUT, path, 200, handler);
    }

    // ---- PATCH ----

    public Routes patch(RouteHandler handler) {
        return route(HttpMethod.PATCH, "", 200, handler);
    }

    public Routes patch(VoidRouteHandler handler) {
        return route(HttpMethod.PATCH, "", 200, handler);
    }

    public Routes patch(String path, RouteHandler handler) {
        return route(HttpMethod.PATCH, path, 200, handler);
    }

    public Routes patch(String path, VoidRouteHandler handler) {
        return route(HttpMethod.PATCH, path, 200, handler);
    }

    // ---- DELETE ----

    public Routes delete(RouteHandler handler) {
        return route(HttpMethod.DELETE, "", 200, handler);
    }

    public Routes delete(VoidRouteHandler handler) {
        return route(HttpMethod.DELETE, "", 200, handler);
    }

    public Routes delete(String path, RouteHandler handler) {
        return route(HttpMethod.DELETE, path, 200, handler);
    }

    public Routes delete(String path, VoidRouteHandler handler) {
        return route(HttpMethod.DELETE, path, 200, handler);
    }

    // ---- 任意方法和状态码 ----

    /** 指定方法和成功状态码，如 {@code routes.route(HttpMethod.POST, "/login", 200, this::login)}。 */
    public Routes route(HttpMethod method, String path, int status, RouteHandler handler) {
        routes.add(new PendingRoute(method, joinPath(basePath, path), status, handler, this));
        return this;
    }

    public Routes route(HttpMethod method, String path, int status, VoidRouteHandler handler) {
        return route(method, path, status, ctx -> {
            handler.handle(ctx);
            return null;
        });
    }

    // ---- 中间件和分组 ----

    /** 给当前作用域里的所有路由（包括嵌套分组）加中间件。 */
    public Routes use(Middleware... middleware) {
        middlewares.addAll(Arrays.asList(middleware));
        return this;
    }

    /** 路径分组：{@code routes.group("/:id", id -> { id.get(this::get); id.delete(this::delete); })}。 */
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

    /** 只加中间件、不加路径的分组：{@code routes.group(requireAdmin, admin -> admin.delete("/:id", this::delete))}。 */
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

    private record PendingRoute(HttpMethod method, String path, int status, RouteHandler handler, Routes scope) {
    }

    /** 声明完成、中间件链已经确定的路由。 */
    record DeclaredRoute(HttpMethod method, String path, int status, RouteHandler handler, List<Middleware> middleware) {
    }
}
