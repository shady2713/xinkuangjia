package com.basicframework.module.system.framework.captcha.config;

import cn.hutool.core.util.StrUtil;
import com.anji.captcha.config.AjCaptchaAutoConfiguration;
import com.anji.captcha.model.common.RepCodeEnum;
import com.anji.captcha.model.common.ResponseModel;
import com.anji.captcha.model.vo.CaptchaVO;
import com.anji.captcha.properties.AjCaptchaProperties;
import com.anji.captcha.service.CaptchaCacheService;
import com.anji.captcha.service.CaptchaService;
import com.anji.captcha.service.impl.CaptchaServiceFactory;
import com.anji.captcha.util.ImageUtils;
import com.basicframework.module.system.framework.captcha.core.RedisCaptchaServiceImpl;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.InputStream;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 验证码的配置类
 *
 * @author shady
 */
@Configuration(proxyBeanMethods = false)
@ImportAutoConfiguration(AjCaptchaAutoConfiguration.class) // 目的：解决 aj-captcha 针对 SpringBoot 3.X 自动配置不生效的问题
public class BasicFrameworkCaptchaConfiguration {

    /**
     * 完成 captchaCacheService 对应的业务处理。
     *
     * @param config 配置参数
     * @param stringRedisTemplate stringRedis模板参数
     * @return 方法处理结果
     */
    @Bean(name = "AjCaptchaCacheService")
    @Primary
    public CaptchaCacheService captchaCacheService(AjCaptchaProperties config,
                                                   StringRedisTemplate stringRedisTemplate) {
        CaptchaCacheService captchaCacheService = CaptchaServiceFactory.getCache(config.getCacheType().name());
        if (captchaCacheService instanceof RedisCaptchaServiceImpl) {
            ((RedisCaptchaServiceImpl) captchaCacheService).setStringRedisTemplate(stringRedisTemplate);
        }
        return captchaCacheService;
    }

    /**
     * 为默认装配的 {@link CaptchaService} 包装 Redis 原子一次性消费保护，消除 aj-captcha 在高并发下的 exists+delete 重放竞态。
     *
     * @param config aj-captcha 配置
     * @return Bean 后置处理器
     */
    @Bean
    public static BeanPostProcessor atomicCaptchaServicePostProcessor(AjCaptchaProperties config) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof CaptchaService delegate && !(bean instanceof AtomicCaptchaServiceProxy)) {
                    return new AtomicCaptchaServiceProxy(delegate, config.getCacheType().name());
                }
                return bean;
            }
        };
    }

    /**
     * 原子一次性验证码核验代理，确保同一题目令牌与二次校验票据均不可被并发请求重复消费。
     */
    private static final class AtomicCaptchaServiceProxy implements CaptchaService {

        private static final long CHECK_CLAIM_TTL_SECONDS = 120L;
        private final CaptchaService delegate;
        private final String cacheType;

        private AtomicCaptchaServiceProxy(CaptchaService delegate, String cacheType) {
            this.delegate = delegate;
            this.cacheType = cacheType;
        }

        @Override
        public void init(Properties config) {
            delegate.init(config);
        }

        @Override
        public ResponseModel get(CaptchaVO captchaVO) {
            return delegate.get(captchaVO);
        }

        @Override
        public ResponseModel check(CaptchaVO captchaVO) {
            if (captchaVO != null && StrUtil.isNotBlank(captchaVO.getToken())) {
                CaptchaCacheService cache = CaptchaServiceFactory.getCache(cacheType);
                if (cache instanceof RedisCaptchaServiceImpl redisCache
                        && !redisCache.tryClaimToken("captcha:check:once:" + captchaVO.getToken(), CHECK_CLAIM_TTL_SECONDS)) {
                    return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_INVALID);
                }
            }
            return delegate.check(captchaVO);
        }

        @Override
        public ResponseModel verification(CaptchaVO captchaVO) {
            if (captchaVO == null || StrUtil.isBlank(captchaVO.getCaptchaVerification())) {
                return RepCodeEnum.NULL_ERROR.parseError("captchaVerification");
            }
            CaptchaCacheService cache = CaptchaServiceFactory.getCache(cacheType);
            if (cache instanceof RedisCaptchaServiceImpl redisCache) {
                String secondKey = com.basicframework.module.system.framework.captcha.core.AdminDefaultBlockPuzzleCaptchaServiceImpl
                        .secondCaptchaKey(captchaVO.getCaptchaVerification());
                if (StrUtil.isBlank(redisCache.getAndDelete(secondKey))) {
                    return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_INVALID);
                }
                return ResponseModel.success();
            }
            synchronized (this) {
                return delegate.verification(captchaVO);
            }
        }

        @Override
        public String captchaType() {
            return delegate.captchaType();
        }

        @Override
        public void destroy(Properties config) {
            delegate.destroy(config);
        }
    }

    /**
     * 完成 captchaJigsawImageCacheLoader 对应的业务处理。
     *
     * @return 方法处理结果
     */
    @Bean
    public SmartInitializingSingleton captchaJigsawImageCacheLoader() {
        return () -> {
            try {
                Map<String, String> originalImages = loadCaptchaImages("classpath*:captcha/jigsaw/original/*.png");
                if (!originalImages.isEmpty()) {
                    // 使用和 aj-captcha 默认图库一致的文件名覆盖缓存，避免随机命中依赖包中的旧素材。
                    ImageUtils.cacheBootImage(originalImages, Map.of(), Map.of());
                }
            } catch (Exception exception) {
                // 验证码背景属于登录关键路径，加载失败时直接阻止启动，避免回退到依赖包默认素材。
                throw new IllegalStateException("登录滑块验证码自定义背景加载失败", exception);
            }
        };
    }

    /**
     * 加载CaptchaImages。
     */
    private Map<String, String> loadCaptchaImages(String locationPattern) throws Exception {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources(locationPattern);
        Map<String, String> imageMap = new LinkedHashMap<>(resources.length);
        for (Resource resource : resources) {
            String filename = resource.getFilename();
            if (filename == null || !resource.isReadable()) {
                continue;
            }
            try (InputStream inputStream = resource.getInputStream()) {
                // aj-captcha 的图片缓存以 Base64 字符串保存，这里统一转换后写入启动缓存。
                imageMap.put(filename, Base64.getEncoder().encodeToString(inputStream.readAllBytes()));
            }
        }
        return imageMap;
    }

}
