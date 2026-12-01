package com.basicframework.module.system.controller.open.oauth2;

import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.pojo.CommonResult;
import com.basicframework.module.system.controller.open.oauth2.vo.OAuth2OpenTokenRespVO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;
import com.basicframework.module.system.framework.security.login.OAuth2TokenFailureLockService;
import com.basicframework.module.system.service.oauth2.OAuth2ClientService;
import com.basicframework.module.system.service.oauth2.OAuth2GrantService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDateTime;
import java.util.List;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_ATTEMPT_LOCKED;
import static com.basicframework.module.system.enums.ErrorCodeConstants.OAUTH2_CLIENT_CLIENT_SECRET_ERROR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证开放 OAuth2 令牌入口在进入 BCrypt 校验前执行失败锁定，并在失败累计、成功清零。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class OAuth2OpenControllerTest {

    @Mock
    private OAuth2ClientService oauth2ClientService;
    @Mock
    private OAuth2GrantService oauth2GrantService;
    @Mock
    private OAuth2TokenFailureLockService oauth2TokenFailureLockService;

    @InjectMocks
    private OAuth2OpenController controller;

    @Test
    void tokenRejectsLockedCallerBeforeClientVerification() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.5");
        doThrow(exception(AUTH_LOGIN_ATTEMPT_LOCKED, 15L))
                .when(oauth2TokenFailureLockService).assertNotLocked("demo-client", "203.0.113.5");

        assertThatThrownBy(() -> controller.token("client_credentials", "demo-client", "bad-secret", "read", request))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_ATTEMPT_LOCKED.getCode()));
        verifyNoInteractions(oauth2ClientService, oauth2GrantService);
    }

    @Test
    void tokenRecordsFailureOnInvalidSecretAndClearsOnSuccess() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.6");
        when(oauth2ClientService.validOAuthClientFromCache("demo-client", "wrong", "client_credentials", List.of("read")))
                .thenThrow(exception(OAUTH2_CLIENT_CLIENT_SECRET_ERROR));

        assertThatThrownBy(() -> controller.token("client_credentials", "demo-client", "wrong", "read", request))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(OAUTH2_CLIENT_CLIENT_SECRET_ERROR.getCode()));
        verify(oauth2TokenFailureLockService).recordFailure("demo-client", "203.0.113.6");
        verify(oauth2TokenFailureLockService, never()).clearFailures(any(), any());

        OAuth2AccessTokenDO token = new OAuth2AccessTokenDO();
        token.setAccessToken("open-tok");
        token.setExpiresTime(LocalDateTime.now().plusMinutes(30));
        when(oauth2ClientService.validOAuthClientFromCache("demo-client", "right", "client_credentials", List.of("read")))
                .thenReturn(null);
        when(oauth2GrantService.grantClientCredentials("demo-client", List.of("read"))).thenReturn(token);

        CommonResult<OAuth2OpenTokenRespVO> resp = controller.token(
                "client_credentials", "demo-client", "right", "read", request);
        assertThat(resp.getData().accessToken()).isEqualTo("open-tok");
        verify(oauth2TokenFailureLockService).clearFailures("demo-client", "203.0.113.6");
    }
}
