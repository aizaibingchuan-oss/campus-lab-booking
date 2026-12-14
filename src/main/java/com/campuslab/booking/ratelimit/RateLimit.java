package com.campuslab.booking.ratelimit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 基于 Redis Lua 令牌桶的分布式接口限流注解。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {
    /** 业务资源名称（用于拼装 Redis Key 与 Prometheus 标签）。 */
    String resource();

    /** 令牌桶最大突发容量。 */
    int capacity() default 10;

    /** 每秒补充令牌速率。 */
    double refillPerSec() default 5.0;

    /** Redis 不可用时是否拒绝（false 表示降级放行，交由下游核心链路裁决）。 */
    boolean failClosed() default false;
}
