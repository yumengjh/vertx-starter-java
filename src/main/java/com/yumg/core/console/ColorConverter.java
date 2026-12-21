package com.yumg.core.console;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;

/**
 * Logback 着色转换器，在 logback.xml 里以 {@code %clr(...)} 使用：
 * <ul>
 *   <li>{@code %clr(%level)}：按日志级别着色（ERROR 红、WARN 黄、INFO 绿、DEBUG 蓝、TRACE 灰）</li>
 *   <li>{@code %clr(%logger){cyan}}：指定颜色，可选值见 {@link Ansi.Style}</li>
 * </ul>
 *
 * 颜色开关与 {@link Ansi#enabled()} 一致，输出到文件或管道时自动不着色。
 */
public final class ColorConverter extends CompositeConverter<ILoggingEvent> {

    @Override
    protected String transform(ILoggingEvent event, String in) {
        return Ansi.style(in, style(event.getLevel()));
    }

    /** 指定了（有效的）颜色时用指定的颜色，否则按日志级别着色。 */
    private Ansi.Style style(Level level) {
        String option = getFirstOption();
        Ansi.Style specified = option == null ? null : Ansi.Style.of(option);
        return specified != null ? specified : levelStyle(level);
    }

    private static Ansi.Style levelStyle(Level level) {
        return switch (level.toInt()) {
            case Level.ERROR_INT -> Ansi.Style.RED;
            case Level.WARN_INT -> Ansi.Style.YELLOW;
            case Level.INFO_INT -> Ansi.Style.GREEN;
            case Level.DEBUG_INT -> Ansi.Style.BLUE;
            default -> Ansi.Style.GRAY;
        };
    }
}
