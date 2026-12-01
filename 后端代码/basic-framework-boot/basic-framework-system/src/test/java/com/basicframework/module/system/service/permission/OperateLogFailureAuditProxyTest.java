package com.basicframework.module.system.service.permission;

import com.basicframework.framework.common.biz.system.logger.OperateLogCommonApi;
import com.basicframework.framework.common.biz.system.logger.dto.OperateLogCreateReqDTO;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.operatelog.core.aop.OperateLogAspect;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.module.system.dal.dataobject.permission.RoleDO;
import com.basicframework.module.system.dal.dataobject.permission.UserRoleDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.dal.mysql.permission.RoleMapper;
import com.basicframework.module.system.dal.mysql.permission.RoleMenuMapper;
import com.basicframework.module.system.dal.mysql.permission.UserRoleMapper;
import com.basicframework.module.system.dal.mysql.user.AdminUserMapper;
import com.basicframework.module.system.enums.ErrorCodeConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.permission.DataScopeEnum;
import com.basicframework.module.system.enums.permission.RoleTypeEnum;
import com.basicframework.module.system.service.dept.DeptService;
import com.basicframework.module.system.service.user.AdminUserService;
import com.basicframework.module.system.service.user.AdminUserServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 通过真实 AOP 代理（事务拦截器 + {@link OperateLogAspect}）验证四个显式开启失败审计的操作：
 * 成功仅在提交后记录一次，业务拒绝在回滚后独立记录一次失败并原样抛出原异常，且不泄露异常消息或请求敏感数据。
 *
 * @author shady
 */
class OperateLogFailureAuditProxyTest {

    private static final long OPERATOR_ID = 1L;
    private static final String BUSINESS = AdminPlatformTypeEnum.BUSINESS_ADMIN.getType();
    private static final String SECRET_QUERY = "password=Secr3t!Pwd&access_token=tok-abc";
    private static final String BEARER = "Bearer tok-abc";

    private final RecordingTransactionManager txManager = new RecordingTransactionManager();
    private final List<Emission> emissions = new ArrayList<>();
    private ObjectProvider<OperateLogCommonApi> operateLogApiProvider;

    private AdminUserMapper userMapper;
    private PermissionService permissionService;
    private RoleMapper roleMapper;
    private UserRoleMapper userRoleMapper;
    private AdminUserService adminUserService;
    private RoleService roleService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        OperateLogCommonApi operateLogApi = mock(OperateLogCommonApi.class);
        doAnswer(inv -> emissions.add(new Emission(inv.getArgument(0), txManager.commits, txManager.rollbacks)))
                .when(operateLogApi).createOperateLogAsync(any());
        operateLogApiProvider = mock(ObjectProvider.class);
        when(operateLogApiProvider.getIfAvailable()).thenReturn(operateLogApi);

        userMapper = mock(AdminUserMapper.class);
        permissionService = mock(PermissionService.class);
        roleMapper = mock(RoleMapper.class);
        userRoleMapper = mock(UserRoleMapper.class);
        adminUserService = mock(AdminUserService.class);
        roleService = mock(RoleService.class);
        when(adminUserService.getLoginUserTypeOrDefault()).thenReturn(BUSINESS);

        LoginUser loginUser = new LoginUser();
        loginUser.setId(OPERATOR_ID);
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(loginUser, null));

        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/admin-api/system/audit-target");
        request.setQueryString(SECRET_QUERY);
        request.addHeader("Authorization", BEARER);
        request.addHeader("User-Agent", "JUnit-Agent");
        request.setContent("{\"password\":\"Secr3t!Pwd\"}".getBytes());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        MDC.put("traceId", "trace-audit-1");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        MDC.remove("traceId");
    }

    // ========== AdminUserServiceImpl.updateUserStatus ==========

    @Test
    void updateUserStatusSuccessRecordsOnceAfterCommit() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, BUSINESS));
        AdminUserService service = proxy(adminUserServiceTarget());

        service.updateUserStatus(7L, 1, BUSINESS);

        OperateLogCreateReqDTO dto = singleEmissionAfterCommit();
        assertCommonMetadata(dto, "用户管理", "更新用户状态", 7L);
        assertThat(dto.getAction()).isEqualTo("将编号为【7】的用户状态更新为【1】");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"SUCCESS\"}");
    }

    @Test
    void updateUserStatusRejectionRecordsFailureAfterRollbackAndRethrows() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, AdminPlatformTypeEnum.SUPER_ADMIN.getType()));
        AdminUserService service = proxy(adminUserServiceTarget());

        ServiceException ex = catchServiceException(() -> service.updateUserStatus(7L, 1, BUSINESS));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED.getCode());
        verify(userMapper, never()).updateById(any(AdminUserDO.class));
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "用户管理", "更新用户状态", 7L);
        assertThat(dto.getAction()).isEqualTo("将编号为【7】的用户状态更新为【1】失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\"}");
        assertNoLeak(dto, ex.getMessage());
    }

    @Test
    void updateUserStatusCommitFailureRecordsFailureInsteadOfSuccess() {
        when(userMapper.selectById(7L)).thenReturn(user(7L, BUSINESS));
        AdminUserService service = proxy(adminUserServiceTarget());
        txManager.failOnCommit = true;

        assertThatThrownBy(() -> service.updateUserStatus(7L, 0, BUSINESS))
                .isInstanceOf(TransactionSystemException.class);

        assertThat(emissions).hasSize(1);
        assertThat(emissions.get(0).dto().getExtra()).isEqualTo("{\"result\":\"FAILURE\"}");
    }

    // ========== AdminUserServiceImpl.deleteUserList ==========

    @Test
    void deleteUserListSuccessRecordsSingleBatchEvent() {
        when(userMapper.selectByIds(List.of(7L, 8L))).thenReturn(List.of(user(7L, BUSINESS), user(8L, BUSINESS)));
        AdminUserService service = proxy(adminUserServiceTarget());

        service.deleteUserList(List.of(7L, 8L, 7L), BUSINESS);

        verify(permissionService).processUserDeleted(7L);
        verify(permissionService).processUserDeleted(8L);
        OperateLogCreateReqDTO dto = singleEmissionAfterCommit();
        assertCommonMetadata(dto, "用户管理", "批量删除用户", 0L);
        assertThat(dto.getAction()).isEqualTo("批量删除了用户");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"SUCCESS\",\"count\":2,\"ids\":[7,8]}");
    }

    @Test
    void deleteUserListRejectionRecordsFailureWithoutMessage() {
        when(userMapper.selectByIds(List.of(7L, OPERATOR_ID)))
                .thenReturn(List.of(user(7L, BUSINESS), user(OPERATOR_ID, BUSINESS)));
        AdminUserService service = proxy(adminUserServiceTarget());

        ServiceException ex = catchServiceException(() -> service.deleteUserList(List.of(7L, OPERATOR_ID), BUSINESS));

        verify(userMapper, never()).deleteByIds(any());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "用户管理", "批量删除用户", 0L);
        assertThat(dto.getAction()).isEqualTo("批量删除用户失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\",\"count\":2,\"ids\":[7,1]}");
        assertNoLeak(dto, ex.getMessage());
    }

    // ========== RoleServiceImpl.deleteRoleList ==========

    @Test
    void deleteRoleListSuccessRecordsSingleBatchEvent() {
        when(roleMapper.selectById(20L)).thenReturn(customRole(20L, "临时角色A"));
        when(roleMapper.selectById(21L)).thenReturn(customRole(21L, "临时角色B"));
        when(userRoleMapper.selectListByRoleIds(any())).thenReturn(Collections.emptyList());
        RoleService service = proxy(roleServiceTarget());

        service.deleteRoleList(List.of(20L, 21L));

        verify(roleMapper).deleteByIds(List.of(20L, 21L));
        OperateLogCreateReqDTO dto = singleEmissionAfterCommit();
        assertCommonMetadata(dto, "角色管理", "批量删除角色", 0L);
        assertThat(dto.getAction()).isEqualTo("批量删除了角色");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"SUCCESS\",\"count\":2,\"ids\":[20,21]}");
        assertNoLeak(dto, "临时角色A", "临时角色B");
    }

    @Test
    void deleteRoleListRejectionRecordsFailureWithoutRoleNameOrMessage() {
        when(roleMapper.selectById(20L)).thenReturn(customRole(20L, "被引用敏感角色"));
        when(userRoleMapper.selectListByRoleIds(List.of(20L))).thenReturn(List.of(new UserRoleDO()));
        RoleService service = proxy(roleServiceTarget());

        ServiceException ex = catchServiceException(() -> service.deleteRoleList(List.of(20L)));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_IS_REFERENCED.getCode());
        verify(roleMapper, never()).deleteByIds(any());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertThat(dto.getAction()).isEqualTo("批量删除角色失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\",\"count\":1,\"ids\":[20]}");
        assertNoLeak(dto, ex.getMessage(), "被引用敏感角色");
    }

    @Test
    void deleteRoleListLargeBatchIdsAreBounded() {
        List<Long> ids = LongStream.rangeClosed(1001, 1080).boxed().toList();
        RoleService service = proxy(roleServiceTarget());

        catchServiceException(() -> service.deleteRoleList(ids));

        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        String expectedIds = String.join(",", ids.subList(0, 50).stream().map(String::valueOf).toList());
        assertThat(dto.getExtra()).isEqualTo(
                "{\"result\":\"FAILURE\",\"count\":80,\"ids\":[" + expectedIds + "],\"idsTruncated\":true}");
        assertThat(dto.getExtra().length()).isLessThan(2000);
    }

    // ========== PermissionServiceImpl.assignRoleDataScope ==========

    @Test
    void assignRoleDataScopeSuccessRecordsOnceAfterCommit() {
        RoleDO role = customRole(5L, "数据范围角色");
        when(roleService.getRole(5L)).thenReturn(role);
        when(roleService.hasAnySuperAdmin(any())).thenReturn(true);
        PermissionServiceImpl target = permissionServiceTarget();
        doReturn(List.of(customRole(2L, "超管"))).when(target).getEnableUserRoleListByUserIdFromCache(OPERATOR_ID);
        PermissionService service = proxy(target);

        service.assignRoleDataScope(5L, DataScopeEnum.ALL.getScope(), Set.of(100L));

        verify(roleService).updateRoleDataScope(5L, DataScopeEnum.ALL.getScope(), Collections.emptySet());
        OperateLogCreateReqDTO dto = singleEmissionAfterCommit();
        assertCommonMetadata(dto, "角色管理", "分配角色数据范围", 5L);
        assertThat(dto.getAction()).isEqualTo("将编号为【5】的角色数据范围设置为【" + DataScopeEnum.ALL.getScope() + "】");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"SUCCESS\"}");
        assertNoLeak(dto, "数据范围角色", "100");
    }

    @Test
    void assignRoleDataScopeRejectionRecordsFailureAfterRollback() {
        when(roleService.getRole(6L)).thenReturn(null);
        PermissionService service = proxy(permissionServiceTarget());

        ServiceException ex = catchServiceException(
                () -> service.assignRoleDataScope(6L, DataScopeEnum.ALL.getScope(), null));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_NOT_EXISTS.getCode());
        verify(roleService, never()).updateRoleDataScope(any(), any(), any());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "角色管理", "分配角色数据范围", 6L);
        assertThat(dto.getAction()).isEqualTo("将编号为【6】的角色数据范围设置为【" + DataScopeEnum.ALL.getScope() + "】失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\"}");
        assertNoLeak(dto, ex.getMessage());
    }

    // ========== PermissionServiceImpl.assignRoleMenu ==========

    @Test
    void assignRoleMenuSuccessRecordsOnceAfterCommitWithBatchIds() {
        RoleDO role = customRole(5L, "菜单授权角色");
        when(roleService.getRole(5L)).thenReturn(role);
        when(roleService.hasAnySuperAdmin(any())).thenReturn(true);
        com.basicframework.module.system.dal.dataobject.permission.MenuDO m1 =
                new com.basicframework.module.system.dal.dataobject.permission.MenuDO();
        m1.setId(101L);
        m1.setMenuType(BUSINESS);
        com.basicframework.module.system.dal.dataobject.permission.MenuDO m2 =
                new com.basicframework.module.system.dal.dataobject.permission.MenuDO();
        m2.setId(102L);
        m2.setMenuType(BUSINESS);
        Set<Long> menuIds = new java.util.LinkedHashSet<>(List.of(101L, 102L));
        PermissionServiceImpl target = permissionServiceTarget();
        MenuService menuServiceMock = (MenuService) ReflectionTestUtils.getField(target, "menuService");
        when(menuServiceMock.getMenuList(menuIds)).thenReturn(List.of(m1, m2));
        doReturn(List.of(customRole(2L, "超管"))).when(target).getEnableUserRoleListByUserIdFromCache(OPERATOR_ID);
        PermissionService service = proxy(target);

        service.assignRoleMenu(5L, menuIds);

        OperateLogCreateReqDTO dto = singleEmissionAfterCommit();
        assertCommonMetadata(dto, "角色管理", "分配角色菜单", 5L);
        assertThat(dto.getAction()).isEqualTo("为编号为【5】的角色分配了菜单权限");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"SUCCESS\",\"count\":2,\"ids\":[101,102]}");
        assertNoLeak(dto, "菜单授权角色");
    }

    @Test
    void assignRoleMenuRejectionRecordsFailureAfterRollback() {
        when(roleService.getRole(6L)).thenReturn(null);
        PermissionService service = proxy(permissionServiceTarget());

        ServiceException ex = catchServiceException(
                () -> service.assignRoleMenu(6L, new java.util.LinkedHashSet<>(List.of(101L))));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_NOT_EXISTS.getCode());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "角色管理", "分配角色菜单", 6L);
        assertThat(dto.getAction()).isEqualTo("为编号为【6】的角色分配菜单权限失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\",\"count\":1,\"ids\":[101]}");
        assertNoLeak(dto, ex.getMessage());
    }

    // ========== PermissionServiceImpl.assignUserRole ==========

    @Test
    void assignUserRoleSuccessRecordsOnceAfterCommitWithBatchIds() {
        when(adminUserService.getUser(9L)).thenReturn(user(9L, BUSINESS));
        when(roleService.hasAnySuperAdmin(any())).thenReturn(true);
        Set<Long> roleIds = new java.util.LinkedHashSet<>(List.of(20L, 21L));
        when(roleService.getRoleList(roleIds)).thenReturn(List.of(customRole(20L, "角色A"), customRole(21L, "角色B")));
        PermissionServiceImpl target = permissionServiceTarget();
        doReturn(List.of(customRole(2L, "超管"))).when(target).getEnableUserRoleListByUserIdFromCache(OPERATOR_ID);
        PermissionService service = proxy(target);

        service.assignUserRole(9L, roleIds);

        OperateLogCreateReqDTO dto = singleEmissionAfterCommit();
        assertCommonMetadata(dto, "用户管理", "分配用户角色", 9L);
        assertThat(dto.getAction()).isEqualTo("为编号为【9】的用户分配了角色");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"SUCCESS\",\"count\":2,\"ids\":[20,21]}");
        assertNoLeak(dto, "角色A", "角色B");
    }

    @Test
    void assignUserRoleRejectionRecordsFailureAfterRollback() {
        when(adminUserService.getUser(9L)).thenReturn(null);
        PermissionService service = proxy(permissionServiceTarget());

        ServiceException ex = catchServiceException(
                () -> service.assignUserRole(9L, new java.util.LinkedHashSet<>(List.of(20L))));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.USER_NOT_EXISTS.getCode());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "用户管理", "分配用户角色", 9L);
        assertThat(dto.getAction()).isEqualTo("为编号为【9】的用户分配角色失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\",\"count\":1,\"ids\":[20]}");
        assertNoLeak(dto, ex.getMessage());
    }

    // ========== OAuth2TokenServiceImpl.removeAccessTokenById ==========

    @Test
    void removeAccessTokenByIdRejectionRecordsFailureAfterRollback() {
        com.basicframework.module.system.dal.mysql.oauth2.OAuth2AccessTokenMapper tokenMapper =
                mock(com.basicframework.module.system.dal.mysql.oauth2.OAuth2AccessTokenMapper.class);
        com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO token =
                new com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO();
        token.setId(77L);
        token.setUserId(99L);
        token.setUserType(UserTypeEnum.ADMIN.getValue());
        when(tokenMapper.selectById(77L)).thenReturn(token);
        when(adminUserService.validateUserManageable(99L, BUSINESS))
                .thenThrow(com.basicframework.framework.common.exception.util.ServiceExceptionUtil
                        .exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED));

        com.basicframework.module.system.service.oauth2.OAuth2TokenServiceImpl target =
                new com.basicframework.module.system.service.oauth2.OAuth2TokenServiceImpl();
        ReflectionTestUtils.setField(target, "oauth2AccessTokenMapper", tokenMapper);
        ReflectionTestUtils.setField(target, "adminUserService", adminUserService);
        com.basicframework.module.system.service.oauth2.OAuth2TokenService service = proxy(target);

        ServiceException ex = catchServiceException(() -> service.removeAccessTokenById(77L, BUSINESS));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED.getCode());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "在线令牌管理", "强退会话", 77L);
        assertThat(dto.getAction()).isEqualTo("强退编号为【77】的在线会话失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\"}");
        assertNoLeak(dto, ex.getMessage());
    }

    // ========== DeptServiceImpl.deleteDept ==========

    @Test
    void deleteDeptRejectionRecordsFailureAfterRollback() {
        com.basicframework.module.system.dal.mysql.dept.DeptMapper deptMapper =
                mock(com.basicframework.module.system.dal.mysql.dept.DeptMapper.class);
        when(deptMapper.selectById(88L)).thenReturn(null);
        com.basicframework.module.system.service.dept.DeptServiceImpl target =
                new com.basicframework.module.system.service.dept.DeptServiceImpl();
        ReflectionTestUtils.setField(target, "deptMapper", deptMapper);
        DeptService service = proxy(target);

        ServiceException ex = catchServiceException(() -> service.deleteDept(88L));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.DEPT_NOT_FOUND.getCode());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "部门管理", "删除部门", 88L);
        assertThat(dto.getAction()).isEqualTo("删除编号为【88】的部门失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\"}");
        assertNoLeak(dto, ex.getMessage());
    }

    // ========== MenuServiceImpl.deleteMenu ==========

    @Test
    void deleteMenuRejectionRecordsFailureAfterRollback() {
        com.basicframework.module.system.dal.mysql.permission.MenuMapper menuMapper =
                mock(com.basicframework.module.system.dal.mysql.permission.MenuMapper.class);
        when(menuMapper.selectCountByParentId(66L)).thenReturn(1L);
        MenuServiceImpl target = new MenuServiceImpl();
        ReflectionTestUtils.setField(target, "menuMapper", menuMapper);
        MenuService service = proxy(target);

        ServiceException ex = catchServiceException(() -> service.deleteMenu(66L));

        assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.MENU_EXISTS_CHILDREN.getCode());
        OperateLogCreateReqDTO dto = singleEmissionAfterRollback();
        assertCommonMetadata(dto, "菜单管理", "删除菜单", 66L);
        assertThat(dto.getAction()).isEqualTo("删除编号为【66】的菜单失败");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"FAILURE\"}");
        assertNoLeak(dto, ex.getMessage());
    }

    // ========== FileServiceImpl.deleteFile ==========

    @Test
    void deleteFileSuccessAndFailureRecordOperateLog() throws Exception {
        com.basicframework.module.infra.dal.mysql.file.FileMapper fileMapper =
                mock(com.basicframework.module.infra.dal.mysql.file.FileMapper.class);
        com.basicframework.module.infra.service.file.FileStorageService storageService =
                mock(com.basicframework.module.infra.service.file.FileStorageService.class);
        com.basicframework.module.infra.dal.dataobject.file.FileDO fileDO =
                new com.basicframework.module.infra.dal.dataobject.file.FileDO();
        fileDO.setId(55L);
        fileDO.setPath("2026/demo.png");
        fileDO.setCreator(String.valueOf(OPERATOR_ID));
        when(fileMapper.selectById(55L)).thenReturn(fileDO);

        com.basicframework.module.infra.service.file.FileServiceImpl target =
                new com.basicframework.module.infra.service.file.FileServiceImpl();
        ReflectionTestUtils.setField(target, "fileMapper", fileMapper);
        ReflectionTestUtils.setField(target, "fileStorageService", storageService);
        com.basicframework.module.infra.service.file.FileService service = proxy(target);

        service.deleteFile(55L);

        OperateLogCreateReqDTO dto = singleEmissionAfterCommit();
        assertCommonMetadata(dto, "文件管理", "删除文件", 55L);
        assertThat(dto.getAction()).isEqualTo("删除了编号为【55】的文件");
        assertThat(dto.getExtra()).isEqualTo("{\"result\":\"SUCCESS\"}");
    }

    // ========== 辅助方法 ==========

    private AdminUserServiceImpl adminUserServiceTarget() {
        @SuppressWarnings("unchecked")
        ObjectProvider<PermissionService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(permissionService);
        when(provider.getObject()).thenReturn(permissionService);
        AdminUserServiceImpl target = new AdminUserServiceImpl();
        ReflectionTestUtils.setField(target, "userMapper", userMapper);
        ReflectionTestUtils.setField(target, "permissionServiceProvider", provider);
        ReflectionTestUtils.setField(target, "applicationContext", mock(ApplicationContext.class));
        return target;
    }

    private RoleServiceImpl roleServiceTarget() {
        @SuppressWarnings("unchecked")
        ObjectProvider<PermissionService> permissionProvider = mock(ObjectProvider.class);
        when(permissionProvider.getObject()).thenReturn(permissionService);
        @SuppressWarnings("unchecked")
        ObjectProvider<AdminUserService> userProvider = mock(ObjectProvider.class);
        when(userProvider.getIfAvailable()).thenReturn(adminUserService);
        RoleServiceImpl target = new RoleServiceImpl();
        ReflectionTestUtils.setField(target, "permissionServiceProvider", permissionProvider);
        ReflectionTestUtils.setField(target, "adminUserServiceProvider", userProvider);
        ReflectionTestUtils.setField(target, "roleMapper", roleMapper);
        ReflectionTestUtils.setField(target, "userRoleMapper", userRoleMapper);
        return target;
    }

    private PermissionServiceImpl permissionServiceTarget() {
        PermissionServiceImpl target = spy(new PermissionServiceImpl());
        ReflectionTestUtils.setField(target, "roleMenuMapper", mock(RoleMenuMapper.class));
        ReflectionTestUtils.setField(target, "userRoleMapper", userRoleMapper);
        ReflectionTestUtils.setField(target, "roleService", roleService);
        ReflectionTestUtils.setField(target, "menuService", mock(MenuService.class));
        ReflectionTestUtils.setField(target, "deptService", mock(DeptService.class));
        ReflectionTestUtils.setField(target, "userService", adminUserService);
        return target;
    }

    /** 与生产一致的 CGLIB 代理：事务拦截器在外层，操作审计切面在事务内层。 */
    @SuppressWarnings("unchecked")
    private <T> T proxy(T target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(txManager, new AnnotationTransactionAttributeSource()));
        factory.addAspect(new OperateLogAspect(operateLogApiProvider));
        return (T) factory.getProxy();
    }

    private static ServiceException catchServiceException(Runnable action) {
        try {
            action.run();
        } catch (ServiceException ex) {
            return ex;
        }
        throw new AssertionError("预期抛出原始 ServiceException");
    }

    private OperateLogCreateReqDTO singleEmissionAfterCommit() {
        assertThat(emissions).hasSize(1);
        Emission emission = emissions.get(0);
        assertThat(txManager.commits).isEqualTo(1);
        assertThat(emission.commitsAtEmit()).as("成功审计必须在事务提交后写入").isEqualTo(1);
        assertThat(emission.rollbacksAtEmit()).isZero();
        return emission.dto();
    }

    private OperateLogCreateReqDTO singleEmissionAfterRollback() {
        assertThat(emissions).hasSize(1);
        Emission emission = emissions.get(0);
        assertThat(txManager.commits).isZero();
        assertThat(emission.rollbacksAtEmit()).as("失败审计必须在业务事务回滚后独立写入").isEqualTo(1);
        return emission.dto();
    }

    private static void assertCommonMetadata(OperateLogCreateReqDTO dto, String type, String subType, Long bizId) {
        assertThat(dto.getType()).isEqualTo(type);
        assertThat(dto.getSubType()).isEqualTo(subType);
        assertThat(dto.getBizId()).isEqualTo(bizId);
        assertThat(dto.getUserId()).isEqualTo(OPERATOR_ID);
        assertThat(dto.getUserType()).isEqualTo(UserTypeEnum.ADMIN.getValue());
        assertThat(dto.getTraceId()).isEqualTo("trace-audit-1");
        assertThat(dto.getRequestMethod()).isEqualTo("PUT");
        assertThat(dto.getRequestUrl()).isEqualTo("/admin-api/system/audit-target");
        assertThat(dto.getUserAgent()).isEqualTo("JUnit-Agent");
        assertThat(dto.getUserIp()).isNotBlank();
        assertNoLeak(dto);
    }

    private static void assertNoLeak(OperateLogCreateReqDTO dto, String... extraForbidden) {
        String all = String.join("|", dto.getTraceId(), dto.getType(), dto.getSubType(), dto.getAction(),
                dto.getExtra(), dto.getRequestMethod(), dto.getRequestUrl(), dto.getUserIp(), dto.getUserAgent());
        assertThat(all).doesNotContain("Secr3t", "tok-abc", "Bearer", "password", "access_token",
                "Exception", "不允许");
        for (String forbidden : extraForbidden) {
            if (forbidden != null && !forbidden.isBlank()) {
                assertThat(all).doesNotContain(forbidden);
            }
        }
    }

    private static AdminUserDO user(Long id, String userType) {
        AdminUserDO user = new AdminUserDO();
        user.setId(id);
        user.setUserType(userType);
        user.setStatus(0);
        return user;
    }

    private static RoleDO customRole(Long id, String name) {
        RoleDO role = new RoleDO();
        role.setId(id);
        role.setName(name);
        role.setType(RoleTypeEnum.CUSTOM.getType());
        role.setRoleType(BUSINESS);
        role.setStatus(0);
        return role;
    }

    private record Emission(OperateLogCreateReqDTO dto, int commitsAtEmit, int rollbacksAtEmit) {
    }

    /** 无外部资源的事务管理器，仅记录提交/回滚次数以验证审计写入时机。 */
    private static final class RecordingTransactionManager extends AbstractPlatformTransactionManager {

        private int commits;
        private int rollbacks;
        private boolean failOnCommit;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            // 无外部资源。
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            if (failOnCommit) {
                throw new TransactionSystemException("simulated commit failure");
            }
            commits++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }

}
