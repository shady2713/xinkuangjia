package com.basicframework.framework.ratelimit.core.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 通用接口限流注解，基于 Redis 原子计数窗口并支持本地兜底与失败关闭降级。
 *
 * @author shady
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RateLimit {

    /** 时间窗口内允许的最大请求次数。 */
    int count() default 60;

    /** 限流时间窗口（秒）。 */
    int windowSeconds() default 60;

    /** 业务键前缀；留空时默认使用类短名与方法名。 */
    String keyPrefix() default "";

    /** 限流维度，默认按客户端 IP。 */
    RateLimitKeyType keyType() default RateLimitKeyType.IP;
}
