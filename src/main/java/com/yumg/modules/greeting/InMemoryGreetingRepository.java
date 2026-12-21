package com.yumg.modules.greeting;

import com.yumg.modules.greeting.GreetingDtos.Greeting;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 示例用的内存实现。模块全局只有一份，会被多个请求的虚拟线程同时访问，所以用并发容器。
 */
public final class InMemoryGreetingRepository implements GreetingRepository {

    private record Entry(long seq, Greeting greeting) {
    }

    private final Map<String, Entry> store = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    @Override
    public List<Greeting> findPage(long offset, int limit) {
        return store.values().stream()
            .sorted(Comparator.comparingLong(Entry::seq))
            .skip(offset)
            .limit(limit)
            .map(Entry::greeting)
            .toList();
    }

    @Override
    public long count() {
        return store.size();
    }

    @Override
    public Optional<Greeting> findById(String id) {
        return Optional.ofNullable(store.get(id)).map(Entry::greeting);
    }

    @Override
    public Greeting save(String message, int times) {
        Greeting greeting = new Greeting(UUID.randomUUID().toString(), message, times);
        store.put(greeting.id(), new Entry(sequence.incrementAndGet(), greeting));
        return greeting;
    }

    @Override
    public boolean deleteById(String id) {
        return store.remove(id) != null;
    }
}
