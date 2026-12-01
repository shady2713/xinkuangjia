package com.basicframework.framework.ratelimit.core.aop;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants;
import com.basicframework.framework.common.util.servlet.ServletUtils;
import com.basicframework.framework.ratelimit.core.annotation.RateLimit;
import com.basicframework.framework.ratelimit.core.annotation.RateLimitKeyType;
import com.basicframework.framework.security.config.RedisUnavailableStrategy;
import com.basicframework.framework.security.config.SecurityProperties;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;

/**
 * 通用接口限流切面：优先执行 Redis Lua 原子计数窗口，Redis 不可用时按
 * {@link SecurityProperties#getRedisUnavailableStrategy()} 降级为有界本地窗口或 fail-closed 拒绝。
 *
 * @author shady
 */
@Aspect
@Slf4j
@RequiredArgsConstructor
public class RateLimitAspect {

    private static final String REDIS_KEY_PREFIX = "security:rate-limit:";
    private static final int LOCAL_MAX_ENTRIES = 10_000;

    /** 原子自增并在首次写入时设置毫秒 TTL，返回当前窗口内累计请求数。 */
    private static final DefaultRedisScript<Long> INCREMENT_SCRIPT = buildIncrementScript();

    private final ObjectProvider<StringRedisTemplate> stringRedisTemplateProvider;
    private final ObjectProvider<SecurityProperties> securityPropertiesProvider;
    private final Map<String, LocalWindow> localWindows = new ConcurrentHashMap<>();

    @Before("@annotation(rateLimit)")
    public void before(JoinPoint joinPoint, RateLimit rateLimit) {
        int maxCount = Math.max(1, rateLimit.count());
        int windowSeconds = Math.max(1, rateLimit.windowSeconds());
        String key = buildRateLimitKey(joinPoint, rateLimit);

        long currentCount = incrementCounter(key, windowSeconds * 1000L);
        if (currentCount < 0 || currentCount > maxCount) {
            throw exception(GlobalErrorCodeConstants.TOO_MANY_REQUESTS);
        }
    }

    private long incrementCounter(String key, long windowMillis) {
        StringRedisTemplate redisTemplate = stringRedisTemplateProvider != null
                ? stringRedisTemplateProvider.getIfAvailable() : null;
        if (redisTemplate != null) {
            try {
                Long count = redisTemplate.execute(INCREMENT_SCRIPT, Collections.singletonList(key),
                        String.valueOf(windowMillis));
                if (count != null) {
                    return count;
                }
            } catch (Exception ex) {
                log.warn("[rate-limit][Redis 限流执行不可用: {}]", ex.getClass().getSimpleName());
            }
        }
        if (isFailClosed()) {
            return -1L;
        }
        return incrementLocal(key, windowMillis);
    }

    private long incrementLocal(String key, long windowMillis) {
        long now = System.currentTimeMillis();
        if (localWindows.size() >= LOCAL_MAX_ENTRIES) {
            localWindows.entrySet().removeIf(entry -> entry.getValue().expiresAt <= now);
            if (localWindows.size() >= LOCAL_MAX_ENTRIES) {
                return -1L;
            }
        }
        LocalWindow window = localWindows.compute(key, (k, existing) -> {
            if (existing == null || existing.expiresAt <= now) {
                return new LocalWindow(now + windowMillis, new AtomicInteger(1));
            }
            existing.counter.incrementAndGet();
            return existing;
        });
        return window.counter.get();
    }

    private boolean isFailClosed() {
        SecurityProperties props = securityPropertiesProvider != null
                ? securityPropertiesProvider.getIfAvailable() : null;
        return props != null && props.getRedisUnavailableStrategy() == RedisUnavailableStrategy.FAIL_CLOSED;
    }

    private String buildRateLimitKey(JoinPoint joinPoint, RateLimit rateLimit) {
        String prefix = StrUtil.isNotBlank(rateLimit.keyPrefix())
                ? rateLimit.keyPrefix().trim()
                : joinPoint.getSignature().getDeclaringType().getSimpleName() + ":" + joinPoint.getSignature().getName();
        String subject = resolveSubject(rateLimit.keyType());
        return REDIS_KEY_PREFIX + prefix + ":" + DigestUtil.sha256Hex(subject.toLowerCase(Locale.ROOT));
    }

    private String resolveSubject(RateLimitKeyType keyType) {
        if (keyType == RateLimitKeyType.GLOBAL) {
            return "global";
        }
        if (keyType == RateLimitKeyType.USER) {
            Long userId = SecurityFrameworkUtils.getLoginUserId();
            if (userId != null) {
                return "user:" + userId;
            }
        }
        HttpServletRequest request = ServletUtils.getRequest();
        String ip = request != null ? ServletUtils.getClientIP(request) : "unknown";
        return "ip:" + StrUtil.blankToDefault(ip, "unknown");
    }

    private static DefaultRedisScript<Long> buildIncrementScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setResultType(Long.class);
        script.setScriptText(
                "local current = redis.call('INCR', KEYS[1]); "
                        + "if current == 1 or redis.call('PTTL', KEYS[1]) < 0 then "
                        + "redis.call('PEXPIRE', KEYS[1], ARGV[1]); end; "
                        + "return current;");
        return script;
    }

    private record LocalWindow(long expiresAt, AtomicInteger counter) {
    }
}
