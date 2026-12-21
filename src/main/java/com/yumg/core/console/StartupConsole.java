package com.yumg.core.console;

import static com.yumg.core.console.Ansi.Style.BLUE;
import static com.yumg.core.console.Ansi.Style.BOLD;
import static com.yumg.core.console.Ansi.Style.CYAN;
import static com.yumg.core.console.Ansi.Style.GRAY;
import static com.yumg.core.console.Ansi.Style.GREEN;
import static com.yumg.core.console.Ansi.Style.MAGENTA;
import static com.yumg.core.console.Ansi.Style.RED;
import static com.yumg.core.console.Ansi.Style.YELLOW;
import static com.yumg.core.console.Ansi.style;

import com.yumg.core.config.AppConfig;
import com.yumg.core.config.ConfigLoader;
import com.yumg.core.http.Cors;
import com.yumg.core.http.RouteDefinition;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 启动时的控制台输出：横幅、配置表、路由表、就绪信息。
 * 对齐都按原始文本计算宽度，最后再着色，保证开不开颜色排版都一致。
 */
public final class StartupConsole {

    /** 基础 yaml 作为配置来源时显示的名称（{@code application.yaml}）。 */
    private static final String BASE_SOURCE = ConfigLoader.BASE_FILE.substring(ConfigLoader.BASE_FILE.indexOf('/') + 1);
    private static final int MAX_VALUE_WIDTH = 48;
    private static final int SEPARATOR_WIDTH = 56;

    private static final Pattern PATH_PARAM = Pattern.compile(":[A-Za-z0-9_]+");

    /** 虚拟机、容器、VPN 等虚拟网卡的名称前缀，选局域网地址时跳过。 */
    private static final List<String> VIRTUAL_NIC_PREFIXES = List.of(
        "vnic", "vmnet", "vbox", "virbr", "docker", "br-", "veth", "bridge",
        "utun", "tun", "tap", "awdl", "llw", "zt", "tailscale", "wg");

    /** 物理网卡的名称前缀，选局域网地址时优先。 */
    private static final List<String> PHYSICAL_NIC_PREFIXES = List.of("en", "eth", "wl");

    private StartupConsole() {
    }

    // ---- 横幅 ----

    /** 一段带样式的文本。 */
    private record Segment(String text, Ansi.Style... styles) {
    }

    /** 启动横幅，配置项 console.banner=false 可关闭。 */
    public static void printBanner() {
        List<List<Segment>> lines = List.of(
            List.of(new Segment(BuildInfo.name(), BOLD, CYAN), new Segment("  v" + BuildInfo.version(), GRAY)),
            List.of(new Segment("Vert.x " + BuildInfo.vertxVersion() + "  ·  JDK " + BuildInfo.javaVersion(), GRAY)));
        int width = lines.stream().mapToInt(StartupConsole::textLength).max().orElse(0);
        String side = style("│", CYAN);

        StringBuilder out = new StringBuilder("\n");
        out.append(border("╭", "╮", width)).append('\n');
        for (List<Segment> line : lines) {
            out.append("  ").append(side).append("  ")
                .append(styled(line))
                .append(" ".repeat(width - textLength(line)))
                .append("  ").append(side).append('\n');
        }
        out.append(border("╰", "╯", width)).append('\n');
        System.out.println(out);
    }

    private static String border(String left, String right, int width) {
        return style("  " + left + "─".repeat(width + 4) + right, CYAN);
    }

    private static int textLength(List<Segment> line) {
        return line.stream().mapToInt(segment -> segment.text().length()).sum();
    }

    private static String styled(List<Segment> line) {
        return line.stream().map(segment -> style(segment.text(), segment.styles())).collect(Collectors.joining());
    }

    // ---- 配置表 ----

    /**
     * 配置表：每个配置项的最终取值和来源。来源按类型着色：
     * 基础 yaml（默认值）灰色，profile / 外部 yaml 蓝色，.env / 环境变量绿色，-D / 部署 config 黄色。
     */
    public static String configTable(List<ConfigLoader.ConfigEntry> entries) {
        List<String> values = entries.stream().map(entry -> truncate(ConfigLoader.display(entry), MAX_VALUE_WIDTH)).toList();
        int pathWidth = maxLength(entries.stream().map(ConfigLoader.ConfigEntry::path));
        int valueWidth = maxLength(values.stream());
        long overridden = entries.stream().filter(entry -> !isDefaultSource(entry.source())).count();

        StringBuilder out = new StringBuilder("Loaded " + entries.size() + " config items");
        out.append(style(" (" + overridden + " overridden)", GRAY));
        String section = "";
        for (int i = 0; i < entries.size(); i++) {
            ConfigLoader.ConfigEntry entry = entries.get(i);
            String top = topLevelKey(entry.path());
            if (!top.equals(section)) {
                out.append('\n');
                section = top;
            }
            out.append("\n    ")
                .append(style(padEnd(entry.path(), pathWidth), CYAN))
                .append("  ")
                .append(padEnd(values.get(i), valueWidth))
                .append("  ")
                .append(style(entry.source(), sourceStyle(entry.source())));
        }
        return out.append('\n').toString();
    }

    private static boolean isDefaultSource(String source) {
        return source.equals(BASE_SOURCE) || source.equals("default");
    }

    private static Ansi.Style sourceStyle(String source) {
        if (isDefaultSource(source)) {
            return GRAY;
        }
        if (source.endsWith(".yaml")) {
            return BLUE;
        }
        if (source.startsWith("env ") || source.startsWith(".env ")) {
            return GREEN;
        }
        return YELLOW;
    }

    /** {@code http.port} → {@code http}。 */
    private static String topLevelKey(String path) {
        int dot = path.indexOf('.');
        return dot < 0 ? path : path.substring(0, dot);
    }

    // ---- 路由表 ----

    /** 按 Controller 分组的路由表，HTTP 方法按动词着色，路径参数高亮，末尾列出路由经过的中间件。 */
    public static String routeTable(List<RouteDefinition> definitions) {
        int methodWidth = maxLength(definitions.stream().map(definition -> definition.method().name()));
        int pathWidth = maxLength(definitions.stream()
            .filter(definition -> !definition.middleware().isEmpty())
            .map(RouteDefinition::path));
        Map<String, List<RouteDefinition>> byController = definitions.stream()
            .collect(Collectors.groupingBy(RouteDefinition::controller, LinkedHashMap::new, Collectors.toList()));

        StringBuilder out = new StringBuilder("Mapped " + definitions.size() + " routes");
        byController.forEach((controller, routes) -> {
            out.append("\n\n  ").append(style(controller, BOLD));
            routes.forEach(route -> appendRoute(out, route, methodWidth, pathWidth));
        });
        return out.append('\n').toString();
    }

    private static void appendRoute(StringBuilder out, RouteDefinition route, int methodWidth, int pathWidth) {
        String method = route.method().name();
        out.append("\n    ")
            .append(style(padEnd(method, methodWidth), methodStyle(method), BOLD))
            .append("  ")
            .append(highlightParams(route.path()));
        if (!route.middleware().isEmpty()) {
            out.append(" ".repeat(pathWidth - route.path().length() + 2))
                .append(style("[" + String.join(", ", route.middleware()) + "]", YELLOW));
        }
    }

    private static Ansi.Style methodStyle(String method) {
        return switch (method) {
            case "GET" -> GREEN;
            case "POST" -> YELLOW;
            case "PUT" -> BLUE;
            case "PATCH" -> CYAN;
            case "DELETE" -> RED;
            default -> MAGENTA;
        };
    }

    private static String highlightParams(String path) {
        if (!Ansi.enabled()) {
            return path;
        }
        return PATH_PARAM.matcher(path).replaceAll(param -> Matcher.quoteReplacement(style(param.group(), MAGENTA)));
    }

    // ---- 就绪信息 ----

    /** 摘要里的一行：标签和（已着色的）值。 */
    private record Row(String label, String value) {
    }

    /** 启动完成后的摘要信息。 */
    public static String readySummary(
        AppConfig config, List<String> modules, List<String> configSources, String transport, long startupMillis) {
        List<Row> rows = summaryRows(config, modules, configSources, transport);
        int labelWidth = maxLength(rows.stream().map(Row::label));
        String separator = "  " + style("─".repeat(SEPARATOR_WIDTH), GRAY);
        String seconds = "%.2f".formatted(startupMillis / 1000.0);

        StringBuilder out = new StringBuilder()
            .append(style(config.name(), BOLD))
            .append(" started in ")
            .append(style(seconds + "s", BOLD, GREEN))
            .append("\n\n").append(separator);
        for (Row row : rows) {
            out.append("\n  ").append(style("  " + padEnd(row.label(), labelWidth), GRAY)).append("   ").append(row.value());
        }
        return out.append('\n').append(separator).append('\n').toString();
    }

    private static List<Row> summaryRows(
        AppConfig config, List<String> modules, List<String> configSources, String transport) {
        AppConfig.Http http = config.http();
        boolean wildcard = http.host().equals("0.0.0.0") || http.host().equals("::");
        String base = "http://" + (wildcard ? "localhost" : http.host()) + ":" + http.port();
        String lanAddress = wildcard ? lanAddress() : null;
        String moduleNames = String.join(", ", modules);

        List<Row> rows = new ArrayList<>();
        rows.add(new Row("Profile", style(config.profile(), BOLD, config.profile().equals("prod") ? RED : GREEN)));
        rows.add(new Row("Local", style(base, CYAN)));
        if (lanAddress != null) {
            rows.add(new Row("Network", style("http://" + lanAddress + ":" + http.port(), CYAN)));
        }
        rows.add(new Row("API", style(base + http.apiPrefix(), CYAN)));
        rows.add(new Row("Health", style(base + "/health/ready", CYAN)));
        if (config.metrics().enabled()) {
            rows.add(new Row("Metrics", style(base + config.metrics().path(), CYAN)));
        }
        rows.add(new Row("Modules", moduleNames.isEmpty() ? "-" : moduleNames));
        rows.add(new Row("Instances", http.instances() + " × HttpServerVerticle"));
        rows.add(new Row("Transport", transport));
        rows.add(new Row("CORS", Cors.describe(config.cors())));
        rows.add(new Row("Config", String.join(" → ", configSources)));
        rows.add(new Row("PID", String.valueOf(ProcessHandle.current().pid())));
        return rows;
    }

    /** 局域网 IPv4 地址，用于展示 Network 访问地址；优先选择物理网卡（en* / eth* / wl*）。取不到时返回 null。 */
    private static String lanAddress() {
        try {
            return NetworkInterface.networkInterfaces()
                .filter(StartupConsole::isLanInterface)
                .sorted(Comparator.comparingInt(StartupConsole::interfacePriority))
                .flatMap(NetworkInterface::inetAddresses)
                .filter(address -> address instanceof Inet4Address && address.isSiteLocalAddress())
                .map(InetAddress::getHostAddress)
                .findFirst()
                .orElse(null);
        } catch (SocketException | RuntimeException e) {
            return null;
        }
    }

    private static boolean isLanInterface(NetworkInterface nic) {
        try {
            return nic.isUp() && !nic.isLoopback() && !nic.isVirtual() && !hasPrefix(nic.getName(), VIRTUAL_NIC_PREFIXES);
        } catch (SocketException e) {
            return false;
        }
    }

    private static int interfacePriority(NetworkInterface nic) {
        return hasPrefix(nic.getName(), PHYSICAL_NIC_PREFIXES) ? 0 : 1;
    }

    private static boolean hasPrefix(String name, List<String> prefixes) {
        return prefixes.stream().anyMatch(name::startsWith);
    }

    // ---- 文本工具 ----

    private static int maxLength(Stream<String> texts) {
        return texts.mapToInt(String::length).max().orElse(0);
    }

    private static String padEnd(String text, int width) {
        return text.length() >= width ? text : text + " ".repeat(width - text.length());
    }

    private static String truncate(String text, int maxLength) {
        return text.length() > maxLength ? text.substring(0, maxLength - 1) + "…" : text;
    }
}
