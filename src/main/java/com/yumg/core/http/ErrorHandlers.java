package com.yumg.core.http;

import io.vertx.core.VertxException;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 全局错误处理：所有异常和 4xx/5xx 都返回统一 JSON（带错误码和 traceId），不暴露堆栈。运行在 event loop 上。
 */
public final class ErrorHandlers {

    private static final Logger LOG = LoggerFactory.getLogger(ErrorHandlers.class);

    /** 框架自己会产生的 HTTP 错误状态码。 */
    private static final List<Integer> FRAMEWORK_STATUSES = List.of(400, 401, 403, 404, 405, 413, 415);

    private ErrorHandlers() {
    }

    public static void install(Router router) {
        // 兜底框架自己产生的错误（没有匹配的路由、方法不对、请求体过大等）。
        for (int status : FRAMEWORK_STATUSES) {
            router.errorHandler(status, ctx -> {
                if (!ctx.response().ended()) {
                    ApiResponse.writeError(ctx, CommonErrorCode.fromStatus(status));
                }
            });
        }
        router.route().failureHandler(ErrorHandlers::handleFailure);
    }

    private static void handleFailure(RoutingContext ctx) {
        Throwable failure = ctx.failure();
        if (failure instanceof ApiException api) {
            ApiResponse.writeError(ctx, api.errorCode(), api.getMessage(), null, api.errors());
        } else if (failure instanceof VertxException && Cors.REJECTED_MESSAGE.equals(failure.getMessage())) {
            // 来源不在跨域白名单内（Vert.x CorsHandler 拒绝）。
            TraceId.withMdc(TraceId.of(ctx), () -> LOG.warn("CORS rejected origin '{}' on {} {}",
                ctx.request().getHeader("Origin"), ctx.request().method(), ctx.request().path()));
            ApiResponse.writeError(ctx, CommonErrorCode.CORS_REJECTED);
        } else {
            ErrorCode errorCode = CommonErrorCode.fromStatus(ctx.statusCode() >= 400 ? ctx.statusCode() : 500);
            if (errorCode.httpStatus() >= 500) {
                TraceId.withMdc(TraceId.of(ctx), () -> LOG.error("Unhandled error on {} {}",
                    ctx.request().method(), ctx.request().path(), failure));
            }
            ApiResponse.writeError(ctx, errorCode);
        }
    }
}
