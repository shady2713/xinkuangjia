package com.basicframework.module.system.service.permission;

import cn.hutool.core.collection.CollUtil;
import com.basicframework.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import com.basicframework.framework.datapermission.core.util.DataPermissionUtils;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import com.basicframework.module.system.dal.dataobject.permission.MenuDO;
import com.basicframework.module.system.dal.dataobject.permission.RoleDO;
import com.basicframework.module.system.dal.dataobject.permission.RoleMenuDO;
import com.basicframework.module.system.dal.dataobject.permission.UserRoleDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.enums.ErrorCodeConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.permission.DataScopeEnum;
import com.basicframework.module.system.enums.permission.RoleCodeEnum;
import com.basicframework.module.system.enums.permission.RoleTypeEnum;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.framework.common.util.collection.CollectionUtils.convertSet;

/**
 * 权限授予与反提权边界校验器（无状态），集中处理角色-菜单、用户-角色及数据范围授权的同平台与权限子集校验。
 *
 * @author shady
 */
final class PermissionAuthorityValidator {

    /**
     * 对所有操作者校验自定义数据范围的部门集合：DEPT_CUSTOM 必须非空、全部存在、启用且归属同平台；其余范围统一清空部门集合。
     */
    Set<Long> validateAndNormalizeDataScopeDeptIds(PermissionServiceImpl owner, RoleDO role,
                                                   Integer dataScope, Set<Long> dataScopeDeptIds) {
        if (!Objects.equals(dataScope, DataScopeEnum.DEPT_CUSTOM.getScope())) {
            return Collections.emptySet();
        }
        if (CollUtil.isEmpty(dataScopeDeptIds)) {
            throw exception(ErrorCodeConstants.DEPT_NOT_FOUND);
        }
        owner.deptService().validateDeptList(dataScopeDeptIds);
        String targetRoleType = AdminPlatformTypeEnum.defaultType(role.getRoleType());
        for (var dept : owner.deptService().getDeptList(dataScopeDeptIds)) {
            if (!AdminPlatformTypeEnum.isSame(dept.getRoleType(), targetRoleType)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
        }
        return dataScopeDeptIds;
    }

    /**
     * 校验非超管操作者对目标角色既有的菜单与数据范围具备完全支配能力，防止低权限管理员通过改范围或清空菜单破坏高权限角色。
     */
    void validateOperatorDominatesExistingRole(PermissionServiceImpl owner, RoleDO role,
                                               List<AdminUserDO> holderUsers) {
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        String loginUserType = owner.userService().getLoginUserTypeOrDefault();
        Set<Long> operatorRoleIds = getSamePlatformEnableRoleIds(owner, operatorId, loginUserType);
        if (owner.roleService().hasAnySuperAdmin(operatorRoleIds)) {
            return;
        }
        if (role.getDataScope() != null) {
            validateOperatorDataScopeAuthority(owner, role.getDataScope(), role.getDataScopeDeptIds(),
                    holderUsers, false);
        }
        Set<Long> existingMenus = convertSet(
                owner.roleMenuMapper().selectListByRoleId(role.getId()), RoleMenuDO::getMenuId);
        if (CollUtil.isNotEmpty(existingMenus)) {
            Set<Long> operatorMenuIds = owner.getRoleMenuListByRoleId(operatorRoleIds);
            if (!operatorMenuIds.containsAll(existingMenus)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
        }
    }

    /**
     * 校验非超管操作员授予角色的数据权限范围不得超越自身数据权限边界及受影响用户的部门边界。
     */
    void validateOperatorDataScopeAuthority(PermissionServiceImpl owner, Integer dataScope,
                                            Set<Long> dataScopeDeptIds, List<AdminUserDO> affectedUsers,
                                            boolean includeOperatorDept) {
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        String loginUserType = owner.userService().getLoginUserTypeOrDefault();
        List<RoleDO> operatorRoles = getSamePlatformEnableRoles(owner, operatorId, loginUserType);
        Set<Long> operatorRoleIds = convertSet(operatorRoles, RoleDO::getId);
        if (owner.roleService().hasAnySuperAdmin(operatorRoleIds)) {
            return;
        }
        DeptDataPermissionRespDTO operatorPerm = owner.getDeptDataPermission(operatorId);
        if (Boolean.TRUE.equals(operatorPerm.getAll())) {
            return;
        }
        if (Objects.equals(dataScope, DataScopeEnum.ALL.getScope())) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        if (Objects.equals(dataScope, DataScopeEnum.DEPT_CUSTOM.getScope())) {
            validateDeptCustomAuthority(dataScopeDeptIds, operatorPerm, affectedUsers);
            return;
        }
        if (Objects.equals(dataScope, DataScopeEnum.DEPT_ONLY.getScope())
                || Objects.equals(dataScope, DataScopeEnum.DEPT_AND_CHILD.getScope())) {
            validateDynamicDeptAuthority(owner, dataScope, operatorRoles, operatorPerm, operatorId,
                    affectedUsers, includeOperatorDept);
        }
    }

    /**
     * 校验角色存在、非系统内置角色、同平台归属，且非超管操作员不得越权分配自身未持有的菜单或破坏高于自身边界的角色。
     */
    void validateRoleMenuPlatform(PermissionServiceImpl owner, Long roleId, Set<Long> menuIds) {
        RoleDO role = validateRolePlatform(owner, roleId);
        if (RoleTypeEnum.SYSTEM.getType().equals(role.getType())) {
            throw exception(ErrorCodeConstants.ROLE_CAN_NOT_UPDATE_SYSTEM_TYPE_ROLE);
        }
        String loginUserType = owner.userService().getLoginUserTypeOrDefault();
        List<MenuDO> menus = CollUtil.isEmpty(menuIds)
                ? Collections.emptyList() : owner.menuService().getMenuList(menuIds);
        if (CollUtil.isNotEmpty(menuIds) && !convertSet(menus, MenuDO::getId).containsAll(menuIds)) {
            throw exception(ErrorCodeConstants.MENU_NOT_EXISTS);
        }
        for (MenuDO menu : menus) {
            if (!AdminPlatformTypeEnum.isSame(menu.getMenuType(), loginUserType)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
        }
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        Set<Long> operatorRoleIds = getSamePlatformEnableRoleIds(owner, operatorId, loginUserType);
        if (!owner.roleService().hasAnySuperAdmin(operatorRoleIds)) {
            Set<Long> operatorMenuIds = owner.getRoleMenuListByRoleId(operatorRoleIds);
            if (CollUtil.isNotEmpty(menuIds) && !operatorMenuIds.containsAll(menuIds)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            Set<Long> existingRoleMenus = convertSet(
                    owner.roleMenuMapper().selectListByRoleId(roleId), RoleMenuDO::getMenuId);
            if (CollUtil.isNotEmpty(existingRoleMenus) && !operatorMenuIds.containsAll(existingRoleMenus)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            if (role.getDataScope() != null) {
                Set<Long> holderUserIds = convertSet(
                        owner.userRoleMapper().selectListByRoleIds(Collections.singleton(roleId)),
                        UserRoleDO::getUserId);
                List<AdminUserDO> holderUsers = CollUtil.isEmpty(holderUserIds)
                        ? Collections.emptyList()
                        : DataPermissionUtils.executeIgnore(() -> owner.userService().getUserList(holderUserIds));
                validateOperatorDataScopeAuthority(owner, role.getDataScope(), role.getDataScopeDeptIds(),
                        holderUsers, false);
            }
        }
    }

    /**
     * 校验目标用户存在、同平台归属，且非超管不得授予超管角色或超越自身权限边界的角色，也不得剥夺目标用户高于自身的既有角色。
     */
    void validateUserRolePlatform(PermissionServiceImpl owner, Long userId, Set<Long> roleIds) {
        AdminUserDO user = owner.userService().getUser(userId);
        if (user == null) {
            throw exception(ErrorCodeConstants.USER_NOT_EXISTS);
        }
        String loginUserType = owner.userService().getLoginUserTypeOrDefault();
        if (!AdminPlatformTypeEnum.isSame(user.getUserType(), loginUserType)) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        Set<Long> operatorRoleIds = getSamePlatformEnableRoleIds(owner, operatorId, loginUserType);
        boolean operatorIsSuperAdmin = owner.roleService().hasAnySuperAdmin(operatorRoleIds);
        Set<Long> operatorMenuIds = null;
        if (!operatorIsSuperAdmin) {
            Set<Long> dbRoleIds = convertSet(
                    owner.userRoleMapper().selectListByUserId(userId), UserRoleDO::getRoleId);
            if (owner.roleService().hasAnySuperAdmin(dbRoleIds)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            operatorMenuIds = validateRolesDominatedByOperator(
                    owner, dbRoleIds, user, loginUserType, operatorRoleIds, null);
        }
        if (CollUtil.isNotEmpty(roleIds)) {
            owner.roleService().validateRoleList(roleIds);
        }
        for (RoleDO role : owner.roleService().getRoleList(roleIds)) {
            if (!AdminPlatformTypeEnum.isSame(role.getRoleType(), loginUserType)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            if (!operatorIsSuperAdmin && RoleCodeEnum.isSuperAdmin(role.getCode())) {
                throw exception(ErrorCodeConstants.ROLE_ADMIN_CODE_ERROR, role.getCode());
            }
            if (!operatorIsSuperAdmin) {
                operatorMenuIds = validateSingleRoleDominatedByOperator(
                        owner, role, user, operatorRoleIds, operatorMenuIds);
            }
        }
    }

    /**
     * 校验目标角色存在并归属当前登录平台。
     */
    RoleDO validateRolePlatform(PermissionServiceImpl owner, Long roleId) {
        RoleDO role = owner.roleService().getRole(roleId);
        if (role == null) {
            throw exception(ErrorCodeConstants.ROLE_NOT_EXISTS);
        }
        if (!AdminPlatformTypeEnum.isSame(role.getRoleType(), owner.userService().getLoginUserTypeOrDefault())) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        return role;
    }

    Set<Long> getSamePlatformEnableRoleIds(PermissionServiceImpl owner, Long operatorId, String loginUserType) {
        return convertSet(getSamePlatformEnableRoles(owner, operatorId, loginUserType), RoleDO::getId);
    }

    private Set<Long> validateRolesDominatedByOperator(PermissionServiceImpl owner, Set<Long> targetRoleIds,
                                                       AdminUserDO user, String loginUserType,
                                                       Set<Long> operatorRoleIds, Set<Long> cachedOperatorMenuIds) {
        if (CollUtil.isEmpty(targetRoleIds)) {
            return cachedOperatorMenuIds;
        }
        Set<Long> operatorMenuIds = cachedOperatorMenuIds;
        for (RoleDO existingRole : owner.roleService().getRoleList(targetRoleIds)) {
            if (!AdminPlatformTypeEnum.isSame(existingRole.getRoleType(), loginUserType)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            operatorMenuIds = validateSingleRoleDominatedByOperator(
                    owner, existingRole, user, operatorRoleIds, operatorMenuIds);
        }
        return operatorMenuIds;
    }

    private Set<Long> validateSingleRoleDominatedByOperator(PermissionServiceImpl owner, RoleDO role,
                                                            AdminUserDO user, Set<Long> operatorRoleIds,
                                                            Set<Long> cachedOperatorMenuIds) {
        validateOperatorDataScopeAuthority(owner, role.getDataScope(), role.getDataScopeDeptIds(),
                Collections.singletonList(user), false);
        Set<Long> roleMenus = convertSet(
                owner.roleMenuMapper().selectListByRoleId(role.getId()), RoleMenuDO::getMenuId);
        if (CollUtil.isEmpty(roleMenus)) {
            return cachedOperatorMenuIds;
        }
        Set<Long> operatorMenuIds = cachedOperatorMenuIds != null
                ? cachedOperatorMenuIds : owner.getRoleMenuListByRoleId(operatorRoleIds);
        if (!operatorMenuIds.containsAll(roleMenus)) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        return operatorMenuIds;
    }

    private List<RoleDO> getSamePlatformEnableRoles(PermissionServiceImpl owner, Long operatorId, String loginUserType) {
        return owner.getEnableUserRoleListByUserIdFromCache(operatorId).stream()
                .filter(role -> AdminPlatformTypeEnum.isSame(role.getRoleType(), loginUserType))
                .toList();
    }

    private boolean hasSamePlatformDynamicScopeCapability(List<RoleDO> operatorRoles, Integer targetDataScope) {
        if (Objects.equals(targetDataScope, DataScopeEnum.DEPT_AND_CHILD.getScope())) {
            return operatorRoles.stream()
                    .anyMatch(role -> Objects.equals(role.getDataScope(), DataScopeEnum.DEPT_AND_CHILD.getScope()));
        }
        if (Objects.equals(targetDataScope, DataScopeEnum.DEPT_ONLY.getScope())) {
            return operatorRoles.stream().anyMatch(role ->
                    Objects.equals(role.getDataScope(), DataScopeEnum.DEPT_ONLY.getScope())
                            || Objects.equals(role.getDataScope(), DataScopeEnum.DEPT_AND_CHILD.getScope()));
        }
        return true;
    }

    private void validateDeptCustomAuthority(Set<Long> dataScopeDeptIds, DeptDataPermissionRespDTO operatorPerm,
                                             List<AdminUserDO> affectedUsers) {
        if (CollUtil.isEmpty(dataScopeDeptIds) || !operatorPerm.getDeptIds().containsAll(dataScopeDeptIds)) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        for (AdminUserDO affectedUser : CollUtil.emptyIfNull(affectedUsers)) {
            if (affectedUser != null && affectedUser.getDeptId() != null
                    && !operatorPerm.getDeptIds().contains(affectedUser.getDeptId())) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
        }
    }

    private void validateDynamicDeptAuthority(PermissionServiceImpl owner, Integer dataScope,
                                              List<RoleDO> operatorRoles, DeptDataPermissionRespDTO operatorPerm,
                                              Long operatorId, List<AdminUserDO> affectedUsers,
                                              boolean includeOperatorDept) {
        if (!hasSamePlatformDynamicScopeCapability(operatorRoles, dataScope)) {
            throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        Set<Long> deptIdsToVerify = new LinkedHashSet<>();
        if (includeOperatorDept) {
            AdminUserDO operator = DataPermissionUtils.executeIgnore(() -> owner.userService().getUser(operatorId));
            if (operator == null || operator.getDeptId() == null) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            deptIdsToVerify.add(operator.getDeptId());
        }
        for (AdminUserDO affectedUser : CollUtil.emptyIfNull(affectedUsers)) {
            if (affectedUser == null || affectedUser.getDeptId() == null) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            deptIdsToVerify.add(affectedUser.getDeptId());
        }
        boolean includeChildren = Objects.equals(dataScope, DataScopeEnum.DEPT_AND_CHILD.getScope());
        for (Long deptId : deptIdsToVerify) {
            if (!operatorPerm.getDeptIds().contains(deptId)) {
                throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            if (includeChildren) {
                Set<Long> requiredDeptIds = new HashSet<>(
                        CollUtil.emptyIfNull(owner.deptService().getChildDeptIdListFromCache(deptId)));
                requiredDeptIds.add(deptId);
                if (!operatorPerm.getDeptIds().containsAll(requiredDeptIds)) {
                    throw exception(ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED);
                }
            }
        }
    }
}
