package com.basicframework.module.system.framework.security.login;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import com.basicframework.framework.security.config.SecurityProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Locale;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_ACCOUNT_LOCKED;

/**
 * 登录失败锁定服务，按账号统计连续失败次数并在达到阈值后临时锁定。
 *
 * <p>统计键只保存账号的 SHA-256 摘要，不把账号原文写入 Redis。锁定与计数都带 TTL，
 * 成功登录后同时清除失败计数和锁定标记。账号不存在时也按同一账号键计数，
 * 避免从锁定行为推断账号是否存在。Redis 不可用时的降级行为由
 * {@link LoginAttemptStore} 按配置统一处理。</p>
 *
 * @author shady
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginFailureLockService {

    /** 失败计数键前缀。 */
    private static final String FAILURE_KEY_PREFIX = "security:login:fail:";

    /** 锁定标记键前缀。 */
    private static final String LOCK_KEY_PREFIX = "security:login:lock:";

    private final SecurityProperties securityProperties;

    private final LoginAttemptStore loginAttemptStore;

    /**
     * 检查账号是否处于锁定期。
     *
     * @param username 登录账号
     * @return 已锁定返回 true
     */
    public boolean isLocked(String username) {
        return isLocked(null, username);
    }

    /**
     * 检查指定平台下的账号是否处于锁定期。
     *
     * @param platformType 管理平台类型；为空时使用默认命名空间
     * @param username 登录账号
     * @return 已锁定返回 true
     */
    public boolean isLocked(String platformType, String username) {
        if (!isEnabled()) {
            return false;
        }
        return loginAttemptStore.isLocked(formatLockKey(platformType, username));
    }

    /**
     * 在锁定时抛出带剩余分钟数的通用提示。
     *
     * @param username 登录账号
     * @throws com.basicframework.framework.common.exception.ServiceException 账号处于锁定期时抛出
     */
    public void assertNotLocked(String username) {
        assertNotLocked(null, username);
    }

    /**
     * 在指定平台下的账号处于锁定时抛出带剩余分钟数的通用提示。
     *
     * @param platformType 管理平台类型；为空时使用默认命名空间
     * @param username 登录账号
     * @throws com.basicframework.framework.common.exception.ServiceException 账号处于锁定期时抛出
     */
    public void assertNotLocked(String platformType, String username) {
        if (!isLocked(platformType, username)) {
            return;
        }
        throw exception(AUTH_LOGIN_ACCOUNT_LOCKED, resolveRemainingMinutes(platformType, username));
    }

    /**
     * 记录一次登录失败；达到阈值后写入锁定标记并清除失败计数。
     *
     * @param username 登录账号
     */
    public void recordFailure(String username) {
        recordFailure(null, username);
    }

    /**
     * 记录指定平台下的一次登录失败；达到阈值后写入锁定标记并清除失败计数。
     *
     * @param platformType 管理平台类型；为空时使用默认命名空间
     * @param username 登录账号
     */
    public void recordFailure(String platformType, String username) {
        if (!isEnabled()) {
            return;
        }
        String failureKey = formatFailureKey(platformType, username);
        long count = loginAttemptStore.incrementFailure(failureKey,
                securityProperties.getLoginLock().getFailureWindow());
        if (count < 0) {
            // 失败关闭策略下锁定检查会拒绝登录，无需依赖本次计数结果。
            return;
        }
        if (count >= securityProperties.getLoginLock().getMaxFailures()) {
            loginAttemptStore.lock(formatLockKey(platformType, username),
                    securityProperties.getLoginLock().getLockDuration());
            loginAttemptStore.delete(failureKey);
        }
    }

    /**
     * 登录成功后清除失败计数与锁定标记。
     *
     * @param username 登录账号
     */
    public void clearFailures(String username) {
        clearFailures(null, username);
    }

    /**
     * 登录成功后清除指定平台下的失败计数与锁定标记。
     *
     * @param platformType 管理平台类型；为空时使用默认命名空间
     * @param username 登录账号
     */
    public void clearFailures(String platformType, String username) {
        if (!isEnabled()) {
            return;
        }
        loginAttemptStore.delete(formatFailureKey(platformType, username));
        loginAttemptStore.delete(formatLockKey(platformType, username));
    }

    /**
     * 判断是否启用登录失败锁定。
     *
     * @return 启用返回 true
     */
    private boolean isEnabled() {
        return Boolean.TRUE.equals(securityProperties.getLoginLock().getEnabled());
    }

    /**
     * 解析剩余锁定分钟数，至少返回 1。
     *
     * @param platformType 管理平台类型
     * @param username 登录账号
     * @return 分钟数
     */
    private long resolveRemainingMinutes(String platformType, String username) {
        Duration configured = securityProperties.getLoginLock().getLockDuration();
        long seconds = loginAttemptStore.remainingSeconds(formatLockKey(platformType, username), configured);
        return Math.max(1L, (seconds + 59L) / 60L);
    }

    /**
     * 生成失败计数键。
     *
     * @param platformType 管理平台类型
     * @param username 登录账号
     * @return Redis 键
     */
    private String formatFailureKey(String platformType, String username) {
        return FAILURE_KEY_PREFIX + hashPrincipal(platformType, username);
    }

    /**
     * 生成锁定标记键。
     *
     * @param platformType 管理平台类型
     * @param username 登录账号
     * @return Redis 键
     */
    private String formatLockKey(String platformType, String username) {
        return LOCK_KEY_PREFIX + hashPrincipal(platformType, username);
    }

    /**
     * 对平台标识与账号做规范化并计算摘要，避免 Redis 键中出现账号原文并隔离双平台同名账号。
     *
     * @param platformType 管理平台类型；为空时不加平台前缀
     * @param username 登录账号
     * @return SHA-256 十六进制摘要
     */
    private String hashPrincipal(String platformType, String username) {
        String normalizedUser = StrUtil.trimToEmpty(username).toLowerCase(Locale.ROOT);
        String normalizedPlatform = StrUtil.trimToEmpty(platformType).toLowerCase(Locale.ROOT);
        String subject = normalizedPlatform.isEmpty() ? normalizedUser : normalizedPlatform + ":" + normalizedUser;
        return DigestUtil.sha256Hex(subject);
    }
}
