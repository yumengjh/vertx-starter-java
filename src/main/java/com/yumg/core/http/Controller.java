package com.yumg.core.http;

/**
 * 控制器：一个控制器的路由集中声明在 {@link #routes} 里，写法和 Vert.x 官方示例一样是命令式的 lambda。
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
 *     protected void routes(Routes r) {
 *         r.get(ctx -> ctx.json(users.list(ctx.page())));                           // GET    /api/v1/users
 *         r.post(ctx -> ctx.json(users.create(ctx.body(CreateUserRequest.class))));  // POST   /api/v1/users  -> 201
 *
 *         r.group("/:id", id -> {
 *             id.get(ctx -> ctx.json(users.get(ctx.path("id"))));                   // GET    /api/v1/users/:id
 *             id.group(requireAdmin, admin ->
 *                 admin.delete(ctx -> users.delete(ctx.path("id"))));               // DELETE /api/v1/users/:id  [requireAdmin]
 *         });
 *     }
 * }
 * }</pre>
 *
 * handler 运行在每个请求独立的虚拟线程上，可以直接调用阻塞 API。{@code ctx.json(...)} 的数据自动包装成统一 JSON 响应，
 * 不调用时响应里没有 {@code data}。逻辑较多的 handler 抽成私有方法，写成方法引用 {@code r.post(this::create)}。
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
    protected abstract void routes(Routes r);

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
