package com.yumg.core.logging;

import ch.qos.logback.classic.AsyncAppender;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.JsonEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.ConsoleAppender;
import com.yumg.core.config.AppConfig;
import org.slf4j.LoggerFactory;

/**
 * 按配置调整日志：应用日志级别、输出格式（text / json）。
 *
 * <p>日志系统在程序启动时就按 logback.xml 初始化好了（文本格式、异步输出），读取配置之后再调用 {@link #apply}：
 * <ul>
 *   <li>{@code logging.level}：调整 {@code com.yumg} 包的级别</li>
 *   <li>{@code logging.format = json}：用 logback 自带的 JsonEncoder 替换文本输出，每行一个 JSON，方便日志系统采集</li>
 * </ul>
 *
 * 所有输出都经过 AsyncAppender，业务线程不会被控制台 I/O 阻塞；停机时调用 {@link #shutdown} 把队列里的日志写完。
 * 访问日志用单独的队列，队列满时丢弃而不是等待，输出跟不上时也不会卡住 event loop。
 */
public final class LoggingSetup {

    private static final String APP_LOGGER = "com.yumg";
    private static final String ACCESS_LOGGER = "http.access";

    /** logback.xml 里定义的异步文本输出：应用日志（队列满时阻塞，不丢）和访问日志（队列满时丢弃）。 */
    private static final String TEXT_APPENDER = "ASYNC";
    private static final String ACCESS_TEXT_APPENDER = "ACCESS_ASYNC";
    private static final String JSON_APPENDER = "ASYNC_JSON";
    private static final String ACCESS_JSON_APPENDER = "ACCESS_ASYNC_JSON";

    /** 与 logback.xml 里的设置保持一致。 */
    private static final int QUEUE_SIZE = 8192;

    private LoggingSetup() {
    }

    public static void apply(AppConfig.Logging config) {
        LoggerContext context = loggerContext();
        if (context == null) {
            return;
        }
        context.getLogger(APP_LOGGER).setLevel(Level.toLevel(config.level()));

        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        if (config.json() && root.getAppender(JSON_APPENDER) == null) {
            switchToJson(context, root);
        }
    }

    /** 停止日志系统：把异步队列里剩余的日志写完。在进程退出前调用。 */
    public static void shutdown() {
        LoggerContext context = loggerContext();
        if (context != null) {
            context.stop();
        }
    }

    /** 日志实现不是 logback 时（如测试里换了实现）返回 null，什么也不做。 */
    private static LoggerContext loggerContext() {
        return LoggerFactory.getILoggerFactory() instanceof LoggerContext context ? context : null;
    }

    /** 应用日志和访问日志都换成 JSON 输出。 */
    private static void switchToJson(LoggerContext context, Logger root) {
        ConsoleAppender<ILoggingEvent> console = jsonConsole(context);
        // 先挂上 JSON 输出，再摘掉文本输出，切换过程中不丢日志。
        switchAppender(root, TEXT_APPENDER, asyncAppender(context, JSON_APPENDER, console, false));
        switchAppender(context.getLogger(ACCESS_LOGGER), ACCESS_TEXT_APPENDER,
            asyncAppender(context, ACCESS_JSON_APPENDER, console, true));
    }

    private static void switchAppender(Logger logger, String from, AsyncAppender to) {
        logger.addAppender(to);
        Appender<ILoggingEvent> old = logger.getAppender(from);
        if (old != null) {
            logger.detachAppender(old);
            old.stop();
        }
    }

    /** 应用日志和访问日志共用一个 JSON 控制台输出，ConsoleAppender 按条加锁，两个队列写入时不会交错。 */
    private static ConsoleAppender<ILoggingEvent> jsonConsole(LoggerContext context) {
        JsonEncoder encoder = new JsonEncoder();
        encoder.setContext(context);
        // 只保留排查问题需要的字段：timestamp、level、threadName、loggerName、mdc（traceId）、kvpList、formattedMessage、throwable。
        encoder.setWithSequenceNumber(false);
        encoder.setWithNanoseconds(false);
        encoder.setWithContext(false);
        encoder.setWithArguments(false);
        encoder.setWithMessage(false);
        encoder.setWithFormattedMessage(true);
        encoder.start();

        ConsoleAppender<ILoggingEvent> console = new ConsoleAppender<>();
        console.setContext(context);
        console.setName("CONSOLE_JSON");
        console.setEncoder(encoder);
        console.start();
        return console;
    }

    /** @param neverBlock 队列满时是否丢弃日志而不是等待（访问日志为 true） */
    private static AsyncAppender asyncAppender(
        LoggerContext context, String name, ConsoleAppender<ILoggingEvent> target, boolean neverBlock) {
        AsyncAppender appender = new AsyncAppender();
        appender.setContext(context);
        appender.setName(name);
        appender.setQueueSize(QUEUE_SIZE);
        appender.setDiscardingThreshold(0);
        appender.setNeverBlock(neverBlock);
        appender.addAppender(target);
        appender.start();
        return appender;
    }
}
