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

    String SYSTEM_OAUTH2_TOKEN_TYPE = "在线令牌管理";
    String SYSTEM_OAUTH2_TOKEN_DELETE_SUB_TYPE = "强退会话";
    String SYSTEM_OAUTH2_TOKEN_DELETE_SUCCESS = "强退了编号为【#{#id}】的在线会话";
    String SYSTEM_OAUTH2_TOKEN_DELETE_FAIL = "强退编号为【#{#id}】的在线会话失败";
    String SYSTEM_OAUTH2_TOKEN_DELETE_LIST_SUB_TYPE = "批量强退会话";
    String SYSTEM_OAUTH2_TOKEN_DELETE_LIST_SUCCESS = "批量强退了在线会话";
    String SYSTEM_OAUTH2_TOKEN_DELETE_LIST_FAIL = "批量强退在线会话失败";

    String SYSTEM_MENU_TYPE = "菜单管理";
    String SYSTEM_MENU_CREATE_SUB_TYPE = "创建菜单";
    String SYSTEM_MENU_CREATE_SUCCESS = "创建了菜单【#{#createReqVO.name}】";
    String SYSTEM_MENU_CREATE_FAIL = "创建菜单失败";
    String SYSTEM_MENU_UPDATE_SUB_TYPE = "更新菜单";
    String SYSTEM_MENU_UPDATE_SUCCESS = "更新了菜单【#{#updateReqVO.name}】";
    String SYSTEM_MENU_UPDATE_FAIL = "更新编号为【#{#updateReqVO.id}】的菜单失败";
    String SYSTEM_MENU_DELETE_SUB_TYPE = "删除菜单";
    String SYSTEM_MENU_DELETE_SUCCESS = "删除了编号为【#{#id}】的菜单";
    String SYSTEM_MENU_DELETE_FAIL = "删除编号为【#{#id}】的菜单失败";
    String SYSTEM_MENU_DELETE_LIST_SUB_TYPE = "批量删除菜单";
    String SYSTEM_MENU_DELETE_LIST_SUCCESS = "批量删除了菜单";
    String SYSTEM_MENU_DELETE_LIST_FAIL = "批量删除菜单失败";

    String SYSTEM_DEPT_TYPE = "部门管理";
    String SYSTEM_DEPT_CREATE_SUB_TYPE = "创建部门";
    String SYSTEM_DEPT_CREATE_SUCCESS = "创建了部门【#{#createReqVO.name}】";
    String SYSTEM_DEPT_CREATE_FAIL = "创建部门失败";
    String SYSTEM_DEPT_UPDATE_SUB_TYPE = "更新部门";
    String SYSTEM_DEPT_UPDATE_SUCCESS = "更新了部门【#{#updateReqVO.name}】";
    String SYSTEM_DEPT_UPDATE_FAIL = "更新编号为【#{#updateReqVO.id}】的部门失败";
    String SYSTEM_DEPT_DELETE_SUB_TYPE = "删除部门";
    String SYSTEM_DEPT_DELETE_SUCCESS = "删除了编号为【#{#id}】的部门";
    String SYSTEM_DEPT_DELETE_FAIL = "删除编号为【#{#id}】的部门失败";
    String SYSTEM_DEPT_DELETE_LIST_SUB_TYPE = "批量删除部门";
    String SYSTEM_DEPT_DELETE_LIST_SUCCESS = "批量删除了部门";
    String SYSTEM_DEPT_DELETE_LIST_FAIL = "批量删除部门失败";

    String SYSTEM_DICT_TYPE_TYPE = "字典类型管理";
    String SYSTEM_DICT_TYPE_CREATE_SUB_TYPE = "创建字典类型";
    String SYSTEM_DICT_TYPE_CREATE_SUCCESS = "创建了字典类型【#{#createReqVO.type}】";
    String SYSTEM_DICT_TYPE_UPDATE_SUB_TYPE = "更新字典类型";
    String SYSTEM_DICT_TYPE_UPDATE_SUCCESS = "更新了字典类型【#{#updateReqVO.type}】";
    String SYSTEM_DICT_TYPE_DELETE_SUB_TYPE = "删除字典类型";
    String SYSTEM_DICT_TYPE_DELETE_SUCCESS = "删除了编号为【#{#id}】的字典类型";
    String SYSTEM_DICT_TYPE_DELETE_LIST_SUB_TYPE = "批量删除字典类型";
    String SYSTEM_DICT_TYPE_DELETE_LIST_SUCCESS = "批量删除了字典类型";

    String SYSTEM_DICT_DATA_TYPE = "字典数据管理";
    String SYSTEM_DICT_DATA_CREATE_SUB_TYPE = "创建字典数据";
    String SYSTEM_DICT_DATA_CREATE_SUCCESS = "创建了字典【#{#createReqVO.dictType}】数据项";
    String SYSTEM_DICT_DATA_UPDATE_SUB_TYPE = "更新字典数据";
    String SYSTEM_DICT_DATA_UPDATE_SUCCESS = "更新了编号为【#{#updateReqVO.id}】的字典数据";
    String SYSTEM_DICT_DATA_DELETE_SUB_TYPE = "删除字典数据";
    String SYSTEM_DICT_DATA_DELETE_SUCCESS = "删除了编号为【#{#id}】的字典数据";
    String SYSTEM_DICT_DATA_DELETE_LIST_SUB_TYPE = "批量删除字典数据";
    String SYSTEM_DICT_DATA_DELETE_LIST_SUCCESS = "批量删除了字典数据";

    String INFRA_FILE_TYPE = "文件管理";
    String INFRA_FILE_DELETE_SUB_TYPE = "删除文件";
    String INFRA_FILE_DELETE_SUCCESS = "删除了编号为【#{#id}】的文件";
    String INFRA_FILE_DELETE_FAIL = "删除编号为【#{#id}】的文件失败";
    String INFRA_FILE_DELETE_LIST_SUB_TYPE = "批量删除文件";
    String INFRA_FILE_DELETE_LIST_SUCCESS = "批量删除了文件";
    String INFRA_FILE_DELETE_LIST_FAIL = "批量删除文件失败";

}
