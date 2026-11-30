package com.basicframework.server;

import com.anji.captcha.model.vo.CaptchaVO;
import com.anji.captcha.model.vo.PointVO;
import com.anji.captcha.service.CaptchaCacheService;
import com.anji.captcha.service.CaptchaService;
import com.anji.captcha.service.impl.BlockPuzzleCaptchaServiceImpl;
import com.anji.captcha.util.AESUtil;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.module.system.controller.admin.auth.vo.AuthLoginReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthLoginRespVO;
import com.basicframework.module.system.enums.logger.LoginLogTypeEnum;
import com.basicframework.module.system.framework.captcha.core.RedisCaptchaServiceImpl;
import com.basicframework.module.system.service.auth.AdminAuthService;
import com.basicframework.module.system.service.oauth2.OAuth2TokenService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.sql.DataSource;
import java.util.UUID;

import static com.basicframework.module.system.enums.ErrorCodeConstants.AUTH_LOGIN_CAPTCHA_CODE_ERROR;
import static org.junit.jupiter.api.Assertions.*;

/** Selected by name in hosted smoke, after its isolated MySQL and Redis are seeded. */
@SpringBootTest(properties = {"basic-framework.captcha.enable=true", "aj.captcha.aes-status=true",
        "logging.level.root=OFF", "spring.main.banner-mode=off"})
@ActiveProfiles({"local", "real-attachment-it"}) // Exclude the architecture fixture with a non-bean mapper.
@EnabledIfEnvironmentVariable(named = "SMOKE_CAPTCHA_ACCEPTANCE", matches = "true")
class CaptchaLoginSmokeIT {

    @Resource
    private CaptchaCacheService captchaCacheService;
    @Resource
    private CaptchaService captchaService;
    @Resource
    private AdminAuthService authService;
    @Resource
    private OAuth2TokenService tokenService;
    @Resource
    private DataSource dataSource;
    private String issuedAccess;

    @Test
    void checkedSliderAdmitsOneSeededLogin() {
        try {
            try (var connection = dataSource.getConnection()) {
                assertEquals("MySQL", connection.getMetaData().getDatabaseProductName());
            }
            assertInstanceOf(RedisCaptchaServiceImpl.class, captchaCacheService);
            var login = new AuthLoginReqVO();
            login.setUsername("smokemember");
            login.setPassword(System.getenv("SMOKE_PASSWORD"));
            assertTrue(login.getPassword() != null && !login.getPassword().isBlank(), "smoke seed required");
            login.setCaptchaVerification(SliderFixture.check(captchaCacheService, captchaService));

            try (var request = bindRequest("/system/auth/login")) {
                authService.precheckLogin(login);
                AuthLoginRespVO issued = authService.login(login);
                issuedAccess = issued.getAccessToken();
                assertTrue(issuedAccess != null && !issuedAccess.isBlank(), "access issued");
                assertTrue(issued.getRefreshToken() != null && !issued.getRefreshToken().isBlank(), "refresh issued");
                assertNotNull(issued.getUserId());
                assertEquals(issued.getUserId(), tokenService.checkAccessToken(issuedAccess).getUserId());
            }
            try (var request = bindRequest("/system/auth/login")) {
                try {
                    authService.precheckLogin(login);
                    fail("a fresh login request accepted a consumed ticket");
                } catch (ServiceException ex) {
                    assertEquals(AUTH_LOGIN_CAPTCHA_CODE_ERROR.getCode(), ex.getCode());
                }
            }
        } catch (Exception ex) {
            // Authentication exceptions can carry request or database values into Surefire reports.
            fail("CAPTCHA login acceptance could not complete");
        }
    }

    @AfterEach
    void revokeIssuedSession() {
        if (issuedAccess == null) return;
        try (var request = bindRequest("/system/auth/logout")) {
            authService.logout(issuedAccess, LoginLogTypeEnum.LOGOUT_SELF.getType());
            assertTrue(tokenService.getAccessToken(issuedAccess) == null, "smoke session revoked");
        } catch (Exception ex) {
            fail("CAPTCHA login session cleanup could not complete");
        }
    }

    private static AutoCloseable bindRequest(String path) {
        var previous = RequestContextHolder.getRequestAttributes();
        var request = new MockHttpServletRequest("POST", "/admin-api" + path);
        var attributes = new ServletRequestAttributes(request);
        RequestContextHolder.setRequestAttributes(attributes);
        return () -> {
            attributes.requestCompleted();
            RequestContextHolder.setRequestAttributes(previous);
        };
    }

    /** Own only a new first-stage puzzle. The provider checks it and creates the one-time ticket. */
    private static final class SliderFixture extends BlockPuzzleCaptchaServiceImpl {
        static String check(CaptchaCacheService cache, CaptchaService service) throws Exception {
            String id = UUID.randomUUID().toString();
            var point = new PointVO(84, 5, AESUtil.getKey());
            cache.set(REDIS_CAPTCHA_KEY.formatted(id), point.toJsonString(), 120);
            String answer = "{\"x\":%d,\"y\":%d}".formatted(point.getX(), point.getY());
            var submission = new CaptchaVO();
            submission.setCaptchaType("blockPuzzle");
            submission.setToken(id);
            submission.setPointJson(AESUtil.aesEncrypt(answer, point.getSecretKey()));
            submission.setBrowserInfo("loopback-smoke");
            assertTrue(service.check(submission).isSuccess(), "provider must accept the fixture answer");
            return AESUtil.aesEncrypt(id + "---" + answer, point.getSecretKey());
        }
    }
}
