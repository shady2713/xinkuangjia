package com.basicframework.framework.common.biz.system.permission;

import com.basicframework.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;

/**
 * 权限 API 接口
 *
 * @author shady
 */
public interface PermissionCommonApi {

    /**
     * 判断是否有权限，任一一个即可
     *
     * @param userId 用户编号
     * @param permissions 权限
     * @return 是否
     */
    boolean hasAnyPermissions(Long userId, String... permissions);

    /**
     * 判断是否有角色，任一一个即可
     *
     * @param userId 用户编号
     * @param roles 角色数组
     * @return 是否
     */
    boolean hasAnyRoles(Long userId, String... roles);

    /**
     * 获得登录用户的部门数据权限
     *
     * @param userId 用户编号
     * @return 部门数据权限
     */
    DeptDataPermissionRespDTO getDeptDataPermission(Long userId);

    /**
     * 获取管理用户的所属平台类型（如 {@code super_admin} / {@code business_admin}）。
     *
     * @param userId 用户编号
     * @return 平台类型；用户不存在时返回 {@code null}
     */
    default String getAdminPlatformType(Long userId) {
        return null;
    }

    /**
     * 判断操作者是否有权访问或管理指定创建人（{@code creator} 字符串形式的用户编号）归属的资源。
     *
     * @param operatorId 操作者用户编号
     * @param creator 资源创建人标识
     * @return 满足同平台、部门数据权限及超管保护边界时返回 true
     */
    default boolean canManageCreatorResource(Long operatorId, String creator) {
        return false;
    }

}
