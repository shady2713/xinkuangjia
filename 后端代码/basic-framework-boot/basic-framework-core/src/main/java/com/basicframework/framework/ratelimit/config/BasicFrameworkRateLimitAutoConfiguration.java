package com.basicframework.framework.ratelimit.config;

import com.basicframework.framework.ratelimit.core.aop.RateLimitAspect;
import com.basicframework.framework.security.config.SecurityProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 通用接口限流自动装配类。
 *
 * @author shady
 */
@AutoConfiguration
public class BasicFrameworkRateLimitAutoConfiguration {

    @Bean
    public RateLimitAspect rateLimitAspect(ObjectProvider<StringRedisTemplate> stringRedisTemplateProvider,
                                           ObjectProvider<SecurityProperties> securityPropertiesProvider) {
        return new RateLimitAspect(stringRedisTemplateProvider, securityPropertiesProvider);
    }
}
