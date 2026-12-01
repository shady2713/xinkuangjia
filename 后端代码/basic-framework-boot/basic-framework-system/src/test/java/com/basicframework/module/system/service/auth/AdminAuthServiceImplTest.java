package com.basicframework.module.system.service.auth;

import com.anji.captcha.model.common.ResponseModel;
import com.anji.captcha.service.CaptchaService;
import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.module.system.service.sms.SmsCodeService;
import com.basicframework.module.system.controller.admin.auth.vo.AuthLoginReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthLoginRespVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthResetPasswordReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthSmsLoginReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthSmsSendReqVO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.logger.LoginLogTypeEnum;
import com.basicframework.module.system.enums.logger.LoginResultEnum;
import com.basicframework.module.system.enums.oauth2.OAuth2ClientConstants;
import com.basicframework.module.system.enums.sms.SmsSceneEnum;
import com.basicframework.module.system.framework.security.audit.SecurityAuditService;
import com.basicframework.module.system.framework.security.login.LoginFailureLockService;
import com.basicframework.module.system.framework.security.login.SmsLoginFailureLockService;
import com.basicframework.module.system.service.logger.LoginLogService;
import com.basicframework.module.system.service.oauth2.OAuth2TokenService;
import com.basicframework.module.system.service.user.AdminUserService;
import com.basicframework.framework.common.util.servlet.ServletUtils;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_ACCOUNT_LOCKED;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_ATTEMPT_LOCKED;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_BAD_CREDENTIALS;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_CAPTCHA_CODE_ERROR;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_PLATFORM_MISMATCH;
import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_USER_DISABLED;
import static com.basicframework.module.system.enums.ErrorCodeConstants.SMS_CODE_NOT_FOUND;
import static com.basicframework.module.system.enums.ErrorCodeConstants.USER_NOT_EXISTS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证短信登录复用账号状态和平台隔离规则。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class AdminAuthServiceImplTest {

    /** 用例手机号。 */
    private static final String MOBILE = "13800000000";
    /** 用例短信验证码。 */
    private static final String SMS_CODE = "1234";

    @Mock
    private AdminUserService userService;
    @Mock
    private LoginLogService loginLogService;
    @Mock
    private OAuth2TokenService oauth2TokenService;
    @Mock
    private SmsCodeService smsCodeService;
    @Mock
    private CaptchaService captchaService;
    @Spy
    private Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    @Mock
    private LoginFailureLockService loginFailureLockService;
    @Mock
    private SmsLoginFailureLockService smsLoginFailureLockService;
    @Mock
    private SecurityAuditService securityAuditService;

    @InjectMocks
    private AdminAuthServiceImpl authService;

    /** 验证禁用账号即使短信验证码正确也不能换取访问令牌。 */
    @Test
    void smsLoginRejectsDisabledUser() {
        AdminUserDO user = buildUser("disabled-user", AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        user.setStatus(CommonStatusEnum.DISABLE.getStatus());
        when(userService.getUserByMobile(MOBILE)).thenReturn(user);

        assertThatThrownBy(() -> authService.smsLogin(buildRequest()))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_USER_DISABLED.getCode()));
        verifyNoInteractions(oauth2TokenService);
    }

    /** 验证新管理平台账号不能从业务管理平台的短信入口登录。 */
    @Test
    void smsLoginRejectsUserFromAnotherPlatform() {
        AdminUserDO user = buildUser("super-admin-user", AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        user.setStatus(CommonStatusEnum.ENABLE.getStatus());
        when(userService.getUserByMobile(MOBILE)).thenReturn(user);

        assertThatThrownBy(() -> authService.smsLogin(buildRequest()))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_PLATFORM_MISMATCH.getCode()));
        verifyNoInteractions(oauth2TokenService);
    }

    /** 验证正常业务管理平台账号可以完成短信登录并取得令牌。 */
    @Test
    void smsLoginCreatesTokenForEnabledBusinessAdmin() {
        AdminUserDO user = buildUser("business-user", AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        user.setStatus(CommonStatusEnum.ENABLE.getStatus());
        when(userService.getUserByMobile(MOBILE)).thenReturn(user);
        OAuth2AccessTokenDO accessToken = new OAuth2AccessTokenDO();
        accessToken.setAccessToken("access-token");
        accessToken.setRefreshToken("refresh-token");
        accessToken.setUserId(user.getId());
        when(oauth2TokenService.createAccessToken(eq(user.getId()),
                eq(UserTypeEnum.ADMIN.getValue()), eq(OAuth2ClientConstants.CLIENT_ID_SYSTEM), isNull()))
                .thenReturn(accessToken);

        AuthLoginRespVO response = authService.smsLogin(buildRequest());

        assertThat(response.getAccessToken()).isEqualTo("access-token");
        assertThat(response.getRefreshToken()).isEqualTo("refresh-token");
        verify(securityAuditService).record(eq(LoginLogTypeEnum.LOGIN_MOBILE),
                eq(LoginResultEnum.SUCCESS), eq(user.getId()), eq(MOBILE));
        verify(smsLoginFailureLockService).clearFailures(eq(MOBILE), isNull());
        verify(userService).updateUserLogin(eq(user.getId()), isNull());
    }

    /** 验证短信验证码错误时累加手机号和 IP 失败次数并记录审计。 */
    @Test
    void smsLoginRecordsFailureWhenCodeInvalid() {
        doThrow(exception(SMS_CODE_NOT_FOUND)).when(smsCodeService).useSmsCode(any());

        assertThatThrownBy(() -> authService.smsLogin(buildRequest()))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(SMS_CODE_NOT_FOUND.getCode()));

        verify(smsLoginFailureLockService).recordFailure(eq(MOBILE), isNull());
        verify(securityAuditService).record(eq(LoginLogTypeEnum.LOGIN_MOBILE),
                eq(LoginResultEnum.SMS_CODE_ERROR), isNull(), eq(MOBILE));
        verifyNoInteractions(oauth2TokenService);
    }

    /** 验证短信登录锁定发生在验证码校验之前，并记录锁定审计。 */
    @Test
    void smsLoginRejectsLockedAttemptBeforeCodeCheck() {
        doThrow(exception(AUTH_LOGIN_ATTEMPT_LOCKED, 5L))
                .when(smsLoginFailureLockService).assertNotLocked(eq(MOBILE), isNull());

        assertThatThrownBy(() -> authService.smsLogin(buildRequest()))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_ATTEMPT_LOCKED.getCode()));

        verify(smsCodeService, never()).useSmsCode(any());
        verify(securityAuditService).record(eq(LoginLogTypeEnum.LOGIN_MOBILE),
                eq(LoginResultEnum.USER_LOCKED), isNull(), eq(MOBILE));
        verifyNoInteractions(oauth2TokenService);
    }

    /** 验证未注册手机号在验证码通过后记录审计和失败次数，但不泄露给调用方。 */
    @Test
    void smsLoginRecordsUnknownMobileAsInternalAuditReason() {
        when(userService.getUserByMobile(MOBILE)).thenReturn(null);

        assertThatThrownBy(() -> authService.smsLogin(buildRequest()))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(USER_NOT_EXISTS.getCode()));

        verify(smsLoginFailureLockService).recordFailure(eq(MOBILE), isNull());
        verify(securityAuditService).record(eq(LoginLogTypeEnum.LOGIN_MOBILE),
                eq(LoginResultEnum.USER_MOBILE_NOT_FOUND), isNull(), eq(MOBILE));
        verifyNoInteractions(oauth2TokenService);
    }

    /** 验证账号处于锁定期时不查询账号和校验密码，只记录锁定日志。 */
    @Test
    void authenticateRejectsLockedAccountBeforeUserLookup() {
        String platform = AdminPlatformTypeEnum.BUSINESS_ADMIN.getType();
        doThrow(com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception(
                AUTH_LOGIN_ACCOUNT_LOCKED, 30L))
                .when(loginFailureLockService).assertNotLocked(platform, "locked-user");

        assertThatThrownBy(() -> authService.authenticate("locked-user", "Any#Pass1", platform))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_ACCOUNT_LOCKED.getCode()));
        verify(userService, never()).getUserByUsernameAndType(any(), any());
        verify(loginFailureLockService, never()).recordFailure(any(), any());
    }

    /** 验证账号不存在时仍按平台+账号记录失败次数，避免锁定行为泄露账号存在性。 */
    @Test
    void authenticateRecordsFailureForUnknownUser() {
        String platform = AdminPlatformTypeEnum.BUSINESS_ADMIN.getType();
        when(userService.getUserByUsernameAndType("ghost", platform)).thenReturn(null);

        assertThatThrownBy(() -> authService.authenticate("ghost", "Any#Pass1", platform))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_BAD_CREDENTIALS.getCode()));
        verify(loginFailureLockService).recordFailure(platform, "ghost");
        verify(loginFailureLockService, never()).clearFailures(any(), any());
    }

    /** 验证错误密码按平台+账号记录失败次数并返回通用凭据错误。 */
    @Test
    void authenticateRecordsFailureForWrongPassword() {
        String platform = AdminPlatformTypeEnum.BUSINESS_ADMIN.getType();
        AdminUserDO user = buildUser("wrong-password-user", platform);
        user.setStatus(CommonStatusEnum.ENABLE.getStatus());
        user.setPassword("$2a$04$stored");
        when(userService.getUserByUsernameAndType("wrong-password-user", platform)).thenReturn(user);
        when(userService.isPasswordMatch("Wrong#Pass1", "$2a$04$stored")).thenReturn(false);
        when(userService.isPasswordMatchLegacy("Wrong#Pass1", "$2a$04$stored")).thenReturn(false);

        assertThatThrownBy(() -> authService.authenticate("wrong-password-user", "Wrong#Pass1", platform))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_BAD_CREDENTIALS.getCode()));
        verify(loginFailureLockService).recordFailure(platform, "wrong-password-user");
        verify(loginFailureLockService, never()).clearFailures(any(), any());
    }

    /** 验证历史 bcrypt(md5(明文)) 校验通过后立即升级哈希并按平台清除失败计数。 */
    @Test
    void authenticateUpgradesLegacyPasswordHash() {
        String platform = AdminPlatformTypeEnum.BUSINESS_ADMIN.getType();
        AdminUserDO user = buildUser("legacy-user", platform);
        user.setStatus(CommonStatusEnum.ENABLE.getStatus());
        user.setPassword("$2a$04$legacy");
        when(userService.getUserByUsernameAndType("legacy-user", platform)).thenReturn(user);
        when(userService.isPasswordMatch("Legacy#Pass1", "$2a$04$legacy")).thenReturn(false);
        when(userService.isPasswordMatchLegacy("Legacy#Pass1", "$2a$04$legacy")).thenReturn(true);
        when(userService.updatePasswordHash(user.getId(), "$2a$04$legacy", "Legacy#Pass1")).thenReturn(true);

        AdminUserDO result = authService.authenticate("legacy-user", "Legacy#Pass1", platform);

        assertThat(result).isSameAs(user);
        verify(userService).updatePasswordHash(user.getId(), "$2a$04$legacy", "Legacy#Pass1");
        verify(userService, never()).getUser(any());
        verify(loginFailureLockService).clearFailures(platform, "legacy-user");
    }


    /** 验证登录响应携带首次改密标志，供前端拦截到修改密码页。 */
    @Test
    void loginResponseIncludesPasswordChangeRequired() {
        authService.setCaptchaEnable(false);
        AdminUserDO user = buildUser("first-login-user", AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        user.setStatus(CommonStatusEnum.ENABLE.getStatus());
        user.setPasswordChangeRequired(true);
        when(userService.getUserByUsernameAndType("first-login-user",
                AdminPlatformTypeEnum.BUSINESS_ADMIN.getType())).thenReturn(user);
        when(userService.isPasswordMatch("First#Pass1", null)).thenReturn(true);
        OAuth2AccessTokenDO accessToken = new OAuth2AccessTokenDO();
        accessToken.setAccessToken("access-token");
        accessToken.setRefreshToken("refresh-token");
        accessToken.setUserId(user.getId());
        when(oauth2TokenService.createAccessToken(eq(user.getId()),
                eq(UserTypeEnum.ADMIN.getValue()), eq(OAuth2ClientConstants.CLIENT_ID_SYSTEM), isNull()))
                .thenReturn(accessToken);

        AuthLoginRespVO response = authService.login(AuthLoginReqVO.builder()
                .username("first-login-user").password("First#Pass1").build());

        assertThat(response.getAccessToken()).isEqualTo("access-token");
        assertThat(response.getPasswordChangeRequired()).isTrue();
        verify(userService).updateUserLogin(eq(user.getId()), isNull());
    }

    /** 验证密码登录将已校验密码哈希传给签发链路；若并发改密导致签发拒绝，不落库成功登录日志。 */
    @Test
    void loginPassesVerifiedPasswordHashAndSkipsSuccessLogOnRejection() {
        authService.setCaptchaEnable(false);
        String platform = AdminPlatformTypeEnum.BUSINESS_ADMIN.getType();
        AdminUserDO user = buildUser("race-user", platform);
        user.setStatus(CommonStatusEnum.ENABLE.getStatus());
        user.setPassword("$2a$10$verifiedHash");
        when(userService.getUserByUsernameAndType("race-user", platform)).thenReturn(user);
        when(userService.isPasswordMatch("Valid#Pass1", "$2a$10$verifiedHash")).thenReturn(true);
        when(oauth2TokenService.createAccessToken(
                eq(user.getId()), eq(UserTypeEnum.ADMIN.getValue()),
                eq(OAuth2ClientConstants.CLIENT_ID_SYSTEM), isNull(), eq("$2a$10$verifiedHash")))
                .thenThrow(exception(com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.UNAUTHORIZED));

        assertThatThrownBy(() -> authService.login(AuthLoginReqVO.builder()
                .username("race-user").password("Valid#Pass1").build()))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(
                                com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.UNAUTHORIZED.getCode()));
        verify(loginLogService, never()).createLoginLog(any());
        verify(userService, never()).updateUserLogin(any(), any());
    }

    /** 验证发送短信验证码在验证码开启时必须通过图形验证码校验，且不透出底层异常细节。 */
    @Test
    void sendSmsCodeRejectsInvalidCaptchaAndSanitizesError() {
        authService.setCaptchaEnable(true);
        ResponseModel failed = new ResponseModel();
        failed.setRepCode("6111");
        failed.setRepMsg("java.lang.IllegalArgumentException: secret-internal-detail");
        when(captchaService.verification(any())).thenReturn(failed);
        AuthSmsSendReqVO reqVO = AuthSmsSendReqVO.builder()
                .mobile(MOBILE)
                .scene(SmsSceneEnum.ADMIN_MEMBER_LOGIN.getScene())
                .build();
        reqVO.setCaptchaVerification("invalid-token");

        assertThatThrownBy(() -> authService.sendSmsCode(reqVO))
                .isInstanceOfSatisfying(ServiceException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(AUTH_LOGIN_CAPTCHA_CODE_ERROR.getCode());
                    assertThat(ex.getMessage()).doesNotContain("secret-internal-detail");
                });
        verifyNoInteractions(smsCodeService);
    }

    /** 验证匿名发送短信接口拒绝非白名单场景，防止未认证调用其他业务短信模板。 */
    @Test
    void sendSmsCodeRejectsNonAnonymousScene() {
        authService.setCaptchaEnable(false);
        AuthSmsSendReqVO reqVO = AuthSmsSendReqVO.builder()
                .mobile(MOBILE)
                .scene(SmsSceneEnum.MEMBER_UPDATE_MOBILE.getScene())
                .build();

        assertThatThrownBy(() -> authService.sendSmsCode(reqVO))
                .isInstanceOf(ServiceException.class);
        verifyNoInteractions(smsCodeService);
        verifyNoInteractions(userService);
    }

    /** 验证发送短信验证码对未注册或超级管理员手机号静默返回，不向外暴露手机号存在性或消耗短信通道。 */
    @Test
    void sendSmsCodeSilentlySkipsUnknownOrSuperAdminMobile() {
        authService.setCaptchaEnable(false);
        AuthSmsSendReqVO reqVO = AuthSmsSendReqVO.builder()
                .mobile(MOBILE)
                .scene(SmsSceneEnum.ADMIN_MEMBER_RESET_PASSWORD.getScene())
                .build();
        AdminUserDO superAdmin = buildUser("admin", AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        superAdmin.setStatus(CommonStatusEnum.ENABLE.getStatus());
        when(userService.getUserByMobile(MOBILE)).thenReturn(null, superAdmin);

        authService.sendSmsCode(reqVO);
        authService.sendSmsCode(reqVO);

        verifyNoInteractions(smsCodeService);
    }

    /** 验证匿名短信重置密码禁止修改超级管理员账号并累计短信失败次数。 */
    @Test
    void resetPasswordRejectsSuperAdminAccount() {
        AdminUserDO superAdmin = buildUser("admin", AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        superAdmin.setStatus(CommonStatusEnum.ENABLE.getStatus());
        when(userService.getUserByMobile(MOBILE)).thenReturn(superAdmin);
        AuthResetPasswordReqVO reqVO = AuthResetPasswordReqVO.builder()
                .mobile(MOBILE)
                .code(SMS_CODE)
                .password("NewStrong#Pass1")
                .build();

        assertThatThrownBy(() -> authService.resetPassword(reqVO))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(SMS_CODE_NOT_FOUND.getCode()));
        verify(smsLoginFailureLockService).recordFailure(eq(MOBILE), isNull());
        verify(userService, never()).updateUserPassword(any(), any(String.class));
    }

    /** 验证启用的业务管理员账号在通过短信验证码校验后可重置密码并清空失败计数。 */
    @Test
    void resetPasswordUpdatesEnabledBusinessAdminPassword() {
        AdminUserDO user = buildUser("biz-admin", AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        user.setStatus(CommonStatusEnum.ENABLE.getStatus());
        when(userService.getUserByMobile(MOBILE)).thenReturn(user);
        AuthResetPasswordReqVO reqVO = AuthResetPasswordReqVO.builder()
                .mobile(MOBILE)
                .code(SMS_CODE)
                .password("NewStrong#Pass1")
                .build();

        authService.resetPassword(reqVO);

        verify(smsLoginFailureLockService).clearFailures(eq(MOBILE), isNull());
        verify(userService).updateUserPassword(user.getId(), "NewStrong#Pass1");
    }

    /** 验证密文解码失败等外层失败事件可记录到短信尝试限流。 */
    @Test
    void recordSmsAttemptFailureDelegatesToSmsLock() {
        authService.recordSmsAttemptFailure(MOBILE);

        verify(smsLoginFailureLockService).recordFailure(eq(MOBILE), isNull());
    }

    /** 验证短信登录 IP 限流按可信入口代理解析出的真实客户端 IP 归属，公网直连伪造的转发头不影响归属。 */
    @Test
    void smsRateLimitAttributesResolvedClientIpBehindTrustedIngress() {
        ServletUtils.setTrustedProxies(List.of("172.16.0.0/12", "10.0.0.0/8"));
        MockHttpServletRequest ingress = new MockHttpServletRequest();
        ingress.setRemoteAddr("172.18.0.5");
        ingress.addHeader("X-Forwarded-For", "1.2.3.4, 198.51.100.7, 10.0.0.2");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(ingress));
        doThrow(exception(SMS_CODE_NOT_FOUND)).when(smsCodeService).useSmsCode(any());

        assertThatThrownBy(() -> authService.smsLogin(buildRequest()))
                .isInstanceOf(ServiceException.class);
        verify(smsLoginFailureLockService).assertNotLocked(MOBILE, "198.51.100.7");
        verify(smsLoginFailureLockService).recordFailure(MOBILE, "198.51.100.7");

        MockHttpServletRequest direct = new MockHttpServletRequest();
        direct.setRemoteAddr("203.0.113.15");
        direct.addHeader("X-Forwarded-For", "198.51.100.99");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(direct));

        authService.recordSmsAttemptFailure(MOBILE);
        verify(smsLoginFailureLockService).recordFailure(MOBILE, "203.0.113.15");
    }

    /** 恢复请求上下文与静态可信代理配置，避免影响其他用例。 */
    @AfterEach
    void resetRequestContext() {
        RequestContextHolder.resetRequestAttributes();
        ServletUtils.setTrustedProxies(null);
    }

    /**
     * 构造短信登录请求。
     *
     * @return 固定手机号和验证码的请求
     */
    private static AuthSmsLoginReqVO buildRequest() {
        return AuthSmsLoginReqVO.builder().mobile(MOBILE).code(SMS_CODE).build();
    }

    /**
     * 构造指定平台类型的启用用户。
     *
     * @param username 账号
     * @param userType 管理平台类型
     * @return 未持久化的用户数据
     */
    private static AdminUserDO buildUser(String username, String userType) {
        AdminUserDO user = new AdminUserDO();
        user.setId(1024L);
        user.setUsername(username);
        user.setUserType(userType);
        return user;
    }

}
