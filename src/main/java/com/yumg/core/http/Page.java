package com.yumg.core.http;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.function.Function;

/**
 * 一页数据，所有列表接口统一返回这个结构：
 * {@code {"items": [...], "page": 1, "size": 20, "total": 135, "totalPages": 7}}。
 *
 * <pre>{@code
 * public Page<User> list(PageRequest page) {
 *     return Page.of(repository.findPage(page.offset(), page.size()), page, repository.count());
 * }
 * }</pre>
 */
public record Page<T>(List<T> items, int page, int size, long total) {

    public Page {
        items = List.copyOf(items);
    }

    public static <T> Page<T> of(List<T> items, PageRequest request, long total) {
        return new Page<>(items, request.page(), request.size(), total);
    }

    @JsonProperty
    public long totalPages() {
        return total == 0 ? 0 : (total + size - 1) / size;
    }

    public <R> Page<R> map(Function<? super T, ? extends R> transform) {
        return new Page<>(items.stream().<R>map(transform).toList(), page, size, total);
    }
}
