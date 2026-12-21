package com.yumg.core.console;

import java.io.Console;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * 终端颜色，由配置项 {@code console.color} 控制（见 {@link Mode}），加载配置后调用 {@link #setMode} 设置。
 *
 * <p>{@code auto} 模式下：设置了 {@code NO_COLOR} 环境变量（https://no-color.org）或 {@code TERM=dumb} 时关闭；
 * 否则仅在输出到交互式终端时开启，重定向到文件 / 管道时自动关闭。
 * 配置加载完成之前（极少有输出）也按 {@code auto} 处理。
 */
public final class Ansi {

    public enum Style {
        BOLD("1"),
        RED("31"),
        GREEN("32"),
        YELLOW("33"),
        BLUE("34"),
        MAGENTA("35"),
        CYAN("36"),
        GRAY("90");

        private final String code;

        Style(String code) {
            this.code = code;
        }

        /** 按名称查找（忽略大小写和首尾空白），没有对应的样式时返回 null。 */
        public static Style of(String name) {
            String trimmed = name.trim();
            for (Style style : values()) {
                if (style.name().equalsIgnoreCase(trimmed)) {
                    return style;
                }
            }
            return null;
        }
    }

    public enum Mode { AUTO, ALWAYS, NEVER }

    private static final String ESCAPE = "\u001B[";
    private static final String RESET = ESCAPE + "0m";

    private static volatile Mode mode = Mode.AUTO;

    private Ansi() {
    }

    public static Mode mode() {
        return mode;
    }

    public static void setMode(Mode newMode) {
        mode = newMode;
    }

    /** 当前是否输出颜色。 */
    public static boolean enabled() {
        return switch (mode) {
            case ALWAYS -> true;
            case NEVER -> false;
            case AUTO -> AutoDetection.ENABLED;
        };
    }

    /** 给文本加上样式；颜色关闭、没有样式或文本为空时原样返回。 */
    public static String style(String text, Style... styles) {
        if (!enabled() || styles.length == 0 || text.isEmpty()) {
            return text;
        }
        String codes = Arrays.stream(styles).map(style -> style.code).collect(Collectors.joining(";"));
        return ESCAPE + codes + "m" + text + RESET;
    }

    /** 第一次用到时才检测终端（类加载时初始化，线程安全）。 */
    private static final class AutoDetection {

        static final boolean ENABLED = detect();

        private static boolean detect() {
            if (System.getenv("NO_COLOR") != null || "dumb".equals(System.getenv("TERM"))) {
                return false;
            }
            // JDK 22+ 即使输出被重定向 System.console() 也不为 null，需要再用 isTerminal() 判断。
            Console console = System.console();
            return console != null && console.isTerminal();
        }
    }
}
