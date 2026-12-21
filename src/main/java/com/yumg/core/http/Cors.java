package com.yumg.core.http;

import com.yumg.core.config.AppConfig;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.handler.CorsHandler;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 根据配置创建跨域处理器。
 *
 * <p>安全约定：
 * <ul>
 *   <li>没有配置任何来源时不安装 CorsHandler（Vert.x 的 CorsHandler 不配置来源时会放行所有来源），
 *       此时响应不带 CORS 头，浏览器只允许同源访问</li>
 *   <li>允许任意来源（{@code *}）必须显式配置，并且不能同时允许携带凭证（由 AppConfig 校验）</li>
 *   <li>来源不在白名单内的跨域请求返回 403，错误码 CORS_REJECTED</li>
 * </ul>
 */
public final class Cors {

    /** Vert.x CorsHandler 拒绝请求时使用的异常消息，用于在 ErrorHandlers 里识别。 */
    static final String REJECTED_MESSAGE = "CORS Rejected - Invalid origin";

    private Cors() {
    }

    /** 返回 null 表示不处理跨域（关闭或未配置来源）。 */
    public static CorsHandler handler(AppConfig.Cors cors) {
        if (!cors.active()) {
            return null;
        }
        CorsHandler handler = CorsHandler.create();
        if (!cors.allowAnyOrigin()) {
            handler.addOrigins(cors.allowedOrigins());
            if (!cors.allowedOriginPatterns().isEmpty()) {
                handler.addOriginsWithRegex(cors.allowedOriginPatterns());
            }
        }
        handler.allowedMethods(cors.allowedMethods().stream().map(HttpMethod::valueOf).collect(Collectors.toSet()));
        // 不设置 allowedHeaders 时，Vert.x 会原样允许预检请求里声明的请求头。
        if (!cors.allowedHeaders().contains("*")) {
            handler.allowedHeaders(new HashSet<>(cors.allowedHeaders()));
        }
        handler.exposedHeaders(new HashSet<>(cors.exposedHeaders()));
        handler.allowCredentials(cors.allowCredentials());
        handler.maxAgeSeconds(cors.maxAgeSeconds());
        return handler;
    }

    /** 启动信息里的一行摘要。 */
    public static String describe(AppConfig.Cors cors) {
        if (!cors.enabled()) {
            return "disabled (same-origin only)";
        }
        if (!cors.active()) {
            return "no origins configured (same-origin only)";
        }
        if (cors.allowAnyOrigin()) {
            return "any origin (*)";
        }
        List<String> origins = new ArrayList<>(cors.allowedOrigins());
        cors.allowedOriginPatterns().forEach(pattern -> origins.add("/" + pattern + "/"));
        String shown = String.join(", ", origins.subList(0, Math.min(3, origins.size())));
        if (origins.size() > 3) {
            shown += " +" + (origins.size() - 3) + " more";
        }
        return cors.allowCredentials() ? shown + " (with credentials)" : shown;
    }
}
