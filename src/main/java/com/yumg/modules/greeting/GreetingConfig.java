package com.yumg.modules.greeting;

import com.yumg.core.config.ConfigSection;

/**
 * greeting 模块自己的配置，对应 application.yaml 里的 {@code greeting:} 段。
 * 在 AppModules.CONFIG_SECTIONS 里登记后，环境变量 GREETING_MAX_TIMES、-Dgreeting.maxTimes 等自动可用。
 *
 * @param maxTimes    一次最多重复几次问候
 * @param defaultName hello 接口不传 name 时使用的名字
 */
public record GreetingConfig(int maxTimes, String defaultName) {

    public static final ConfigSection<GreetingConfig> SECTION = ConfigSection.of("greeting", reader -> new GreetingConfig(
        reader.integer("maxTimes", 10, 1, 100),
        reader.string("defaultName", "Vert.x")));
}
