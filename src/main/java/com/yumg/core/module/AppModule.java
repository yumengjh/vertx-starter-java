package com.yumg.core.module;

import com.yumg.core.health.HealthCheck;
import com.yumg.core.http.Controller;
import java.util.List;

/**
 * 功能模块，类似 NestJS 的 {@code @Module}。完整说明见 docs/modules.md。
 *
 * <ul>
 *   <li><b>全局只创建一次</b>：不管 {@code http.instances} 是多少，模块和其中的 Service、Repository 都只有一份，
 *       被所有请求的虚拟线程并行调用，所以它们必须是线程安全的</li>
 *   <li><b>依赖</b>：在构造函数里组装本模块的对象（Repository → Service → Controller），手动注入，无反射；
 *       需要别的模块的服务时，由 {@code modules/AppModules.java} 通过构造参数传进来</li>
 *   <li><b>配置</b>：模块自己的配置段用 {@code ctx.config(XxxConfig.SECTION)} 读取，见 {@code ConfigSection}</li>
 *   <li><b>生命周期</b>：按 AppModules 里的顺序 {@link #start}，停机时先停止 HTTP 服务（等待处理中的请求），再逆序 {@link #stop}。
 *       两者都运行在虚拟线程上，可以直接写阻塞代码</li>
 * </ul>
 */
public interface AppModule {

    /** 模块名，用于日志和启动信息。 */
    default String name() {
        return getClass().getSimpleName();
    }

    /** 对外暴露的 HTTP 路由。 */
    default List<Controller> controllers() {
        return List.of();
    }

    /** 健康检查，由 {@code /health/ready} 统一执行，见 {@link HealthCheck}。 */
    default List<HealthCheck> healthChecks() {
        return List.of();
    }

    /** 初始化：连接数据库、执行迁移、启动定时任务、订阅消息等。全局只执行一次。 */
    default void start() throws Exception {
    }

    /** 释放资源。只有 {@link #start} 成功的模块才会被 stop。 */
    default void stop() throws Exception {
    }
}
