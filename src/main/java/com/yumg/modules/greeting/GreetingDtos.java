package com.yumg.modules.greeting;

import com.yumg.core.http.Required;

/** greeting 模块的请求和响应结构。 */
public final class GreetingDtos {

    private GreetingDtos() {
    }

    /** @param times 可选，不传时为 1 */
    public record CreateGreetingRequest(@Required String name, Integer times) {

        public CreateGreetingRequest {
            if (times == null) {
                times = 1;
            }
        }
    }

    public record Greeting(String id, String message, int times) {
    }

    public record Hello(String message) {
    }
}
