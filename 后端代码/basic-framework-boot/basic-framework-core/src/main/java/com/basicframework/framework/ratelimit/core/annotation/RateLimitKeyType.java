package com.basicframework.framework.ratelimit.core.annotation;

/**
 * 限流维度枚举。
 *
 * @author shady
 */
public enum RateLimitKeyType {

    /** 按可信代理还原后的客户端 IP 维度限流。 */
    IP,

    /** 按当前登录用户编号维度限流（未登录时回退 IP）。 */
    USER,

    /** 接口全局维度限流。 */
    GLOBAL
}
