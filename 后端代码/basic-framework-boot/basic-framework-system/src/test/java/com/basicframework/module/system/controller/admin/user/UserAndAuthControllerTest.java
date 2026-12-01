package com.basicframework.module.system.controller.admin.user;

import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.security.config.SecurityProperties;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.module.system.controller.admin.auth.AuthController;
import com.basicframework.module.system.controller.admin.auth.vo.AuthLoginReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthLoginRespVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthRefreshTokenReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthResetPasswordReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthSmsLoginReqVO;
import com.basicframework.module.system.controller.admin.auth.vo.AuthSmsSendReqVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserPageReqVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserSaveReqVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserUpdatePasswordReqVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserUpdateStatusReqVO;
import com.basicframework.module.system.dal.dataobject.dept.DeptDO;
import com.basicframework.module.system.dal.dataobject.permission.MenuDO;
import com.basicframework.module.system.dal.dataobject.permission.RoleDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.enums.ErrorCodeConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.logger.LoginLogTypeEnum;
import com.basicframework.module.system.framework.security.sm2.Sm2PasswordTransportService;
import com.basicframework.module.system.service.auth.AdminAuthService;
import com.basicframework.module.system.service.dept.DeptService;
import com.basicframework.module.system.service.permission.MenuService;
import com.basicframework.module.system.service.permission.PermissionService;
import com.basicframework.module.system.service.permission.RoleService;
import com.basicframework.module.system.service.user.AdminUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 覆盖 {@link UserController} 与 {@link AuthController} 的协议适配、SM2 解密委派、导出上限与权限聚合逻辑。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class UserAndAuthControllerTest {

    @Mock
    private AdminUserService userService;
    @Mock
    private PermissionService permissionService;
    @Mock
    private DeptService deptService;
    @Mock
    private Sm2PasswordTransportService sm2Service;
    @Mock
    private AdminAuthService authService;
    @Mock
    private RoleService roleService;
    @Mock
    private MenuService menuService;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void exercisesUserControllerEndpointsAndExportLimit() throws Exception {
        UserController controller = new UserController();
        ReflectionTestUtils.setField(controller, "userService", userService);
        ReflectionTestUtils.setField(controller, "permissionService", permissionService);
        ReflectionTestUtils.setField(controller, "deptService", deptService);
        ReflectionTestUtils.setField(controller, "sm2PasswordTransportService", sm2Service);

        when(userService.getLoginUserTypeOrDefault()).thenReturn(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        when(sm2Service.decryptPassword("cipher")).thenReturn("Plain#123");
        when(userService.createUser(any(UserSaveReqVO.class), eq(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType())))
                .thenReturn(10L);

        UserSaveReqVO saveReq = new UserSaveReqVO();
        saveReq.setUsername("alice");
        saveReq.setPassword("cipher");
        assertThat(controller.createUser(saveReq).getData()).isEqualTo(10L);
        assertThat(saveReq.getPassword()).isEqualTo("Plain#123");

        assertThat(controller.updateUser(saveReq).getData()).isTrue();
        assertThat(controller.deleteUser(10L).getData()).isTrue();
        assertThat(controller.deleteUserList(List.of(10L)).getData()).isTrue();

        UserUpdatePasswordReqVO pwdReq = new UserUpdatePasswordReqVO();
        pwdReq.setId(10L);
        pwdReq.setPassword("cipher");
        assertThat(controller.updateUserPassword(pwdReq).getData()).isTrue();
        verify(userService).updateUserPassword(10L, "Plain#123", AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());

        UserUpdateStatusReqVO statusReq = new UserUpdateStatusReqVO();
        statusReq.setId(10L);
        statusReq.setStatus(CommonStatusEnum.DISABLE.getStatus());
        assertThat(controller.updateUserStatus(statusReq).getData()).isTrue();

        AdminUserDO user = new AdminUserDO();
        user.setId(10L);
        user.setDeptId(100L);
        user.setUsername("alice");
        user.setNickname("Alice");
        DeptDO dept = new DeptDO();
        dept.setId(100L);
        dept.setName("研发部");

        when(userService.getUserPage(any(UserPageReqVO.class))).thenReturn(new PageResult<>(List.of(user), 1L));
        when(deptService.getDeptMap(anyList())).thenReturn(Map.of(100L, dept));
        when(permissionService.getUserRoleNames(List.of(10L), AdminPlatformTypeEnum.BUSINESS_ADMIN.getType()))
                .thenReturn(Map.of(10L, List.of("审核员")));
        var pageResp = controller.getUserPage(new UserPageReqVO());
        assertThat(pageResp.getData().getList()).hasSize(1);
        assertThat(pageResp.getData().getList().get(0).getRoleNames()).containsExactly("审核员");

        when(userService.getUserListByStatusAndType(CommonStatusEnum.ENABLE.getStatus(),
                AdminPlatformTypeEnum.BUSINESS_ADMIN.getType())).thenReturn(List.of(user));
        assertThat(controller.getSimpleUserList().getData()).hasSize(1);

        when(userService.getUser(10L, AdminPlatformTypeEnum.BUSINESS_ADMIN.getType())).thenReturn(user);
        when(deptService.getDept(100L)).thenReturn(dept);
        assertThat(controller.getUser(10L).getData().getDeptName()).isEqualTo("研发部");

        // 超过 10,000 导出上限时拒绝生成文件
        when(userService.getUserPage(any(UserPageReqVO.class))).thenReturn(new PageResult<>(List.of(), 10_001L));
        assertThatThrownBy(() -> controller.exportUserList(new UserPageReqVO(), new MockHttpServletResponse()))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.USER_EXPORT_SIZE_EXCEEDED.getCode()));
    }

    @Test
    void exercisesAuthControllerEndpointsAndPlatformPermissionFiltering() {
        AuthController controller = new AuthController();
        ReflectionTestUtils.setField(controller, "authService", authService);
        ReflectionTestUtils.setField(controller, "userService", userService);
        ReflectionTestUtils.setField(controller, "roleService", roleService);
        ReflectionTestUtils.setField(controller, "menuService", menuService);
        ReflectionTestUtils.setField(controller, "permissionService", permissionService);
        ReflectionTestUtils.setField(controller, "securityProperties", new SecurityProperties());
        ReflectionTestUtils.setField(controller, "sm2PasswordTransportService", sm2Service);

        when(sm2Service.getPublicKeyHex()).thenReturn("04abcd");
        assertThat(controller.getSm2PublicKey().getData().getPublicKey()).isEqualTo("04abcd");

        AuthLoginReqVO loginReq = new AuthLoginReqVO();
        loginReq.setUsername("admin");
        loginReq.setPassword("cipher");
        AuthLoginRespVO loginResp = AuthLoginRespVO.builder().userId(1L).accessToken("at").build();
        when(sm2Service.decryptLoginPassword("cipher")).thenReturn("Plain#123");
        when(authService.login(loginReq)).thenReturn(loginResp);
        assertThat(controller.login(loginReq).getData().getAccessToken()).isEqualTo("at");
        verify(authService).precheckLogin(loginReq, AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());

        loginReq.setPassword("cipher");
        when(authService.superAdminLogin(loginReq)).thenReturn(loginResp);
        assertThat(controller.superAdminLogin(loginReq).getData().getAccessToken()).isEqualTo("at");

        MockHttpServletRequest logoutReq = new MockHttpServletRequest();
        logoutReq.addHeader("Authorization", "Bearer tok-1");
        assertThat(controller.logout(logoutReq).getData()).isTrue();
        verify(authService).logout("tok-1", LoginLogTypeEnum.LOGOUT_SELF.getType());

        AuthRefreshTokenReqVO emptyRefresh = new AuthRefreshTokenReqVO();
        assertThatThrownBy(() -> controller.refreshToken(emptyRefresh))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.AUTH_REFRESH_TOKEN_REQUIRED.getCode()));
        AuthRefreshTokenReqVO validRefresh = new AuthRefreshTokenReqVO();
        validRefresh.setRefreshToken("rt-1");
        when(authService.refreshToken("rt-1")).thenReturn(loginResp);
        assertThat(controller.refreshToken(validRefresh).getData().getAccessToken()).isEqualTo("at");

        // getPermissionInfo 仅保留同平台启用角色与同平台菜单
        LoginUser loginUser = new LoginUser();
        loginUser.setId(1L);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
        AdminUserDO user = new AdminUserDO();
        user.setId(1L);
        user.setUserType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        RoleDO bizRole = new RoleDO();
        bizRole.setId(10L);
        bizRole.setCode("biz");
        bizRole.setStatus(CommonStatusEnum.ENABLE.getStatus());
        bizRole.setRoleType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        RoleDO superRole = new RoleDO();
        superRole.setId(11L);
        superRole.setCode("super_admin");
        superRole.setStatus(CommonStatusEnum.ENABLE.getStatus());
        superRole.setRoleType(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        MenuDO bizMenu = new MenuDO();
        bizMenu.setId(100L);
        bizMenu.setParentId(MenuDO.ID_ROOT);
        bizMenu.setType(com.basicframework.module.system.enums.permission.MenuTypeEnum.BUTTON.getType());
        bizMenu.setSort(1);
        bizMenu.setMenuType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        bizMenu.setPermission("system:user:query");

        when(userService.getUser(1L)).thenReturn(user);
        when(permissionService.getUserRoleIdListByUserId(1L)).thenReturn(Set.of(10L, 11L));
        when(roleService.getRoleList(Set.of(10L, 11L))).thenReturn(List.of(bizRole, superRole));
        when(permissionService.getRoleMenuListByRoleId(Set.of(10L))).thenReturn(Set.of(100L));
        when(menuService.getMenuList(Set.of(100L))).thenReturn(List.of(bizMenu));
        when(menuService.filterDisableMenus(List.of(bizMenu)))
                .thenReturn(new java.util.ArrayList<>(List.of(bizMenu)));
        var permInfo = controller.getPermissionInfo().getData();
        assertThat(permInfo.getRoles()).containsExactly("biz");
        assertThat(permInfo.getPermissions()).containsExactly("system:user:query");

        // SMS login / send / resetPassword
        AuthSmsLoginReqVO smsReq = new AuthSmsLoginReqVO();
        when(authService.smsLogin(smsReq)).thenReturn(loginResp);
        assertThat(controller.smsLogin(smsReq).getData().getAccessToken()).isEqualTo("at");
        assertThat(controller.sendLoginSmsCode(new AuthSmsSendReqVO()).getData()).isTrue();

        AuthResetPasswordReqVO resetReq = new AuthResetPasswordReqVO();
        resetReq.setMobile("13800138000");
        resetReq.setPassword("bad-cipher");
        when(sm2Service.decryptPassword("bad-cipher")).thenThrow(new ServiceException(400, "bad sm2"));
        assertThatThrownBy(() -> controller.resetPassword(resetReq)).isInstanceOf(ServiceException.class);
        verify(authService).recordSmsAttemptFailure("13800138000");
    }
}
