package com.yumg.modules.greeting;

import com.yumg.core.health.HealthCheck;
import com.yumg.core.http.Controller;
import com.yumg.core.module.AppModule;
import com.yumg.core.module.ModuleContext;
import java.util.List;

/**
 * 示例模块：演示模块内的依赖组装（Repository → Service → Controller）、模块配置和健康检查。
 * 新建模块时可照此复制，确认无用后删除整个 greeting 目录，并从 AppModules 中移除。
 */
public final class GreetingModule implements AppModule {

    private final GreetingRepository repository = new InMemoryGreetingRepository();

    /** 对其他模块公开的服务：需要时在 AppModules 里通过构造参数传给依赖方。 */
    private final GreetingService service;

    public GreetingModule(ModuleContext ctx) {
        this.service = new GreetingService(repository, ctx.config(GreetingConfig.SECTION));
    }

    public GreetingService service() {
        return service;
    }

    @Override
    public List<Controller> controllers() {
        return List.of(new GreetingController(service));
    }

    // 换成数据库实现后，这里就是一次轻量查询，数据库不可用时 /health/ready 返回 503。
    @Override
    public List<HealthCheck> healthChecks() {
        return List.of(HealthCheck.of("greeting-repository", repository::count));
    }
}
