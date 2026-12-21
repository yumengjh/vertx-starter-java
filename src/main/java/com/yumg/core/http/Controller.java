package com.yumg.core.http;

/**
 * 控制器：一个控制器的路由集中声明在 {@link #routes} 里，handler 用方法引用指向私有方法。
 *
 * <pre>{@code
 * public final class UserController extends Controller {
 *
 *     private final UserService users;
 *
 *     public UserController(UserService users) {
 *         super("/users");
 *         this.users = users;
 *     }
 *
 *     @Override
 *     protected void routes(Routes routes) {
 *         routes.get(this::list);                       // GET    /api/v1/users
 *         routes.post(this::create);                    // POST   /api/v1/users  -> 201
 *         routes.group("/:id", id -> {
 *             id.get(this::get);                        // GET    /api/v1/users/:id
 *             id.group(requireAdmin, admin -> admin.delete(this::delete));   // DELETE /api/v1/users/:id  [requireAdmin]
 *         });
 *     }
 *
 *     private Page<User> list(RoutingContext ctx) { return users.list(pageRequest(ctx)); }
 *     private User create(RoutingContext ctx) { return users.create(bodyAs(ctx, CreateUserRequest.class)); }
 *     private User get(RoutingContext ctx) { return users.get(requirePathParam(ctx, "id")); }
 *     private void delete(RoutingContext ctx) { users.delete(requirePathParam(ctx, "id")); }
 * }
 * }</pre>
 *
 * handler 运行在每个请求独立的虚拟线程上，可以直接调用阻塞 API；返回值自动包装成统一 JSON 响应，
 * 返回 {@code void} 时响应里没有 {@code data}。需要自定义响应时自己写 {@code ctx.response()} 即可。
 */
public abstract class Controller {

    private final String path;
    private final boolean versioned;

    /** @param path 控制器路径前缀，挂在全局 API 前缀（默认 /api/v1）下 */
    protected Controller(String path) {
        this(path, true);
    }

    /**
     * @param path      控制器路径前缀
     * @param versioned 是否挂在全局 API 前缀下；健康检查、指标等基础设施路由设为 false
     */
    protected Controller(String path, boolean versioned) {
        this.path = path;
        this.versioned = versioned;
    }

    /** 声明路由。 */
    protected abstract void routes(Routes routes);

    public String path() {
        return path;
    }

    public boolean versioned() {
        return versioned;
    }

    /** 显示在启动时的路由表里。 */
    public String name() {
        return getClass().getSimpleName();
    }
}
