package com.basicframework.framework.security.core;

import com.basicframework.framework.common.biz.system.permission.PermissionCommonApi;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.security.core.handler.AccessDeniedHandlerImpl;
import com.basicframework.framework.security.core.handler.AuthenticationEntryPointImpl;
import com.basicframework.framework.security.core.service.SecurityFrameworkServiceImpl;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证核心安全服务与认证/鉴权失败处理器（{@link SecurityFrameworkServiceImpl}、
 * {@link AuthenticationEntryPointImpl}、{@link AccessDeniedHandlerImpl}、{@link SecurityFrameworkUtils}）。
 *
 * @author shady
 */
class SecurityCoreTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void securityFrameworkServiceFailsClosedWithoutLoginAndDelegatesWhenAuthenticated() {
        PermissionCommonApi permissionApi = mock(PermissionCommonApi.class);
        SecurityFrameworkServiceImpl service = new SecurityFrameworkServiceImpl(permissionApi);

        assertThat(service.hasPermission("system:user:query")).isFalse();
        assertThat(service.hasRole("admin")).isFalse();
        assertThat(service.hasScope("read")).isFalse();
        verifyNoInteractions(permissionApi);

        LoginUser user = new LoginUser();
        user.setId(42L);
        user.setUserType(UserTypeEnum.ADMIN.getValue());
        user.setScopes(List.of("read", "write"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        SecurityFrameworkUtils.setLoginUser(user, request);

        when(permissionApi.hasAnyPermissions(42L, "system:user:query")).thenReturn(true);
        when(permissionApi.hasAnyRoles(42L, "admin")).thenReturn(true);

        assertThat(service.hasPermission("system:user:query")).isTrue();
        assertThat(service.hasRole("admin")).isTrue();
        assertThat(service.hasScope("write")).isTrue();
        assertThat(service.hasAnyScopes("delete", "read")).isTrue();
        assertThat(service.hasAnyScopes("delete")).isFalse();
        assertThat(SecurityFrameworkUtils.getLoginUserId()).isEqualTo(42L);
    }

    @Test
    void authenticationEntryPointAndAccessDeniedHandlerWriteStandardJsonErrors() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin-api/system/user/page");
        MockHttpServletResponse entryResp = new MockHttpServletResponse();
        new AuthenticationEntryPointImpl().commence(request, entryResp,
                new InsufficientAuthenticationException("missing token"));
        assertThat(entryResp.getContentAsString()).contains("\"code\":401");

        MockHttpServletResponse deniedResp = new MockHttpServletResponse();
        new AccessDeniedHandlerImpl().handle(request, deniedResp, new AccessDeniedException("no perm"));
        assertThat(deniedResp.getContentAsString()).contains("\"code\":403");
    }

    @Test
    void obtainAuthorizationExtractsBearerTokenFromHeaderOrParameter() {
        MockHttpServletRequest bearerReq = new MockHttpServletRequest();
        bearerReq.addHeader("Authorization", "Bearer tok-123");
        assertThat(SecurityFrameworkUtils.obtainAuthorization(bearerReq, "Authorization", null))
                .isEqualTo("tok-123");

        MockHttpServletRequest paramReq = new MockHttpServletRequest();
        paramReq.setParameter("token", "tok-456");
        assertThat(SecurityFrameworkUtils.obtainAuthorization(paramReq, "Authorization", "token"))
                .isEqualTo("tok-456");

        MockHttpServletRequest emptyReq = new MockHttpServletRequest();
        assertThat(SecurityFrameworkUtils.obtainAuthorization(emptyReq, "Authorization", null)).isNull();
    }
}
