package com.basicframework.framework.ratelimit.core.aop;

import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants;
import com.basicframework.framework.ratelimit.core.annotation.RateLimit;
import com.basicframework.framework.ratelimit.core.annotation.RateLimitKeyType;
import com.basicframework.framework.security.config.RedisUnavailableStrategy;
import com.basicframework.framework.security.config.SecurityProperties;
import com.basicframework.framework.security.core.LoginUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 {@link RateLimitAspect} 的 Redis Lua 原子计数、本地兜底窗口、fail-closed 与三维度键隔离。
 *
 * @author shady
 */
class RateLimitAspectTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @SuppressWarnings("unchecked")
    void enforcesLocalFallbackLimitByIpAndUserDimensions() {
        ObjectProvider<StringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(null);
        ObjectProvider<SecurityProperties> propsProvider = mock(ObjectProvider.class);
        when(propsProvider.getIfAvailable()).thenReturn(new SecurityProperties());

        SampleEndpoint proxy = proxyWith(new RateLimitAspect(redisProvider, propsProvider));
        bindIp("203.0.113.10");

        assertThat(proxy.byIp()).isEqualTo("ok");
        assertThat(proxy.byIp()).isEqualTo("ok");
        assertThatThrownBy(proxy::byIp)
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(GlobalErrorCodeConstants.TOO_MANY_REQUESTS.getCode()));

        // 不同 IP 独立计数
        bindIp("203.0.113.11");
        assertThat(proxy.byIp()).isEqualTo("ok");

        // USER 维度按用户隔离
        setLoginUser(10L);
        assertThat(proxy.byUser()).isEqualTo("ok");
        assertThatThrownBy(proxy::byUser)
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(GlobalErrorCodeConstants.TOO_MANY_REQUESTS.getCode()));
        setLoginUser(20L);
        assertThat(proxy.byUser()).isEqualTo("ok");
    }

    @Test
    @SuppressWarnings("unchecked")
    void delegatesToRedisScriptAndFailsClosedWhenConfigured() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ObjectProvider<StringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(redis);
        SecurityProperties props = new SecurityProperties();
        props.setRedisUnavailableStrategy(RedisUnavailableStrategy.FAIL_CLOSED);
        ObjectProvider<SecurityProperties> propsProvider = mock(ObjectProvider.class);
        when(propsProvider.getIfAvailable()).thenReturn(props);

        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L, 3L);
        SampleEndpoint proxy = proxyWith(new RateLimitAspect(redisProvider, propsProvider));
        bindIp("198.51.100.1");

        assertThat(proxy.global()).isEqualTo("ok");
        assertThatThrownBy(proxy::global)
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(GlobalErrorCodeConstants.TOO_MANY_REQUESTS.getCode()));

        // Redis 异常且策略为 fail-closed 时立即拒绝
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenThrow(new IllegalStateException("redis down"));
        assertThatThrownBy(proxy::global)
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(GlobalErrorCodeConstants.TOO_MANY_REQUESTS.getCode()));
    }

    private static SampleEndpoint proxyWith(RateLimitAspect aspect) {
        AspectJProxyFactory factory = new AspectJProxyFactory(new SampleEndpoint());
        factory.setProxyTargetClass(true);
        factory.addAspect(aspect);
        return factory.getProxy();
    }

    private static void bindIp(String ip) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr(ip);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    private static void setLoginUser(Long userId) {
        LoginUser user = new LoginUser();
        user.setId(userId);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    public static class SampleEndpoint {
        @RateLimit(count = 2, windowSeconds = 60, keyPrefix = "test-ip", keyType = RateLimitKeyType.IP)
        public String byIp() {
            return "ok";
        }

        @RateLimit(count = 1, windowSeconds = 60, keyPrefix = "test-user", keyType = RateLimitKeyType.USER)
        public String byUser() {
            return "ok";
        }

        @RateLimit(count = 2, windowSeconds = 60, keyType = RateLimitKeyType.GLOBAL)
        public String global() {
            return "ok";
        }
    }
}
