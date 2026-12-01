package com.basicframework.module.system.service.user;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.basicframework.framework.datapermission.core.util.DataPermissionUtils;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.permission.RoleCodeEnum;
import com.basicframework.module.system.service.permission.PermissionService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.framework.common.util.collection.CollectionUtils.convertMap;
import static com.basicframework.module.system.enums.ErrorCodeConstants.*;
import static java.util.Collections.singleton;

/**
 * 后台用户唯一性、双平台边界、超管保护与部门管辖权校验器（无状态）。
 *
 * @author shady
 */
final class AdminUserBoundaryValidator {

    AdminUserDO validateUserForCreateOrUpdate(AdminUserServiceImpl owner, Long id, String username,
                                              String mobile, String email, Long deptId, String userType) {
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        AdminUserDO user = validateUserExists(owner, id);
        String resolvedUserType = AdminPlatformTypeEnum.defaultType(
                user != null && StrUtil.isBlank(userType) ? user.getUserType() : userType);
        if (user != null) {
            validateUserPlatform(owner, user, resolvedUserType);
        }
        if (deptId == null) {
            validateOperatorCanAssignNullDept(owner, operatorId);
        } else {
            owner.deptService().validateDeptList(singleton(deptId));
        }
        DataPermissionUtils.executeIgnore(() -> {
            validateUsernameUnique(owner, id, username, resolvedUserType);
            validateMobileUnique(owner, id, mobile);
            validateEmailUnique(owner, id, email);
        });
        return user;
    }

    void validateOperatorCanAssignNullDept(AdminUserServiceImpl owner, Long operatorId) {
        PermissionService permissionService = owner.permissionServiceIfAvailable();
        if (permissionService == null) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        if (permissionService.hasAnyRoles(operatorId, RoleCodeEnum.SUPER_ADMIN.getCode())) {
            return;
        }
        var dataPerm = permissionService.getDeptDataPermission(operatorId);
        if (dataPerm == null || !Boolean.TRUE.equals(dataPerm.getAll())) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
    }

    AdminUserDO validateUserExists(AdminUserServiceImpl owner, Long id) {
        if (id == null) {
            return null;
        }
        AdminUserDO user = owner.userMapper().selectById(id);
        if (user == null) {
            throw exception(USER_NOT_EXISTS);
        }
        return user;
    }

    AdminUserDO validateUserForPlatform(AdminUserServiceImpl owner, Long id, String userType) {
        if (id == null) {
            throw exception(USER_NOT_EXISTS);
        }
        AdminUserDO user = validateUserExists(owner, id);
        validateUserPlatform(owner, user, userType);
        return user;
    }

    List<Long> validateUserListForPlatform(AdminUserServiceImpl owner, List<Long> ids, String userType) {
        if (CollUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        List<Long> distinctIds = new ArrayList<>(new LinkedHashSet<>(ids));
        List<AdminUserDO> users = owner.userMapper().selectByIds(distinctIds);
        Map<Long, AdminUserDO> userMap = convertMap(users, AdminUserDO::getId);
        for (Long id : distinctIds) {
            AdminUserDO user = userMap.get(id);
            if (user == null) {
                throw exception(USER_NOT_EXISTS);
            }
            validateUserPlatform(owner, user, userType);
        }
        return distinctIds;
    }

    void validateUserPlatform(AdminUserServiceImpl owner, AdminUserDO user, String userType) {
        if (!AdminPlatformTypeEnum.isSame(user.getUserType(), userType)) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        validateOperatorCanManageTarget(owner, user);
    }

    void validateOperatorCanManageTarget(AdminUserServiceImpl owner, AdminUserDO target) {
        if (target == null || target.getId() == null) {
            return;
        }
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        if (Objects.equals(operatorId, target.getId())) {
            return;
        }
        PermissionService permissionService = owner.permissionServiceIfAvailable();
        if (permissionService == null) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        boolean targetIsSuperAdmin = permissionService.hasAnyRoles(
                target.getId(), RoleCodeEnum.SUPER_ADMIN.getCode());
        if (targetIsSuperAdmin
                && !permissionService.hasAnyRoles(operatorId, RoleCodeEnum.SUPER_ADMIN.getCode())) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
    }

    void validateUsernameUnique(AdminUserServiceImpl owner, Long id, String username, String userType) {
        if (StrUtil.isBlank(username)) {
            return;
        }
        AdminUserDO user = owner.userMapper().selectByUsernameAndUserType(
                username, AdminPlatformTypeEnum.defaultType(userType));
        if (user == null) {
            return;
        }
        if (id == null || !user.getId().equals(id)) {
            throw exception(USER_USERNAME_EXISTS);
        }
    }

    void validateEmailUnique(AdminUserServiceImpl owner, Long id, String email) {
        if (StrUtil.isBlank(email)) {
            return;
        }
        AdminUserDO user = owner.userMapper().selectByEmail(email);
        if (user == null) {
            return;
        }
        if (id == null || !user.getId().equals(id)) {
            throw exception(USER_EMAIL_EXISTS);
        }
    }

    void validateMobileUnique(AdminUserServiceImpl owner, Long id, String mobile) {
        if (StrUtil.isBlank(mobile)) {
            return;
        }
        AdminUserDO user = owner.userMapper().selectByMobile(mobile);
        if (user == null) {
            return;
        }
        if (id == null || !user.getId().equals(id)) {
            throw exception(USER_MOBILE_EXISTS);
        }
    }

    AdminUserDO validateOldPassword(AdminUserServiceImpl owner, Long id, String oldPassword) {
        AdminUserDO user = owner.userMapper().selectById(id);
        if (user == null) {
            throw exception(USER_NOT_EXISTS);
        }
        if (!owner.isPasswordMatch(oldPassword, user.getPassword())
                && !owner.isPasswordMatchLegacy(oldPassword, user.getPassword())) {
            throw exception(USER_PASSWORD_FAILED);
        }
        return user;
    }
}
