package com.yumg.core.module;

import com.yumg.core.config.AppConfig;
import com.yumg.core.config.ConfigSection;
import com.yumg.core.config.ResolvedConfig;
import io.vertx.core.Vertx;

/**
 * 模块构造时可用的公共依赖。
 */
public final class ModuleContext {

    private final Vertx vertx;
    private final ResolvedConfig resolved;

    public ModuleContext(Vertx vertx, ResolvedConfig resolved) {
        this.vertx = vertx;
        this.resolved = resolved;
    }

    public Vertx vertx() {
        return vertx;
    }

    /** 框架配置（应用名、profile、HTTP 等）。 */
    public AppConfig appConfig() {
        return resolved.app();
    }

    /** 模块自己的配置段，需要在 {@code AppModules.CONFIG_SECTIONS} 里登记。 */
    public <T> T config(ConfigSection<T> section) {
        return resolved.get(section);
    }
}
