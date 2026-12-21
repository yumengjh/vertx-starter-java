package com.yumg.core.http;

/**
 * 错误码：响应里的 {@code code} 字段，前端据此显示对应语言的文案，所以一旦发布就不要修改。
 *
 * <ul>
 *   <li>{@link #code()}：稳定的字符串标识，全大写下划线，如 {@code GREETING_NOT_FOUND}，全局唯一</li>
 *   <li>{@link #httpStatus()}：对应的 HTTP 状态码</li>
 *   <li>{@link #defaultMessage()}：默认英文描述，给开发者和日志看；抛异常时可以传入更具体的消息</li>
 * </ul>
 *
 * <p>通用错误码见 {@link CommonErrorCode}；业务模块在自己目录下定义枚举实现本接口，code 以模块名开头，
 * 例如 {@code modules/greeting/GreetingErrorCode.java} 里的 {@code GREETING_NOT_FOUND}。
 * 枚举实现时 {@code code()} 直接返回 {@code name()} 即可。
 *
 * <p>以后需要后端国际化时，可以直接把 code 当作翻译文件（messages_xx.properties）的 key。
 */
public interface ErrorCode {

    String code();

    int httpStatus();

    String defaultMessage();
}
