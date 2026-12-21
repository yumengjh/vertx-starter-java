package com.yumg.core.http;

/**
 * 分页请求：查询参数 {@code page}（从 1 开始，默认 1）和 {@code size}（默认 {@link #DEFAULT_SIZE}，最大 {@link #MAX_SIZE}），
 * 由 {@link Requests#pageRequest} 读取和校验。列表接口的返回值见 {@link Page}。
 */
public record PageRequest(int page, int size) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    /** 数据库查询用的偏移量：{@code LIMIT size OFFSET offset}。 */
    public long offset() {
        return (long) (page - 1) * size;
    }
}
