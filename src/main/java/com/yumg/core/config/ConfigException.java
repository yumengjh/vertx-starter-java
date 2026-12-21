package com.yumg.core.config;

/**
 * 配置不合法时抛出，启动会直接失败并列出所有问题，不会静默回退到默认值。
 * 消息本身已经说明了问题所在，所以不记录堆栈。
 */
public final class ConfigException extends RuntimeException {

    public ConfigException(String message) {
        super(message, null, false, false);
    }
}
