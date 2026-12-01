package com.basicframework.module.system.service.dept;

import com.basicframework.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.module.system.controller.admin.dept.vo.dept.DeptListReqVO;
import com.basicframework.module.system.controller.admin.dept.vo.dept.DeptSaveReqVO;
import com.basicframework.module.system.dal.dataobject.dept.DeptDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.dal.mysql.dept.DeptMapper;
import com.basicframework.module.system.enums.ErrorCodeConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.service.permission.PermissionService;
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
 * 覆盖 {@link DeptServiceImpl} 的完整 CRUD、环路校验、负责人/活跃用户检查、递归子树与列表查询分支。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class DeptServiceImplCrudTest {

    @Mock
    private DeptMapper deptMapper;
    @Mock
    private AdminUserService adminUserService;
    @Mock
    private PermissionService permissionService;
    @Mock
    private ObjectProvider<AdminUserService> userProvider;
    @Mock
    private ObjectProvider<PermissionService> permissionProvider;

    private DeptServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new DeptServiceImpl();
        ReflectionTestUtils.setField(service, "deptMapper", deptMapper);
        ReflectionTestUtils.setField(service, "adminUserServiceProvider", userProvider);
        ReflectionTestUtils.setField(service, "permissionServiceProvider", permissionProvider);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void loginWithAllScope(Long userId, String platform) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
        DeptDataPermissionRespDTO allPerm = new DeptDataPermissionRespDTO();
        allPerm.setAll(true);
        when(permissionProvider.getIfAvailable()).thenReturn(permissionService);
        when(permissionService.getDeptDataPermission(userId)).thenReturn(allPerm);
        when(userProvider.getIfAvailable()).thenReturn(adminUserService);
        when(adminUserService.getLoginUserTypeOrDefault()).thenReturn(platform);
    }

    @Test
    void createsUpdatesDeletesAndListsDeptsWithPlatformAndLeaderValidation() {
        loginWithAllScope(1L, AdminPlatformTypeEnum.SUPER_ADMIN.getType());

        AdminUserDO leader = new AdminUserDO();
        leader.setId(5L);
        leader.setUserType(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        leader.setStatus(CommonStatusEnum.ENABLE.getStatus());
        when(adminUserService.getUser(5L)).thenReturn(leader);

        DeptSaveReqVO createReq = new DeptSaveReqVO();
        createReq.setName("  总公司  ");
        createReq.setSort(1);
        createReq.setLeaderUserId(5L);
        createReq.setStatus(CommonStatusEnum.ENABLE.getStatus());

        doAnswer(inv -> {
            DeptDO d = inv.getArgument(0);
            d.setId(100L);
            assertThat(d.getParentId()).isEqualTo(DeptDO.PARENT_ID_ROOT);
            assertThat(d.getName()).isEqualTo("总公司");
            assertThat(d.getRoleType()).isEqualTo(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
            return 1;
        }).when(deptMapper).insert(any(DeptDO.class));
        assertThat(service.createDept(createReq)).isEqualTo(100L);

        // 更新部门
        DeptDO existing = new DeptDO();
        existing.setId(100L);
        existing.setParentId(DeptDO.PARENT_ID_ROOT);
        existing.setRoleType(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        existing.setStatus(CommonStatusEnum.ENABLE.getStatus());
        existing.setSort(2);
        when(deptMapper.selectById(100L)).thenReturn(existing);

        createReq.setId(100L);
        service.updateDept(createReq);
        verify(deptMapper).updateById(any(DeptDO.class));

        // 删除：存在活跃用户时拒绝
        when(deptMapper.selectCountByParentId(100L)).thenReturn(0L);
        when(adminUserService.getUserListByDeptIds(List.of(100L))).thenReturn(List.of(leader));
        assertThatThrownBy(() -> service.deleteDept(100L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.DEPT_EXISTS_USER.getCode()));

        // 无活跃用户时允许删除和批量删除
        when(adminUserService.getUserListByDeptIds(List.of(100L))).thenReturn(List.of());
        service.deleteDept(100L);
        verify(deptMapper).deleteById(100L);

        when(deptMapper.selectCount(any())).thenReturn(0L);
        service.deleteDeptList(List.of(100L));
        verify(deptMapper).deleteByIds(List.of(100L));

        // 列表按平台过滤并按 sort 排序
        DeptDO otherPlatform = new DeptDO();
        otherPlatform.setId(200L);
        otherPlatform.setRoleType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        otherPlatform.setSort(1);
        DeptDO sameFirst = new DeptDO();
        sameFirst.setId(101L);
        sameFirst.setRoleType(AdminPlatformTypeEnum.SUPER_ADMIN.getType());
        sameFirst.setSort(1);
        when(deptMapper.selectList(any(DeptListReqVO.class))).thenReturn(List.of(existing, otherPlatform, sameFirst));
        assertThat(service.getDeptList(new DeptListReqVO()))
                .extracting(DeptDO::getId)
                .containsExactly(101L, 100L);
    }

    @Test
    void validatesCyclesDuplicatesChildrenAndDeptListStatuses() {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(1L);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
        when(userProvider.getIfAvailable()).thenReturn(adminUserService);
        when(adminUserService.getLoginUserTypeOrDefault()).thenReturn(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());

        // 自引用与环路
        assertThatThrownBy(() -> service.validateParentDept(10L, 10L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.DEPT_PARENT_ERROR.getCode()));

        DeptDO d30 = new DeptDO();
        d30.setId(30L);
        d30.setParentId(20L);
        d30.setRoleType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        DeptDO d20 = new DeptDO();
        d20.setId(20L);
        d20.setParentId(10L);
        d20.setRoleType(AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        when(deptMapper.selectById(30L)).thenReturn(d30);
        when(deptMapper.selectById(20L)).thenReturn(d20);
        assertThatThrownBy(() -> service.validateParentDept(10L, 30L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.DEPT_PARENT_IS_CHILD.getCode()));

        // 同级重名
        when(deptMapper.selectByParentIdAndName(0L, "研发部")).thenReturn(d20);
        assertThatThrownBy(() -> service.validateDeptNameUnique(null, 0L, "研发部"))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.DEPT_NAME_DUPLICATE.getCode()));
        service.validateDeptNameUnique(20L, 0L, "研发部");

        // 递归子部门遍历与缓存 ID 集合
        when(deptMapper.selectListByParentId(Set.of(10L))).thenReturn(List.of(d20));
        when(deptMapper.selectListByParentId(Set.of(20L))).thenReturn(List.of(d30));
        when(deptMapper.selectListByParentId(Set.of(30L))).thenReturn(List.of());
        assertThat(service.getChildDeptIdListFromCache(10L)).containsExactlyInAnyOrder(20L, 30L);

        // validateDeptList：存在启用通过，停用拒绝
        d20.setStatus(CommonStatusEnum.ENABLE.getStatus());
        d30.setStatus(CommonStatusEnum.DISABLE.getStatus());
        when(deptMapper.selectByIds(List.of(20L))).thenReturn(List.of(d20));
        service.validateDeptList(List.of(20L));

        when(deptMapper.selectByIds(List.of(30L))).thenReturn(List.of(d30));
        assertThatThrownBy(() -> service.validateDeptList(List.of(30L)))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.DEPT_NOT_ENABLE.getCode()));

        assertThat(service.getDeptByName(" ")).isNull();
        assertThat(service.getDeptList(List.of())).isEmpty();
    }
}
