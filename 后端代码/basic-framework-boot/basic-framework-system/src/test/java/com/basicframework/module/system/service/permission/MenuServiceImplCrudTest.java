package com.basicframework.module.system.service.permission;

import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.module.system.controller.admin.permission.vo.menu.MenuListReqVO;
import com.basicframework.module.system.controller.admin.permission.vo.menu.MenuSaveVO;
import com.basicframework.module.system.dal.dataobject.permission.MenuDO;
import com.basicframework.module.system.dal.mysql.permission.MenuMapper;
import com.basicframework.module.system.enums.ErrorCodeConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.permission.MenuTypeEnum;
import com.basicframework.module.system.enums.permission.RoleCodeEnum;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 覆盖 {@link MenuServiceImpl} 的完整菜单 CRUD、层级校验、环路防护、禁用子树过滤与查询分支。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class MenuServiceImplCrudTest {

    @Mock
    private MenuMapper menuMapper;
    @Mock
    private PermissionService permissionService;
    @Mock
    private AdminUserService adminUserService;
    @Mock
    private RoleService roleService;
    @Mock
    private ObjectProvider<PermissionService> permissionProvider;
    @Mock
    private ObjectProvider<AdminUserService> userProvider;
    @Mock
    private ObjectProvider<RoleService> roleProvider;

    private MenuServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new MenuServiceImpl();
        ReflectionTestUtils.setField(service, "menuMapper", menuMapper);
        ReflectionTestUtils.setField(service, "permissionServiceProvider", permissionProvider);
        ReflectionTestUtils.setField(service, "adminUserServiceProvider", userProvider);
        ReflectionTestUtils.setField(service, "roleServiceProvider", roleProvider);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void loginAsSuperAdmin(Long userId) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
        when(permissionProvider.getIfAvailable()).thenReturn(permissionService);
        when(permissionService.hasAnyRoles(userId, RoleCodeEnum.SUPER_ADMIN.getCode())).thenReturn(true);
    }

    @Test
    void createsUpdatesDeletesAndQueriesMenusAsSuperAdmin() {
        loginAsSuperAdmin(1L);
        when(permissionProvider.getObject()).thenReturn(permissionService);

        MenuDO parentDir = new MenuDO();
        parentDir.setId(10L);
        parentDir.setParentId(MenuDO.ID_ROOT);
        parentDir.setType(MenuTypeEnum.DIR.getType());
        parentDir.setMenuType(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        when(menuMapper.selectById(10L)).thenReturn(parentDir);

        MenuSaveVO createReq = new MenuSaveVO();
        createReq.setParentId(10L);
        createReq.setName("  按钮权限  ");
        createReq.setType(MenuTypeEnum.BUTTON.getType());
        createReq.setPermission(" system:demo:create ");
        createReq.setComponentName("  DemoComp ");
        createReq.setComponent("demo/index");
        createReq.setIcon("ep:plus");
        createReq.setPath("/demo");
        createReq.setMenuType(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        createReq.setStatus(CommonStatusEnum.ENABLE.getStatus());

        doAnswer(inv -> {
            MenuDO arg = inv.getArgument(0);
            arg.setId(20L);
            // 按钮节点自动清空 component/componentName/icon/path
            assertThat(arg.getComponent()).isEmpty();
            assertThat(arg.getIcon()).isEmpty();
            assertThat(arg.getName()).isEqualTo("按钮权限");
            assertThat(arg.getPermission()).isEqualTo("system:demo:create");
            return 1;
        }).when(menuMapper).insert(any(MenuDO.class));

        Long createdId = service.createMenu(createReq);
        assertThat(createdId).isEqualTo(20L);

        // 更新菜单
        MenuDO existing = new MenuDO();
        existing.setId(20L);
        existing.setParentId(10L);
        existing.setType(MenuTypeEnum.MENU.getType());
        existing.setMenuType(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        when(menuMapper.selectById(20L)).thenReturn(existing);
        createReq.setId(20L);
        createReq.setType(MenuTypeEnum.MENU.getType());
        service.updateMenu(createReq);
        verify(menuMapper).updateById(any(MenuDO.class));

        // 单个和批量删除
        when(menuMapper.selectCountByParentId(20L)).thenReturn(0L);
        service.deleteMenu(20L);
        verify(menuMapper).deleteById(20L);
        verify(permissionService).processMenuDeleted(20L);

        service.deleteMenuList(List.of(20L));
        verify(menuMapper).deleteByIds(List.of(20L));

        // 查询类方法
        when(menuMapper.selectList()).thenReturn(List.of(parentDir));
        when(menuMapper.selectListByMenuType(AdminPlatformTypeEnum.SUPER_ADMIN.getType())).thenReturn(List.of(parentDir));
        when(menuMapper.selectList(any(MenuListReqVO.class))).thenReturn(List.of(parentDir));
        when(menuMapper.selectListByPermission("system:demo:create")).thenReturn(List.of(existing));
        when(menuMapper.selectByIds(List.of(10L))).thenReturn(List.of(parentDir));

        assertThat(service.getMenuList()).hasSize(1);
        assertThat(service.getMenuListByMenuType(AdminPlatformTypeEnum.SUPER_ADMIN.getType())).hasSize(1);
        assertThat(service.getMenuListFiltered(new MenuListReqVO())).hasSize(1);
        assertThat(service.getMenuIdListByPermissionFromCache("system:demo:create")).containsExactly(20L);
        assertThat(service.getMenu(10L)).isSameAs(parentDir);
        assertThat(service.getMenuList(List.of())).isEmpty();
        assertThat(service.getMenuList(List.of(10L))).hasSize(1);
    }

    @Test
    void validatesParentCyclesDuplicatesAndFiltersDisabledSubtrees() {
        // 不能设置自己为父菜单
        assertThatThrownBy(() -> service.validateParentMenu(10L, 10L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.MENU_PARENT_ERROR.getCode()));

        // 父菜单不存在
        when(menuMapper.selectById(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.validateParentMenu(99L, 10L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.MENU_PARENT_NOT_EXISTS.getCode()));

        // 父菜单不能是按钮
        MenuDO buttonParent = new MenuDO();
        buttonParent.setId(50L);
        buttonParent.setType(MenuTypeEnum.BUTTON.getType());
        when(menuMapper.selectById(50L)).thenReturn(buttonParent);
        assertThatThrownBy(() -> service.validateParentMenu(50L, 10L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.MENU_PARENT_NOT_DIR_OR_MENU.getCode()));

        // 多跳环路检测：10 -> 20 -> 30，试图将 10 挂到 30 下
        MenuDO m30 = new MenuDO();
        m30.setId(30L);
        m30.setParentId(20L);
        m30.setType(MenuTypeEnum.DIR.getType());
        MenuDO m20 = new MenuDO();
        m20.setId(20L);
        m20.setParentId(10L);
        m20.setType(MenuTypeEnum.DIR.getType());
        when(menuMapper.selectById(30L)).thenReturn(m30);
        when(menuMapper.selectById(20L)).thenReturn(m20);
        assertThatThrownBy(() -> service.validateParentMenu(30L, 10L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.MENU_PARENT_ERROR.getCode()));

        // 重名与重组件名校验
        MenuDO existing = new MenuDO();
        existing.setId(77L);
        when(menuMapper.selectByParentIdAndName(0L, "系统")).thenReturn(existing);
        assertThatThrownBy(() -> service.validateMenuName(0L, "系统", null))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.MENU_NAME_DUPLICATE.getCode()));
        service.validateMenuName(0L, "系统", 77L);

        when(menuMapper.selectByComponentName("SystemUser")).thenReturn(existing);
        assertThatThrownBy(() -> service.validateMenuComponentName("SystemUser", 88L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.MENU_COMPONENT_NAME_DUPLICATE.getCode()));
        service.validateMenuComponentName("SystemUser", 77L);

        // 禁用子树与环路节点过滤
        MenuDO rootEnabled = new MenuDO();
        rootEnabled.setId(1L);
        rootEnabled.setParentId(MenuDO.ID_ROOT);
        rootEnabled.setStatus(CommonStatusEnum.ENABLE.getStatus());

        MenuDO childOk = new MenuDO();
        childOk.setId(2L);
        childOk.setParentId(1L);
        childOk.setStatus(CommonStatusEnum.ENABLE.getStatus());

        MenuDO rootDisabled = new MenuDO();
        rootDisabled.setId(3L);
        rootDisabled.setParentId(MenuDO.ID_ROOT);
        rootDisabled.setStatus(CommonStatusEnum.DISABLE.getStatus());

        MenuDO childUnderDisabled = new MenuDO();
        childUnderDisabled.setId(4L);
        childUnderDisabled.setParentId(3L);
        childUnderDisabled.setStatus(CommonStatusEnum.ENABLE.getStatus());

        MenuDO cycleA = new MenuDO();
        cycleA.setId(5L);
        cycleA.setParentId(6L);
        cycleA.setStatus(CommonStatusEnum.ENABLE.getStatus());
        MenuDO cycleB = new MenuDO();
        cycleB.setId(6L);
        cycleB.setParentId(5L);
        cycleB.setStatus(CommonStatusEnum.ENABLE.getStatus());

        assertThat(service.filterDisableMenus(List.of())).isEmpty();
        assertThat(service.filterDisableMenus(List.of(rootEnabled, childOk, rootDisabled, childUnderDisabled, cycleA, cycleB)))
                .extracting(MenuDO::getId)
                .containsExactly(1L, 2L);
    }
}
