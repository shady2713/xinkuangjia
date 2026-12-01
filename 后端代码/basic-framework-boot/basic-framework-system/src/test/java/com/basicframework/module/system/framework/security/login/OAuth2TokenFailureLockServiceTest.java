package com.basicframework.module.system.framework.security.login;

import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.security.config.SecurityProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_ATTEMPT_LOCKED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证 {@link OAuth2TokenFailureLockService} 按 clientId 与 IP 双维度锁定及成功清零。
 *
 * @author shady
 */
class OAuth2TokenFailureLockServiceTest {

    private SecurityProperties securityProperties;
    private OAuth2TokenFailureLockService lockService;

    @BeforeEach
    void setUp() {
        securityProperties = new SecurityProperties();
        securityProperties.getLoginLock().setEnabled(true);
        securityProperties.getLoginLock().setMaxFailures(3);
        securityProperties.getLoginLock().setFailureWindow(Duration.ofMinutes(10));
        securityProperties.getLoginLock().setLockDuration(Duration.ofMinutes(15));
        securityProperties.getSmsLoginLock().setIpMaxFailures(5);

        LoginAttemptStore store = new LoginAttemptStore(securityProperties, null);
        lockService = new OAuth2TokenFailureLockService(securityProperties, store);
    }

    @Test
    void locksClientIdAfterMaxFailuresAndClearsOnSuccess() {
        for (int i = 0; i < 3; i++) {
            lockService.recordFailure("demo-client", "203.0.113.10");
        }

        assertThatThrownBy(() -> lockService.assertNotLocked("demo-client", "203.0.113.11"))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_ATTEMPT_LOCKED.getCode()));
        // 不同 clientId 和不同 IP 不受影响
        assertThatCode(() -> lockService.assertNotLocked("other-client", "203.0.113.11"))
                .doesNotThrowAnyException();

        lockService.clearFailures("demo-client", "203.0.113.10");
        assertThatCode(() -> lockService.assertNotLocked("demo-client", "203.0.113.10"))
                .doesNotThrowAnyException();
    }

    @Test
    void locksSourceIpAcrossMultipleClientsEvenIfOneClientSucceeds() {
        for (int i = 0; i < 4; i++) {
            lockService.recordFailure("client-" + i, "198.51.100.20");
        }
        // 同 IP 的另一个合法客户端成功获取令牌不得重置该 IP 针对其他客户端的累计失败计数
        lockService.clearFailures("attacker-valid-client", "198.51.100.20");
        lockService.recordFailure("client-4", "198.51.100.20");

        assertThatThrownBy(() -> lockService.assertNotLocked("fresh-client", "198.51.100.20"))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_ATTEMPT_LOCKED.getCode()));
    }
}
