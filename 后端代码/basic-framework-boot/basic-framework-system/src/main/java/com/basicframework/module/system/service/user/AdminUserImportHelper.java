package com.basicframework.module.system.service.user;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.util.object.BeanUtils;
import com.basicframework.framework.common.util.validation.ValidationUtils;
import com.basicframework.framework.datapermission.core.util.DataPermissionUtils;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import com.basicframework.module.system.controller.admin.dept.vo.dept.DeptListReqVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserImportExcelVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserImportRespVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserSaveReqVO;
import com.basicframework.module.system.dal.dataobject.dept.DeptDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.mq.message.user.UserStatusChangedEvent;
import jakarta.validation.ConstraintViolationException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.module.system.enums.ErrorCodeConstants.*;

/**
 * 后台用户批量导入处理器（无状态），负责导入参数校验、部门名称消歧、单次密码哈希与存量账号更新下线事件发布。
 *
 * @author shady
 */
final class AdminUserImportHelper {

    UserImportRespVO importUserList(AdminUserServiceImpl owner, List<UserImportExcelVO> importUsers,
                                    boolean isUpdateSupport, String initPassword) {
        if (CollUtil.isEmpty(importUsers)) {
            throw exception(USER_IMPORT_LIST_IS_EMPTY);
        }
        if (StrUtil.isEmpty(initPassword)) {
            throw exception(USER_IMPORT_INIT_PASSWORD);
        }
        owner.validatePasswordPolicy(initPassword);
        Long operatorId = SecurityFrameworkUtils.getLoginUserId();
        if (operatorId == null) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        String encodedInitPassword = owner.encodePassword(initPassword);
        String importUserType = owner.getLoginUserTypeOrDefault();

        UserImportRespVO respVO = UserImportRespVO.builder().createUsernames(new ArrayList<>())
                .updateUsernames(new ArrayList<>()).failureUsernames(new LinkedHashMap<>()).build();
        AtomicInteger index = new AtomicInteger(1);
        Map<String, List<DeptDO>> importDeptsByName = new HashMap<>();
        importUsers.forEach(importUser -> processImportRow(
                owner, importUser, index.getAndIncrement(), initPassword, encodedInitPassword,
                importUserType, operatorId, isUpdateSupport, importDeptsByName, respVO));
        return respVO;
    }

    private void processImportRow(AdminUserServiceImpl owner, UserImportExcelVO importUser, int currentIndex,
                                  String initPassword, String encodedInitPassword, String importUserType,
                                  Long operatorId, boolean isUpdateSupport,
                                  Map<String, List<DeptDO>> importDeptsByName, UserImportRespVO respVO) {
        try {
            UserSaveReqVO validationRequest = BeanUtils.toBean(importUser, UserSaveReqVO.class);
            validationRequest.setPassword(initPassword);
            ValidationUtils.validate(validationRequest);
        } catch (ConstraintViolationException ex) {
            String key = StrUtil.blankToDefault(importUser.getUsername(), "第 " + currentIndex + " 行");
            respVO.getFailureUsernames().put(key, ex.getMessage());
            return;
        }
        Long deptId = resolveImportDeptId(owner, importUser, importDeptsByName, respVO);
        if (StrUtil.isNotBlank(importUser.getDeptName()) && deptId == null) {
            return;
        }

        AdminUserDO existUser = DataPermissionUtils.executeIgnore(
                () -> owner.userMapper().selectByUsernameAndUserType(importUser.getUsername(), importUserType));
        if (existUser != null && !isUpdateSupport) {
            respVO.getFailureUsernames().put(importUser.getUsername(), USER_USERNAME_EXISTS.getMsg());
            return;
        }
        if (existUser != null && Objects.equals(operatorId, existUser.getId())
                && CommonStatusEnum.isDisable(importUser.getStatus())) {
            respVO.getFailureUsernames().put(importUser.getUsername(), "不允许停用当前登录账号");
            return;
        }
        try {
            owner.validateUserForCreateOrUpdate(existUser != null ? existUser.getId() : null,
                    null, importUser.getMobile(), importUser.getEmail(),
                    deptId, importUserType);
        } catch (ServiceException ex) {
            respVO.getFailureUsernames().put(importUser.getUsername(), ex.getMessage());
            return;
        }

        if (existUser == null) {
            AdminUserDO newUser = BeanUtils.toBean(importUser, AdminUserDO.class);
            newUser.setUserType(importUserType);
            newUser.setDeptId(deptId);
            newUser.setPassword(encodedInitPassword);
            newUser.setPasswordChangeRequired(true);
            owner.userMapper().insert(newUser);
            respVO.getCreateUsernames().add(importUser.getUsername());
            return;
        }
        AdminUserDO updateUser = BeanUtils.toBean(importUser, AdminUserDO.class);
        updateUser.setId(existUser.getId());
        updateUser.setDeptId(deptId);
        owner.userMapper().updateById(updateUser);
        if (importUser.getStatus() != null && !Objects.equals(existUser.getStatus(), importUser.getStatus())) {
            owner.applicationContext().publishEvent(
                    new UserStatusChangedEvent(existUser.getId(), UserTypeEnum.ADMIN.getValue(), importUser.getStatus()));
        }
        respVO.getUpdateUsernames().add(importUser.getUsername());
    }

    private Long resolveImportDeptId(AdminUserServiceImpl owner, UserImportExcelVO importUser,
                                     Map<String, List<DeptDO>> importDeptsByName, UserImportRespVO respVO) {
        if (StrUtil.isBlank(importUser.getDeptName())) {
            return null;
        }
        List<DeptDO> depts = importDeptsByName.computeIfAbsent(
                importUser.getDeptName(), name -> findImportDeptsByName(owner, name));
        if (depts.isEmpty()) {
            respVO.getFailureUsernames().put(importUser.getUsername(), "部门名称不存在");
            return null;
        }
        if (depts.size() > 1) {
            respVO.getFailureUsernames().put(importUser.getUsername(), "部门名称存在多个匹配，无法确定所属部门");
            return null;
        }
        return depts.get(0).getId();
    }

    private List<DeptDO> findImportDeptsByName(AdminUserServiceImpl owner, String deptName) {
        DeptListReqVO query = new DeptListReqVO();
        query.setName(deptName);
        return owner.deptService().getDeptList(query).stream()
                .filter(dept -> Objects.equals(dept.getName(), deptName))
                .toList();
    }
}
