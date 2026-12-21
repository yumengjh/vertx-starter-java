package com.yumg.modules.greeting;

import com.yumg.core.http.ErrorCode;

/**
 * greeting 模块的业务错误码。code 以模块名开头，保证全局唯一；发布后不要修改，前端依赖它显示文案。
 * 字段格式问题（必填、长度、范围）不需要单独的错误码，用 Validation 返回 VALIDATION_FAILED 和字段错误。
 */
public enum GreetingErrorCode implements ErrorCode {
    GREETING_NOT_FOUND(404, "Greeting not found");

    private final int httpStatus;
    private final String defaultMessage;

    GreetingErrorCode(int httpStatus, String defaultMessage) {
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
