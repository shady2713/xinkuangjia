package com.basicframework.module.system.enums;

/**
 * System 操作审计日志常量（供原生 {@code @OperateLog} 使用）。
 *
 * @author shady
 */
public interface LogRecordConstants {

    String SYSTEM_USER_TYPE = "用户管理";
    String SYSTEM_USER_CREATE_SUB_TYPE = "创建用户";
    String SYSTEM_USER_CREATE_SUCCESS = "创建了用户【#{#createReqVO.username}】";
    String SYSTEM_USER_UPDATE_SUB_TYPE = "更新用户";
    String SYSTEM_USER_UPDATE_SUCCESS = "更新了用户【#{#updateReqVO.username}】";
    String SYSTEM_USER_DELETE_SUB_TYPE = "删除用户";
    String SYSTEM_USER_DELETE_SUCCESS = "删除了编号为【#{#id}】的用户";
    String SYSTEM_USER_UPDATE_PASSWORD_SUB_TYPE = "重置用户密码";
    String SYSTEM_USER_UPDATE_PASSWORD_SUCCESS = "重置了编号为【#{#id}】的用户密码";
    String SYSTEM_USER_UPDATE_STATUS_SUB_TYPE = "更新用户状态";
    String SYSTEM_USER_UPDATE_STATUS_SUCCESS = "将编号为【#{#id}】的用户状态更新为【#{#status}】";
    String SYSTEM_USER_UPDATE_STATUS_FAIL = "将编号为【#{#id}】的用户状态更新为【#{#status}】失败";
    String SYSTEM_USER_DELETE_LIST_SUB_TYPE = "批量删除用户";
    String SYSTEM_USER_DELETE_LIST_SUCCESS = "批量删除了用户";
    String SYSTEM_USER_DELETE_LIST_FAIL = "批量删除用户失败";
    String SYSTEM_USER_ASSIGN_ROLE_SUB_TYPE = "分配用户角色";
    String SYSTEM_USER_ASSIGN_ROLE_SUCCESS = "为编号为【#{#userId}】的用户分配了角色";
    String SYSTEM_USER_ASSIGN_ROLE_FAIL = "为编号为【#{#userId}】的用户分配角色失败";

    String SYSTEM_ROLE_TYPE = "角色管理";
    String SYSTEM_ROLE_CREATE_SUB_TYPE = "创建角色";
    String SYSTEM_ROLE_CREATE_SUCCESS = "创建了角色【#{#createReqVO.name}】";
    String SYSTEM_ROLE_UPDATE_SUB_TYPE = "更新角色";
    String SYSTEM_ROLE_UPDATE_SUCCESS = "更新了角色【#{#updateReqVO.name}】";
    String SYSTEM_ROLE_DELETE_SUB_TYPE = "删除角色";
    String SYSTEM_ROLE_DELETE_SUCCESS = "删除了编号为【#{#id}】的角色";
    String SYSTEM_ROLE_DELETE_LIST_SUB_TYPE = "批量删除角色";
    String SYSTEM_ROLE_DELETE_LIST_SUCCESS = "批量删除了角色";
    String SYSTEM_ROLE_DELETE_LIST_FAIL = "批量删除角色失败";
    String SYSTEM_ROLE_DATA_SCOPE_SUB_TYPE = "分配角色数据范围";
    String SYSTEM_ROLE_DATA_SCOPE_SUCCESS = "将编号为【#{#roleId}】的角色数据范围设置为【#{#dataScope}】";
    String SYSTEM_ROLE_DATA_SCOPE_FAIL = "将编号为【#{#roleId}】的角色数据范围设置为【#{#dataScope}】失败";
    String SYSTEM_ROLE_ASSIGN_MENU_SUB_TYPE = "分配角色菜单";
    String SYSTEM_ROLE_ASSIGN_MENU_SUCCESS = "为编号为【#{#roleId}】的角色分配了菜单权限";
    String SYSTEM_ROLE_ASSIGN_MENU_FAIL = "为编号为【#{#roleId}】的角色分配菜单权限失败";

}
