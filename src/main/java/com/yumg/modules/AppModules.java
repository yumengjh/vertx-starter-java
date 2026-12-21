package com.yumg.modules;

import com.yumg.core.config.ConfigSection;
import com.yumg.core.module.AppModule;
import com.yumg.core.module.ModuleContext;
import com.yumg.modules.greeting.GreetingConfig;
import com.yumg.modules.greeting.GreetingModule;
import java.util.List;

/**
 * 模块注册表，也是整个应用的依赖组装入口（类似 NestJS 根模块的 {@code imports}）。完整说明见 docs/modules.md。
 *
 * <ul>
 *   <li>{@link #CONFIG_SECTIONS}：各模块的配置段，启动时和框架配置一起读取、校验</li>
 *   <li>{@link #create}：创建所有模块。模块之间的依赖在这里通过构造参数传递，一眼能看清谁依赖谁；
 *       被依赖的模块放在前面，启动时按列表顺序 start，停机时逆序 stop</li>
 * </ul>
 *
 * 健康检查（/health）由框架提供，不需要在这里登记。
 */
public final class AppModules {

    public static final List<ConfigSection<?>> CONFIG_SECTIONS = List.of(
        GreetingConfig.SECTION);

    private AppModules() {
    }

    public static List<AppModule> create(ModuleContext ctx) {
        GreetingModule greeting = new GreetingModule(ctx);

        // 模块间依赖示例：OrderModule 需要用户服务时
        //   UserModule users = new UserModule(ctx);
        //   OrderModule orders = new OrderModule(ctx, users.service());
        //   return List.of(greeting, users, orders);

        return List.of(greeting);
    }
}
