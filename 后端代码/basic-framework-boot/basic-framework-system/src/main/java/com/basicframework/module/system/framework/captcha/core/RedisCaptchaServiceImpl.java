package com.basicframework.module.system.framework.captcha.core;

import com.anji.captcha.service.CaptchaCacheService;
import lombok.Setter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redis 实现验证码的存储
 *
 * @author shady
 */
@Setter
public class RedisCaptchaServiceImpl implements CaptchaCacheService {

    /** 频率限制计数键缺少过期时间时的兜底 TTL（秒），防止键永久滞留。 */
    private static final long DEFAULT_INCREMENT_TTL_SECONDS = 300L;

    private static final DefaultRedisScript<Long> INCREMENT_WITH_TTL_SCRIPT = new DefaultRedisScript<>(
            "local count = redis.call('INCRBY', KEYS[1], tonumber(ARGV[1]))\n"
                    + "if redis.call('TTL', KEYS[1]) < 0 then\n"
                    + "  redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2]))\n"
                    + "end\n"
                    + "return count",
            Long.class);

    private StringRedisTemplate stringRedisTemplate;

    /**
     * 解析并返回当前业务类型。
     *
     * @return 方法处理结果
     */
    @Override
    public String type() {
        return "redis";
    }

    /**
     * 设置目标数据。
     *
     * @param key key 参数
     * @param value 待处理值
     * @param expiresInSeconds expiresInSeconds 参数
     */
    @Override
    public void set(String key, String value, long expiresInSeconds) {
        stringRedisTemplate.opsForValue().set(key, value, expiresInSeconds, TimeUnit.SECONDS);
    }

    /**
     * 判断目标数据是否存在。
     *
     * @param key key 参数
     * @return 业务条件成立时返回 true，否则返回 false
     */
    @Override
    public boolean exists(String key) {
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(key));
    }

    /**
     * 删除目标数据。
     *
     * @param key key 参数
     */
    @Override
    public void delete(String key) {
        stringRedisTemplate.delete(key);
    }

    /**
     * 获取目标数据。
     *
     * @param key key 参数
     * @return 查询或转换后的结果
     */
    @Override
    public String get(String key) {
        return stringRedisTemplate.opsForValue().get(key);
    }

    /**
     * 原子读取并删除目标键值，消除验证码校验时的并发重放窗口。
     *
     * @param key 键名
     * @return 删除前的值；不存在时返回 {@code null}
     */
    public String getAndDelete(String key) {
        return stringRedisTemplate.opsForValue().getAndDelete(key);
    }

    /**
     * 原子声明一次性令牌消费权（SET NX EX），用于串行化同一验证码令牌的并发核验。
     *
     * @param key 声明键名
     * @param expiresInSeconds 键有效期（秒）
     * @return 首次声明成功返回 true，已被并发占用返回 false
     */
    public boolean tryClaimToken(String key, long expiresInSeconds) {
        return Boolean.TRUE.equals(
                stringRedisTemplate.opsForValue().setIfAbsent(key, "1", expiresInSeconds, TimeUnit.SECONDS));
    }

    /**
     * 对目标数值执行原子递增，并在键缺失 TTL 时补设兜底过期时间。
     *
     * @param key key 参数
     * @param val val 参数
     * @return 递增后的数值
     */
    @Override
    public Long increment(String key, long val) {
        return stringRedisTemplate.execute(INCREMENT_WITH_TTL_SCRIPT,
                Collections.singletonList(key),
                String.valueOf(val),
                String.valueOf(DEFAULT_INCREMENT_TTL_SECONDS));
    }

}
