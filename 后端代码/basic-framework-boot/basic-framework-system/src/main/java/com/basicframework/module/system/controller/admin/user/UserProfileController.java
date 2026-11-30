package com.basicframework.module.system.controller.admin.user;

import com.basicframework.framework.common.pojo.CommonResult;
import com.basicframework.framework.datapermission.core.annotation.DataPermission;
import com.basicframework.module.system.controller.admin.user.vo.profile.UserProfileRespVO;
import com.basicframework.module.system.controller.admin.user.vo.profile.UserProfileUpdatePasswordReqVO;
import com.basicframework.module.system.controller.admin.user.vo.profile.UserProfileUpdateReqVO;
import com.basicframework.module.system.convert.user.UserConvert;
import com.basicframework.module.system.dal.dataobject.dept.DeptDO;
import com.basicframework.module.system.dal.dataobject.permission.RoleDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.framework.security.sm2.Sm2PasswordTransportService;
import com.basicframework.module.system.service.dept.DeptService;
import com.basicframework.module.system.service.permission.PermissionService;
import com.basicframework.module.system.service.permission.RoleService;
import com.basicframework.module.system.service.user.AdminUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.framework.common.pojo.CommonResult.success;
import static com.basicframework.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static com.basicframework.module.system.enums.ErrorCodeConstants.USER_NOT_EXISTS;

/**
 * UserProfileController HTTP 接口，负责请求校验和响应组装。
 *
 * @author shady
 */
@Tag(name = "管理后台 - 用户个人中心")
@RestController
@RequestMapping("/system/user/profile")
@Validated
@Slf4j
public class UserProfileController {

    @Resource
    private AdminUserService userService;
    @Resource
    private DeptService deptService;
    @Resource
    private PermissionService permissionService;
    @Resource
    private RoleService roleService;
    @Resource
    private Sm2PasswordTransportService sm2PasswordTransportService;

    /**
     * 获取用户Profile。
     *
     * @return 查询结果
     */
    @GetMapping("/get")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "获得登录用户信息")
    @DataPermission(enable = false) // 关闭数据权限，避免只查看自己时，查询不到部门。
    public CommonResult<UserProfileRespVO> getUserProfile() {
        // 获得用户基本信息
        AdminUserDO user = userService.getUser(getLoginUserId());
        if (user == null) {
            throw exception(USER_NOT_EXISTS);
        }
        // 获得用户角色
        List<RoleDO> userRoles = roleService.getRoleListFromCache(permissionService.getUserRoleIdListByUserId(user.getId()));
        // 获得部门信息
        DeptDO dept = user.getDeptId() != null ? deptService.getDept(user.getDeptId()) : null;
        return success(UserConvert.INSTANCE.convert(user, userRoles, dept));
    }

    /**
     * 更新用户Profile。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param reqVO 请求参数
     * @return 操作结果
     */
    @PutMapping("/update")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "修改用户个人信息")
    public CommonResult<Boolean> updateUserProfile(@Valid @RequestBody UserProfileUpdateReqVO reqVO) {
        if (cn.hutool.core.util.StrUtil.isNotBlank(reqVO.getCurrentPassword())) {
            reqVO.setCurrentPassword(sm2PasswordTransportService.decryptPassword(reqVO.getCurrentPassword()));
        }
        userService.updateUserProfile(getLoginUserId(), reqVO);
        return success(true);
    }

    /**
     * 更新用户Profile密码。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param reqVO 请求参数
     * @return 操作结果
     */
    @PutMapping("/update-password")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "修改用户个人密码")
    public CommonResult<Boolean> updateUserProfilePassword(@Valid @RequestBody UserProfileUpdatePasswordReqVO reqVO) {
        reqVO.setOldPassword(sm2PasswordTransportService.decryptPassword(reqVO.getOldPassword()));
        reqVO.setNewPassword(sm2PasswordTransportService.decryptPassword(reqVO.getNewPassword()));
        userService.updateUserPassword(getLoginUserId(), reqVO);
        return success(true);
    }

}
