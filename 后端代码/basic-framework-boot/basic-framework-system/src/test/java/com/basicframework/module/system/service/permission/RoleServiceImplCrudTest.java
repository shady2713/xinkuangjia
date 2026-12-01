package com.basicframework.module.system.service.permission;

import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.module.system.controller.admin.permission.vo.role.RolePageReqVO;
import com.basicframework.module.system.controller.admin.permission.vo.role.RoleSaveReqVO;
import com.basicframework.module.system.dal.dataobject.permission.RoleDO;
import com.basicframework.module.system.dal.dataobject.permission.UserRoleDO;
import com.basicframework.module.system.dal.mysql.permission.RoleMapper;
import com.basicframework.module.system.dal.mysql.permission.UserRoleMapper;
import com.basicframework.module.system.enums.ErrorCodeConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.permission.DataScopeEnum;
import com.basicframework.module.system.enums.permission.RoleCodeEnum;
import com.basicframework.module.system.enums.permission.RoleTypeEnum;
import com.basicframework.module.system.service.user.AdminUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 覆盖 {@link RoleServiceImpl} 的创建、更新、数据范围设置、引用检查、删除与校验分支。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class RoleServiceImplCrudTest {

    @Mock
    private RoleMapper roleMapper;
    @Mock
    private UserRoleMapper userRoleMapper;
    @Mock
    private PermissionService permissionService;
    @Mock
    private AdminUserService adminUserService;
    @Mock
    private ObjectProvider<PermissionService> permissionProvider;
    @Mock
    private ObjectProvider<AdminUserService> userProvider;

    private RoleServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RoleServiceImpl();
        ReflectionTestUtils.setField(service, "roleMapper", roleMapper);
        ReflectionTestUtils.setField(service, "userRoleMapper", userRoleMapper);
        ReflectionTestUtils.setField(service, "permissionServiceProvider", permissionProvider);
        ReflectionTestUtils.setField(service, "adminUserServiceProvider", userProvider);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void loginPlatform(Long userId, String platform) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
        when(userProvider.getIfAvailable()).thenReturn(adminUserService);
        when(adminUserService.getLoginUserTypeOrDefault()).thenReturn(platform);
    }

    @Test
    void createsUpdatesDataScopeDeletesAndValidatesRoles() {
        loginPlatform(1L, AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        when(permissionProvider.getObject()).thenReturn(permissionService);

        RoleSaveReqVO createReq = new RoleSaveReqVO();
        createReq.setName("  审核员 ");
        createReq.setCode(" auditor ");
        createReq.setRoleType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        createReq.setSort(1);

        doAnswer(inv -> {
            RoleDO r = inv.getArgument(0);
            r.setId(10L);
            assertThat(r.getName()).isEqualTo("审核员");
            assertThat(r.getCode()).isEqualTo("auditor");
            assertThat(r.getDataScope()).isEqualTo(DataScopeEnum.SELF.getScope());
            return 1;
        }).when(roleMapper).insert(any(RoleDO.class));
        assertThat(service.createRole(createReq, null)).isEqualTo(10L);

        // 更新角色及数据范围
        RoleDO existing = new RoleDO();
        existing.setId(10L);
        existing.setName("审核员");
        existing.setCode("auditor");
        existing.setType(RoleTypeEnum.CUSTOM.getType());
        existing.setStatus(CommonStatusEnum.ENABLE.getStatus());
        existing.setRoleType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        when(roleMapper.selectById(10L)).thenReturn(existing);

        createReq.setId(10L);
        createReq.setStatus(CommonStatusEnum.ENABLE.getStatus());
        service.updateRole(createReq);
        verify(roleMapper).updateById(any(RoleDO.class));

        service.updateRoleDataScope(10L, DataScopeEnum.DEPT_CUSTOM.getScope(), Set.of(100L));
        service.updateRoleDataScope(10L, DataScopeEnum.ALL.getScope(), Set.of(100L));

        // 存在用户引用时拒绝停用与删除
        when(userRoleMapper.selectListByRoleIds(List.of(10L))).thenReturn(List.of(new UserRoleDO()));
        createReq.setStatus(CommonStatusEnum.DISABLE.getStatus());
        assertThatThrownBy(() -> service.updateRole(createReq))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_IS_REFERENCED.getCode()));
        assertThatThrownBy(() -> service.deleteRole(10L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_IS_REFERENCED.getCode()));

        // 无引用时允许单个和批量删除
        when(userRoleMapper.selectListByRoleIds(List.of(10L))).thenReturn(List.of());
        service.deleteRole(10L);
        verify(roleMapper).deleteById(10L);
        verify(permissionService).processRoleDeleted(10L);

        service.deleteRoleList(List.of(10L));
        verify(roleMapper).deleteByIds(List.of(10L));

        // 系统内置角色不允许修改
        RoleDO sysRole = new RoleDO();
        sysRole.setId(1L);
        sysRole.setType(RoleTypeEnum.SYSTEM.getType());
        sysRole.setRoleType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        when(roleMapper.selectById(1L)).thenReturn(sysRole);
        assertThatThrownBy(() -> service.validateRoleForUpdate(1L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_CAN_NOT_UPDATE_SYSTEM_TYPE_ROLE.getCode()));

        // 禁止创建 super_admin 编码与重名/重码
        assertThatThrownBy(() -> service.validateRoleDuplicate("超管", RoleCodeEnum.SUPER_ADMIN.getCode(), null))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_ADMIN_CODE_ERROR.getCode()));
        when(roleMapper.selectByName("审核员")).thenReturn(existing);
        assertThatThrownBy(() -> service.validateRoleDuplicate("审核员", "other", 99L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.ROLE_NAME_DUPLICATE.getCode()));

        // 查询与校验列表
        when(roleMapper.selectByIds(List.of(10L))).thenReturn(List.of(existing));
        service.validateRoleList(List.of(10L));
        when(roleMapper.selectPage(any(RolePageReqVO.class))).thenReturn(new PageResult<>(List.of(existing), 1L));
        assertThat(service.getRolePage(new RolePageReqVO()).getTotal()).isEqualTo(1L);
    }
}
