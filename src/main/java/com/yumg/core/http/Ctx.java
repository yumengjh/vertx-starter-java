package com.yumg.core.http;

import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import java.util.List;

/**
 * 一个请求的上下文，handler 和中间件的参数。常用操作都在这里：
 *
 * <pre>{@code
 * routes.get("/:id", ctx -> ctx.json(service.get(ctx.path("id"))));
 * routes.get(ctx -> ctx.json(service.list(ctx.page())));
 * routes.post(ctx -> {
 *     CreateUserRequest request = ctx.body(CreateUserRequest.class);
 *     ctx.json(service.create(request));                                    // 201
 * });
 * routes.delete("/:id", ctx -> service.delete(ctx.path("id")));            // 不调 json：响应里没有 data
 * }</pre>
 *
 * <ul>
 *   <li><b>读请求</b>：{@link #path}、{@link #query}、{@link #requireQuery}、{@link #body}、{@link #page}、{@link #header}；
 *       参数缺失或不合法时直接抛出 400，响应里说明是哪个参数、哪个字段</li>
 *   <li><b>写响应</b>：{@link #json} 设置响应的 {@code data}，handler 返回后由框架包装成统一响应
 *       {@code {"code": "OK", "message": "ok", "data": ...}}；默认状态码 POST 为 201、其他为 200，可以用 {@link #status} 修改</li>
 *   <li><b>出错</b>：直接抛 {@link ApiException}；需要在错误响应里带 data 时用 {@link #error}</li>
 *   <li><b>中间件传值</b>：{@link #put} / {@link #get}</li>
 *   <li><b>完全自定义响应</b>（文件、纯文本等）：自己操作 {@link #response()} 并结束响应，框架不再包装</li>
 * </ul>
 *
 * handler 运行在请求自己的虚拟线程上，Ctx 只在这个线程上使用，不需要考虑并发。
 */
public final class Ctx {

    private final RoutingContext routing;
    private int status;

    private boolean responded;
    private Object data;
    private ErrorCode errorCode;
    private String errorMessage;

    Ctx(RoutingContext routing, int defaultStatus) {
        this.routing = routing;
        this.status = defaultStatus;
    }

    // ---- 读请求 ----

    /** 路由里声明的路径参数（如 {@code /users/:id} 中的 id），缺失或为空时返回 400。 */
    public String path(String name) {
        return Requests.requirePathParam(routing, name);
    }

    /** 可选的查询参数，没有传时返回 {@code null}；同名参数传了多次时取第一个。 */
    public String query(String name) {
        return Requests.queryParam(routing, name);
    }

    /** 必填的查询参数，缺失或为空时返回 400。 */
    public String requireQuery(String name) {
        return Requests.requireQueryParam(routing, name);
    }

    /**
     * 把 JSON 请求体解析成 {@code type}（一般是 record）。体为空、不是合法 JSON、顶层不是对象时返回 400；
     * 缺少 {@link Required} 字段、字段类型不对时，响应里带上字段错误，如 {@code [{"field": "times", "message": "must be an integer"}]}。
     */
    public <T> T body(Class<T> type) {
        return Requests.bodyAs(routing, type);
    }

    /** 分页参数 {@code page}、{@code size}，见 {@link PageRequest}。参数不合法时返回 VALIDATION_FAILED。 */
    public PageRequest page() {
        return Requests.pageRequest(routing);
    }

    /** 个别接口需要不同的默认每页条数或上限时使用。 */
    public PageRequest page(int defaultSize, int maxSize) {
        return Requests.pageRequest(routing, defaultSize, maxSize);
    }

    /** 请求头，没有时返回 {@code null}。 */
    public String header(String name) {
        return routing.request().getHeader(name);
    }

    /** 当前请求的 traceId，调用下游服务时可以放进 {@code X-Request-Id} 请求头继续传递。 */
    public String traceId() {
        return TraceId.of(routing);
    }

    // ---- 中间件和 handler 之间传值 ----

    /** 取出中间件放进来的值，没有时返回 {@code null}。 */
    public <T> T get(String key) {
        return routing.get(key);
    }

    /** 放一个值给后面的中间件和 handler 使用，如鉴权中间件放入当前用户 ID。 */
    public Ctx put(String key, Object value) {
        routing.put(key, value);
        return this;
    }

    // ---- 写响应 ----

    /** 修改成功响应的状态码，如 {@code ctx.status(202).json(job)}。 */
    public Ctx status(int status) {
        this.status = status;
        return this;
    }

    /** 设置响应的 {@code data}：record、普通对象、Map、List、JsonObject 都可以。一个请求只能调用一次。 */
    public void json(Object data) {
        markResponded();
        this.data = data;
    }

    /**
     * 返回错误响应，并在 {@code data} 里带上内容（比如就绪检查失败时返回检查报告）。
     * 普通的业务错误直接抛 {@link ApiException} 即可。
     */
    public void error(ErrorCode errorCode, String message, Object data) {
        markResponded();
        this.errorCode = errorCode;
        this.errorMessage = message;
        this.data = data;
    }

    /** 原始的 HTTP 响应，用于完全自定义的响应；结束响应后框架不再包装。 */
    public HttpServerResponse response() {
        return routing.response();
    }

    /** Vert.x 原始的 RoutingContext，框架没有覆盖到的功能（Cookie、上传文件等）从这里取。 */
    public RoutingContext routing() {
        return routing;
    }

    // ---- 框架使用 ----

    /** 中间件调用了 {@link #json} / {@link #error} 或者自己结束了响应，后面的中间件和 handler 不再执行。 */
    boolean finished() {
        return responded || routing.response().ended() || routing.failed();
    }

    int responseStatus() {
        return errorCode != null ? errorCode.httpStatus() : status;
    }

    /** 序列化统一响应，运行在请求的虚拟线程上。 */
    Buffer encodeResponse() {
        if (errorCode != null) {
            return ApiResponse.encode(errorCode.code(), errorMessage, data, List.of(), traceId());
        }
        return ApiResponse.encode(data);
    }

    private void markResponded() {
        if (responded) {
            throw new IllegalStateException("Response already set: json() / error() can only be called once per request");
        }
        responded = true;
    }
}
