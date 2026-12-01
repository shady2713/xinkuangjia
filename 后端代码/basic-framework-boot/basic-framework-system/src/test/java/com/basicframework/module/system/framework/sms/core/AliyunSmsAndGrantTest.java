package com.basicframework.module.system.framework.sms.core;

import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.util.http.HttpUtils;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;
import com.basicframework.module.system.enums.sms.SmsSceneEnum;
import com.basicframework.module.system.framework.sms.config.AliyunSmsProperties;
import com.basicframework.module.system.service.oauth2.OAuth2GrantServiceImpl;
import com.basicframework.module.system.service.oauth2.OAuth2TokenService;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * 验证 {@link AliyunSmsSender} 签名发送/降级逻辑及 {@link OAuth2GrantServiceImpl} 授权委托。
 *
 * @author shady
 */
class AliyunSmsAndGrantTest {

    @Test
    void skipsWhenDisabledValidatesTemplateAndSignsAliyunRequest() {
        AliyunSmsProperties props = new AliyunSmsProperties();
        props.setEnabled(false);
        AliyunSmsSender sender = new AliyunSmsSender(props);
        sender.sendCode("13800138000", SmsSceneEnum.ADMIN_MEMBER_LOGIN, "123456");

        props.setEnabled(true);
        assertThatThrownBy(() -> sender.sendCode("13800138000", SmsSceneEnum.ADMIN_MEMBER_LOGIN, "123456"))
                .isInstanceOf(ServiceException.class);

        props.setAccessKeyId("ak-test");
        props.setAccessKeySecret("sk-test");
        props.setSignName("测试签名");
        props.setLoginTemplateCode("SMS_1001");
        props.setResetPasswordTemplateCode("SMS_1002");

        try (MockedStatic<HttpUtils> http = mockStatic(HttpUtils.class)) {
            http.when(() -> HttpUtils.post(contains("SMS_1001"), anyMap(), anyString()))
                    .thenReturn("{\"Code\":\"OK\",\"Message\":\"OK\"}");
            sender.sendCode("13800138000", SmsSceneEnum.ADMIN_MEMBER_LOGIN, "654321");

            http.when(() -> HttpUtils.post(contains("SMS_1002"), anyMap(), anyString()))
                    .thenReturn("{\"Code\":\"isv.MOBILE_NUMBER_ILLEGAL\",\"Message\":\"invalid\",\"RequestId\":\"r1\"}");
            assertThatThrownBy(() -> sender.sendCode("13800", SmsSceneEnum.ADMIN_MEMBER_RESET_PASSWORD, "654321"))
                    .isInstanceOf(ServiceException.class);
        }
    }

    @Test
    void delegatesClientCredentialsGrantToTokenService() {
        OAuth2TokenService tokenService = mock(OAuth2TokenService.class);
        OAuth2GrantServiceImpl grantService = new OAuth2GrantServiceImpl();
        ReflectionTestUtils.setField(grantService, "oauth2TokenService", tokenService);

        OAuth2AccessTokenDO token = new OAuth2AccessTokenDO();
        token.setAccessToken("cc-token");
        when(tokenService.createClientAccessToken("client-a", List.of("read"))).thenReturn(token);

        assertThat(grantService.grantClientCredentials("client-a", List.of("read"))).isSameAs(token);
    }
}
