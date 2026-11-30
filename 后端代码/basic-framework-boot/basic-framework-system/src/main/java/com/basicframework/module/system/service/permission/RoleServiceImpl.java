package com.basicframework.module.system.service.permission;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.extra.spring.SpringUtil;
import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.common.util.collection.CollectionUtils;
import com.basicframework.framework.common.util.object.BeanUtils;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import com.basicframework.module.system.controller.admin.permission.vo.role.RolePageReqVO;
import com.basicframework.module.system.controller.admin.permission.vo.role.RoleSaveReqVO;
import com.basicframework.module.system.dal.dataobject.permission.RoleDO;
import com.basicframework.module.system.dal.mysql.permission.RoleMapper;
import com.basicframework.module.system.dal.mysql.permission.UserRoleMapper;
import com.basicframework.module.system.dal.redis.RedisKeyConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.permission.DataScopeEnum;
import com.basicframework.module.system.enums.permission.RoleCodeEnum;
import com.basicframework.module.system.enums.permission.RoleTypeEnum;
import com.basicframework.module.system.service.user.AdminUserService;
import com.basicframework.framework.operatelog.core.annotation.OperateLog;
import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.*;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.framework.common.util.collection.CollectionUtils.convertMap;
import static com.basicframework.module.system.enums.ErrorCodeConstants.*;
import static com.basicframework.module.system.enums.LogRecordConstants.*;

/**
 * 角色 Service 实现类
 *
 * @author shady
 */
@Service
@Slf4j
public class RoleServiceImpl implements RoleService {

    @Resource
    private ObjectProvider<PermissionService> permissionServiceProvider;

    @Resource
    private ObjectProvider<AdminUserService> adminUserServiceProvider;

    @Resource
    private RoleMapper roleMapper;

    @Resource
    private UserRoleMapper userRoleMapper;

    /**
     * 创建角色。
     *
     * @param createReqVO createReqVO 参数
     * @param type 目标类型
     * @return 操作结果
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperateLog(type = SYSTEM_ROLE_TYPE, subType = SYSTEM_ROLE_CREATE_SUB_TYPE, bizId = "#result",
            action = SYSTEM_ROLE_CREATE_SUCCESS)
    public Long createRole(RoleSaveReqVO createReqVO, Integer type) {
        // 0. 校验操作者平台边界（服务层 fail-closed）
        String targetRoleType = AdminPlatformTypeEnum.defaultType(createReqVO.getRoleType());
        validateOperatorRolePlatform(targetRoleType);

        // 1. 规范化首尾空白并校验角色唯一性（防止 " super_admin" 等前导空格绕过校验）
        String normalizedName = cn.hutool.core.util.StrUtil.trim(createReqVO.getName());
        String normalizedCode = cn.hutool.core.util.StrUtil.trim(createReqVO.getCode());
        validateRoleDuplicate(normalizedName, normalizedCode, null);

        // 2. 插入到数据库
        RoleDO role = BeanUtils.toBean(createReqVO, RoleDO.class);
        role.setId(null);
        role.setName(normalizedName);
        role.setCode(normalizedCode);
        // 角色平台类型是授权隔离边界，缺省按历史业务平台处理。
        role.setRoleType(targetRoleType);
        role.setType(ObjectUtil.defaultIfNull(type, RoleTypeEnum.CUSTOM.getType()));
        role.setStatus(ObjUtil.defaultIfNull(createReqVO.getStatus(), CommonStatusEnum.ENABLE.getStatus()));
        // 默认最小权限原则，新建角色仅可查看本人数据，需更大范围时由管理员显式授权。
        role.setDataScope(DataScopeEnum.SELF.getScope());
        roleMapper.insert(role);
        return role.getId();
    }

    /**
     * 更新角色。
     *
     * @param updateReqVO updateReqVO 参数
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = RedisKeyConstants.ROLE, key = "#updateReqVO.id")
    @OperateLog(type = SYSTEM_ROLE_TYPE, subType = SYSTEM_ROLE_UPDATE_SUB_TYPE, bizId = "#updateReqVO.id",
            action = SYSTEM_ROLE_UPDATE_SUCCESS)
    public void updateRole(RoleSaveReqVO updateReqVO) {
        // 1.1 校验是否可以更新
        RoleDO role = validateRoleForUpdate(updateReqVO.getId());
        // 1.2 规范化首尾空白并校验角色的唯一字段是否重复
        String normalizedName = cn.hutool.core.util.StrUtil.trim(updateReqVO.getName());
        String normalizedCode = cn.hutool.core.util.StrUtil.trim(updateReqVO.getCode());
        validateRoleDuplicate(normalizedName, normalizedCode, updateReqVO.getId());

        // 1.3 校验是否被用户引用，不允许禁用
        if (CommonStatusEnum.isEnable(role.getStatus())
                && CommonStatusEnum.isDisable(updateReqVO.getStatus())) {
            validateRoleNotReferenced(role);
        }

        // 2. 更新到数据库（禁止跨平台篡改角色平台类型）
        RoleDO updateObj = BeanUtils.toBean(updateReqVO, RoleDO.class);
        updateObj.setName(normalizedName);
        updateObj.setCode(normalizedCode);
        updateObj.setRoleType(role.getRoleType());
        roleMapper.updateById(updateObj);
    }

    /**
     * 更新角色数据Scope。
     *
     * @param id 主键编号
     * @param dataScope dataScope 参数
     * @param dataScopeDeptIds dataScopeDeptIds 编号集合
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = RedisKeyConstants.ROLE, key = "#id")
    public void updateRoleDataScope(Long id, Integer dataScope, Set<Long> dataScopeDeptIds) {
        // 校验是否可以更新
        validateRoleForUpdate(id);

        // 更新数据范围；非自定义部门范围时强制清空旧部门集合，防止残留失效部门编号。
        RoleDO updateObject = new RoleDO();
        updateObject.setId(id);
        updateObject.setDataScope(dataScope);
        updateObject.setDataScopeDeptIds(DataScopeEnum.DEPT_CUSTOM.getScope().equals(dataScope)
                ? dataScopeDeptIds : Collections.emptySet());
        roleMapper.updateById(updateObject);
    }

    /**
     * 删除角色。
     *
     * @param id 主键编号
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = RedisKeyConstants.ROLE, key = "#id")
    @OperateLog(type = SYSTEM_ROLE_TYPE, subType = SYSTEM_ROLE_DELETE_SUB_TYPE, bizId = "#id",
            action = SYSTEM_ROLE_DELETE_SUCCESS)
    public void deleteRole(Long id) {
        // 1. 校验是否可以删除及是否存在用户关联
        RoleDO role = validateRoleForUpdate(id);
        validateRoleNotReferenced(role);

        // 2.1 标记删除
        roleMapper.deleteById(id);
        // 2.2 删除相关数据
        getPermissionService().processRoleDeleted(id);
    }

    /**
     * 批量删除角色。
     *
     * @param ids 角色编号集合
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = RedisKeyConstants.ROLE, allEntries = true)
    @OperateLog(type = SYSTEM_ROLE_TYPE, subType = SYSTEM_ROLE_DELETE_LIST_SUB_TYPE,
            action = SYSTEM_ROLE_DELETE_LIST_SUCCESS, recordFailure = true,
            failAction = SYSTEM_ROLE_DELETE_LIST_FAIL, batchIds = "#ids")
    public void deleteRoleList(List<Long> ids) {
        // 1. 校验全部角色可删除且均未被用户引用
        List<RoleDO> roles = ids.stream()
                .map(this::validateRoleForUpdate)
                .toList();
        roles.forEach(this::validateRoleNotReferenced);

        // 2.1 标记删除
        roleMapper.deleteByIds(ids);
        // 2.2 删除相关数据
        ids.forEach(id -> getPermissionService().processRoleDeleted(id));
    }

    /**
     * 校验角色是否仍被用户绑定；存在关联用户时拒绝停用或删除，防止隐式失效授权。
     *
     * @param role 目标角色对象
     */
    private void validateRoleNotReferenced(RoleDO role) {
        if (CollUtil.isNotEmpty(userRoleMapper.selectListByRoleIds(
                Collections.singletonList(role.getId())))) {
            throw exception(ROLE_IS_REFERENCED, role.getName());
        }
    }

    /**
     * 校验角色的唯一字段是否重复
     *
     * 1. 是否存在相同名字的角色
     * 2. 是否存在相同编码的角色
     *
     * @param name 角色名字
     * @param code 角色额编码
     * @param id 角色编号
     */
    @VisibleForTesting
    void validateRoleDuplicate(String name, String code, Long id) {
        // 0. 超级管理员，不允许创建
        if (RoleCodeEnum.isSuperAdmin(code)) {
            throw exception(ROLE_ADMIN_CODE_ERROR, code);
        }
        // 1. 该 name 名字被其它角色所使用
        RoleDO role = roleMapper.selectByName(name);
        if (role != null && !role.getId().equals(id)) {
            throw exception(ROLE_NAME_DUPLICATE, name);
        }
        // 2. 是否存在相同编码的角色
        if (!StringUtils.hasText(code)) {
            return;
        }
        // 该 code 编码被其它角色所使用
        role = roleMapper.selectByCode(code);
        if (role != null && !role.getId().equals(id)) {
            throw exception(ROLE_CODE_DUPLICATE, code);
        }
    }

    /**
     * 校验角色是否可以被更新
     *
     * @param id 角色编号
     */
    @VisibleForTesting
    RoleDO validateRoleForUpdate(Long id) {
        if (id == null) {
            throw exception(ROLE_NOT_EXISTS);
        }
        RoleDO role = roleMapper.selectById(id);
        if (role == null) {
            throw exception(ROLE_NOT_EXISTS);
        }
        // 服务层强制校验操作者平台边界，避免绕过 Controller 或缺失登录态时越权修改角色。
        validateOperatorRolePlatform(role.getRoleType());
        // 内置角色，不允许删除
        if (RoleTypeEnum.SYSTEM.getType().equals(role.getType())) {
            throw exception(ROLE_CAN_NOT_UPDATE_SYSTEM_TYPE_ROLE);
        }
        return role;
    }

    /**
     * 校验当前操作者具备目标角色所属平台的写权限；缺失登录上下文或平台不匹配时 fail-closed 拒绝。
     *
     * @param targetRoleType 目标角色所属平台类型
     */
    private void validateOperatorRolePlatform(String targetRoleType) {
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        AdminUserService userService = adminUserServiceProvider.getIfAvailable();
        if (userService == null) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        String operatorPlatform = userService.getLoginUserTypeOrDefault();
        if (!AdminPlatformTypeEnum.isSame(targetRoleType, operatorPlatform)) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
    }

    /**
     * 获取角色。
     *
     * @param id 主键编号
     * @return 查询或转换后的结果
     */
    @Override
    public RoleDO getRole(Long id) {
        return roleMapper.selectById(id);
    }

    /**
     * 获取角色FromCache。
     *
     * @param id 主键编号
     * @return 查询或转换后的结果
     */
    @Override
    @Cacheable(value = RedisKeyConstants.ROLE, key = "#id",
            unless = "#result == null")
    public RoleDO getRoleFromCache(Long id) {
        return roleMapper.selectById(id);
    }


    /**
     * 获取角色ListBy状态。
     *
     * @param statuses statuses 数据集合
     * @return 查询或转换后的结果
     */
    @Override
    public List<RoleDO> getRoleListByStatus(Collection<Integer> statuses) {
        return roleMapper.selectListByStatus(statuses);
    }

    /**
     * 获取角色List。
     *
     * @return 查询或转换后的结果
     */
    @Override
    public List<RoleDO> getRoleList() {
        return roleMapper.selectList();
    }

    /**
     * 获取角色ListBy角色类型。
     *
     * @param roleType roleType 参数
     * @return 查询或转换后的结果
     */
    @Override
    public List<RoleDO> getRoleListByRoleType(String roleType) {
        return roleMapper.selectListByRoleType(AdminPlatformTypeEnum.defaultType(roleType));
    }

    /**
     * 获取角色List。
     *
     * @param ids ids 编号集合
     * @return 查询或转换后的结果
     */
    @Override
    public List<RoleDO> getRoleList(Collection<Long> ids) {
        if (CollectionUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        return roleMapper.selectByIds(ids);
    }

    /**
     * 获取角色ListFromCache。
     *
     * @param ids ids 编号集合
     * @return 查询或转换后的结果
     */
    @Override
    public List<RoleDO> getRoleListFromCache(Collection<Long> ids) {
        if (CollectionUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        // 这里采用 for 循环从缓存中获取，主要考虑 Spring CacheManager 无法批量操作的问题
        RoleServiceImpl self = getSelf();
        return CollectionUtils.convertList(ids, self::getRoleFromCache);
    }

    /**
     * 获取角色分页数据。
     *
     * @param reqVO 请求参数
     * @return 查询或转换后的结果
     */
    @Override
    public PageResult<RoleDO> getRolePage(RolePageReqVO reqVO) {
        return roleMapper.selectPage(reqVO);
    }

    /**
     * 判断任一SuperAdmin 是否满足业务条件。
     *
     * @param ids ids 编号集合
     * @return 业务条件成立时返回 true，否则返回 false
     */
    @Override
    public boolean hasAnySuperAdmin(Collection<Long> ids) {
        if (CollectionUtil.isEmpty(ids)) {
            return false;
        }
        RoleServiceImpl self = getSelf();
        return ids.stream().anyMatch(id -> {
            RoleDO role = self.getRoleFromCache(id);
            return role != null && RoleCodeEnum.isSuperAdmin(role.getCode());
        });
    }

    /**
     * 校验角色List。
     *
     * @param ids ids 编号集合
     */
    @Override
    public void validateRoleList(Collection<Long> ids) {
        if (CollUtil.isEmpty(ids)) {
            return;
        }
        // 获得角色信息
        List<RoleDO> roles = roleMapper.selectByIds(ids);
        Map<Long, RoleDO> roleMap = convertMap(roles, RoleDO::getId);
        // 校验
        ids.forEach(id -> {
            RoleDO role = roleMap.get(id);
            if (role == null) {
                throw exception(ROLE_NOT_EXISTS);
            }
            if (!CommonStatusEnum.ENABLE.getStatus().equals(role.getStatus())) {
                throw exception(ROLE_IS_DISABLE, role.getName());
            }
        });
    }

    /**
     * 获取权限Service。
     */
    private PermissionService getPermissionService() {
        return permissionServiceProvider.getObject();
    }

    /**
     * 获得自身的代理对象，解决 AOP 生效问题
     *
     * @return 自己
     */
    private RoleServiceImpl getSelf() {
        return SpringUtil.getBean(getClass());
    }

}
