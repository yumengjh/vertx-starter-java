package com.yumg.modules.greeting;

import com.yumg.modules.greeting.GreetingDtos.Greeting;
import java.util.List;
import java.util.Optional;

/**
 * 数据访问接口。接入数据库时新增一个实现（例如基于 JDBC 或 vertx-pg-client），在 GreetingModule 里替换即可。
 * 方法都是同步的：调用方运行在虚拟线程上，JDBC 可以直接用，Vert.x 客户端用 {@code future.await()}。
 */
public interface GreetingRepository {

    /** 按创建时间排序的一页数据。 */
    List<Greeting> findPage(long offset, int limit);

    long count();

    Optional<Greeting> findById(String id);

    Greeting save(String message, int times);

    boolean deleteById(String id);
}
