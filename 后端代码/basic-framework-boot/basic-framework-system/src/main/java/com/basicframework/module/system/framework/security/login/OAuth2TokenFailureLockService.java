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
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_ATTEMPT_LOCKED;

/**
 * 开放 OAuth2 客户端令牌接口失败锁定服务，按 {@code clientId} 和客户端 IP 双维度防爆破与 BCrypt CPU 耗尽。
 *
 * <p>统计键仅保存 SHA-256 摘要，不写入原始客户端编号、密钥或 IP；Redis 不可用时复用
 * {@link LoginAttemptStore} 的统一降级策略（{@code local-fallback} / {@code fail-closed}）。</p>
 *
 * @author shady
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OAuth2TokenFailureLockService {

    /** 客户端维度失败计数键前缀。 */
    private static final String CLIENT_FAILURE_KEY_PREFIX = "security:oauth2-token:fail:client:";

    /** 客户端维度锁定标记键前缀。 */
    private static final String CLIENT_LOCK_KEY_PREFIX = "security:oauth2-token:lock:client:";

    /** IP 维度失败计数键前缀。 */
    private static final String IP_FAILURE_KEY_PREFIX = "security:oauth2-token:fail:ip:";

    /** IP 维度锁定标记键前缀。 */
    private static final String IP_LOCK_KEY_PREFIX = "security:oauth2-token:lock:ip:";

    private final SecurityProperties securityProperties;

    private final LoginAttemptStore loginAttemptStore;

    /**
     * 校验客户端编号或来源 IP 是否处于锁定期，命中时立即拒绝，避免进入 BCrypt 密钥校验。
     *
     * @param clientId 客户端编号
     * @param clientIp 可信代理还原后的客户端 IP，允许为空
     */
    public void assertNotLocked(String clientId, String clientIp) {
        if (!isEnabled()) {
            return;
        }
        if (StrUtil.isNotBlank(clientId) && loginAttemptStore.isLocked(formatClientLockKey(clientId))) {
            throw exception(AUTH_LOGIN_ATTEMPT_LOCKED, resolveRemainingMinutes(formatClientLockKey(clientId)));
        }
        if (StrUtil.isNotBlank(clientIp) && loginAttemptStore.isLocked(formatIpLockKey(clientIp))) {
            throw exception(AUTH_LOGIN_ATTEMPT_LOCKED, resolveRemainingMinutes(formatIpLockKey(clientIp)));
        }
    }

    /**
     * 记录一次 OAuth2 客户端凭据校验失败；任一维度达到阈值后写入锁定标记。
     *
     * @param clientId 客户端编号
     * @param clientIp 可信代理还原后的客户端 IP，允许为空
     */
    public void recordFailure(String clientId, String clientIp) {
        if (!isEnabled()) {
            return;
        }
        SecurityProperties.LoginLock loginLock = securityProperties.getLoginLock();
        int clientMaxFailures = Math.max(1, loginLock.getMaxFailures());
        int ipMaxFailures = Math.max(clientMaxFailures, securityProperties.getSmsLoginLock().getIpMaxFailures());
        if (StrUtil.isNotBlank(clientId)) {
            recordDimensionFailure(formatClientFailureKey(clientId), formatClientLockKey(clientId),
                    clientMaxFailures, loginLock);
        }
        if (StrUtil.isNotBlank(clientIp)) {
            recordDimensionFailure(formatIpFailureKey(clientIp), formatIpLockKey(clientIp),
                    ipMaxFailures, loginLock);
        }
    }

    /**
     * 令牌签发成功后仅清除该客户端自身的失败计数与锁定标记；不重置来源 IP 计数，
     * 防止持有单个合法客户端的攻击者借成功请求清零同 IP 针对其他客户端的爆破计数。
     *
     * @param clientId 客户端编号
     * @param clientIp 可信代理还原后的客户端 IP，允许为空
     */
    public void clearFailures(String clientId, String clientIp) {
        if (!isEnabled()) {
            return;
        }
        if (StrUtil.isNotBlank(clientId)) {
            loginAttemptStore.delete(formatClientFailureKey(clientId));
            loginAttemptStore.delete(formatClientLockKey(clientId));
        }
    }

    private void recordDimensionFailure(String failureKey, String lockKey,
                                        int maxFailures, SecurityProperties.LoginLock config) {
        long count = loginAttemptStore.incrementFailure(failureKey, config.getFailureWindow());
        if (count < 0) {
            return;
        }
        if (count >= maxFailures) {
            loginAttemptStore.lock(lockKey, config.getLockDuration());
            loginAttemptStore.delete(failureKey);
        }
    }

    private boolean isEnabled() {
        return Boolean.TRUE.equals(securityProperties.getLoginLock().getEnabled());
    }

    private long resolveRemainingMinutes(String lockKey) {
        Duration configured = securityProperties.getLoginLock().getLockDuration();
        long seconds = loginAttemptStore.remainingSeconds(lockKey, configured);
        return Math.max(1L, (seconds + 59L) / 60L);
    }

    private String formatClientFailureKey(String clientId) {
        return CLIENT_FAILURE_KEY_PREFIX + hashValue(clientId);
    }

    private String formatClientLockKey(String clientId) {
        return CLIENT_LOCK_KEY_PREFIX + hashValue(clientId);
    }

    private String formatIpFailureKey(String clientIp) {
        return IP_FAILURE_KEY_PREFIX + hashValue(clientIp);
    }

    private String formatIpLockKey(String clientIp) {
        return IP_LOCK_KEY_PREFIX + hashValue(clientIp);
    }

    private String hashValue(String value) {
        return DigestUtil.sha256Hex(StrUtil.trimToEmpty(value).toLowerCase(Locale.ROOT));
    }
}
