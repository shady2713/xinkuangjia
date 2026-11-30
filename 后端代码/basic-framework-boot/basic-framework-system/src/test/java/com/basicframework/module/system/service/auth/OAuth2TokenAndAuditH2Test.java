package com.basicframework.module.system.service.auth;

import com.anji.captcha.service.CaptchaService;
import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.basicframework.framework.common.biz.system.permission.PermissionCommonApi;
import com.basicframework.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.common.util.json.JsonUtils;
import com.basicframework.framework.datapermission.core.aop.DataPermissionAnnotationAdvisor;
import com.basicframework.framework.datapermission.core.aop.DataPermissionContextHolder;
import com.basicframework.framework.datapermission.core.db.DataPermissionRuleHandler;
import com.basicframework.framework.datapermission.core.rule.DataPermissionRuleFactoryImpl;
import com.basicframework.framework.datapermission.core.rule.dept.DeptDataPermissionRule;
import com.basicframework.framework.mybatis.core.handler.DefaultDBFieldHandler;
import com.basicframework.framework.mybatis.core.util.MyBatisUtils;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.framework.security.core.util.SecurityFrameworkUtils;
import com.basicframework.module.infra.controller.admin.file.vo.file.FilePageReqVO;
import com.basicframework.module.infra.dal.dataobject.file.FileDO;
import com.basicframework.module.infra.dal.mysql.file.FileMapper;
import com.basicframework.module.system.service.sms.SmsCodeService;
import com.basicframework.module.system.controller.admin.auth.vo.AuthResetPasswordReqVO;
import com.basicframework.module.system.controller.admin.logger.vo.loginlog.LoginLogPageReqVO;
import com.basicframework.module.system.controller.admin.logger.vo.operatelog.OperateLogPageReqVO;
import com.basicframework.module.system.dal.dataobject.logger.OperateLogDO;
import com.basicframework.module.system.dal.mysql.logger.OperateLogMapper;
import com.basicframework.module.system.controller.admin.oauth2.vo.token.OAuth2AccessTokenPageReqVO;
import com.basicframework.module.system.dal.dataobject.logger.LoginLogDO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.dal.mysql.dept.DeptMapper;
import com.basicframework.module.system.dal.mysql.logger.LoginLogMapper;
import com.basicframework.module.system.dal.mysql.oauth2.OAuth2AccessTokenMapper;
import com.basicframework.module.system.dal.mysql.user.AdminUserMapper;
import com.basicframework.module.system.enums.ErrorCodeConstants;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.logger.LoginLogTypeEnum;
import com.basicframework.module.system.enums.logger.LoginResultEnum;
import com.basicframework.module.system.framework.datapermission.config.DataPermissionConfiguration;
import com.basicframework.module.system.framework.security.audit.SecurityAuditService;
import com.basicframework.module.system.framework.security.login.LoginFailureLockService;
import com.basicframework.module.system.framework.security.login.SmsLoginFailureLockService;
import com.basicframework.module.system.service.logger.LoginLogService;
import com.basicframework.module.system.service.logger.LoginLogServiceImpl;
import com.basicframework.module.system.service.oauth2.OAuth2TokenService;
import com.basicframework.module.system.service.permission.PermissionService;
import com.basicframework.module.system.service.user.AdminUserService;
import com.basicframework.module.system.service.user.AdminUserServiceImpl;
import jakarta.validation.Validator;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.h2.Driver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;
import org.springframework.web.context.request.RequestContextHolder;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * 基于 H2 MySQL 兼容模式的真实 SQL 与 Spring 事务边界集成测试。
 * 验证可选状态查询、令牌分页平台与部门数据权限 SQL 下推，以及重置密码失败审计的独立事务提交。
 *
 * @author shady
 */
@SpringJUnitConfig(OAuth2TokenAndAuditH2Test.TestConfig.class)
class OAuth2TokenAndAuditH2Test {

    @Autowired private DataSource dataSource;
    @Autowired private AdminUserMapper adminUserMapper;
    @Autowired private OAuth2AccessTokenMapper oauth2AccessTokenMapper;
    @Autowired private LoginLogMapper loginLogMapper;
    @Autowired private OperateLogMapper operateLogMapper;
    @Autowired private FileMapper fileMapper;
    @Autowired private LoginLogService loginLogService;
    @Autowired private AdminAuthService adminAuthService;
    @Autowired private PermissionCommonApi permissionCommonApi;
    @Autowired private PermissionService permissionService;
    @Autowired private AdminUserService adminUserService;
    @Autowired private SmsCodeService smsCodeService;
    @Autowired private SecurityAuditService securityAuditService;

    /** 每个用例前清空测试表与 Mock 状态。 */
    @BeforeEach
    void setUp() throws Exception {
        clearContexts();
        reset(permissionCommonApi, permissionService, adminUserService, smsCodeService);
        try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
            for (String table : List.of("system_login_log", "system_operate_log", "infra_file",
                    "system_oauth2_access_token", "system_users", "system_dept")) {
                stmt.execute("DELETE FROM " + table);
            }
        }
    }

    /** 每个用例后清理安全、数据权限和请求上下文。 */
    @AfterEach
    void clearContexts() {
        SecurityContextHolder.clearContext();
        DataPermissionContextHolder.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    /** 验证 status 为 null 时查询全部启用/停用状态且保留历史空平台类型兼容语义。 */
    @Test
    void selectListByStatusAndUserTypeShouldSupportNullStatus() {
        insertUser("biz_on", "13800000001", 10L, CommonStatusEnum.ENABLE.getStatus(), "business_admin");
        insertUser("biz_off", "13800000002", 10L, CommonStatusEnum.DISABLE.getStatus(), "business_admin");
        insertUser("legacy_null", "13800000003", 10L, CommonStatusEnum.DISABLE.getStatus(), null);
        insertUser("legacy_empty", "13800000004", 10L, CommonStatusEnum.ENABLE.getStatus(), "");
        insertUser("super_on", "13800000005", 10L, CommonStatusEnum.ENABLE.getStatus(), "super_admin");
        List<AdminUserDO> users = adminUserMapper.selectListByStatusAndUserType(
                null, AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
        assertThat(users).extracting(AdminUserDO::getUsername)
                .containsExactlyInAnyOrder("biz_on", "biz_off", "legacy_null", "legacy_empty");
    }

    /** 验证令牌分页在数据库端按平台类型和 {@code system_users} 部门数据权限联合过滤。 */
    @Test
    void selectPageByPlatformShouldFilterPlatformAndDeptInSql() {
        AdminUserDO d10 = insertUser("u10", "13800000010", 10L, 0, "business_admin");
        AdminUserDO d20 = insertUser("u20", "13800000020", 20L, 0, "business_admin");
        AdminUserDO sup = insertUser("usup", "13800000030", 10L, 0, "super_admin");
        insertToken(d10.getId(), UserTypeEnum.ADMIN.getValue(), "tok-d10", LocalDateTime.now().plusMinutes(30));
        insertToken(d10.getId(), UserTypeEnum.ADMIN.getValue(), "tok-exp", LocalDateTime.now().minusMinutes(5));
        insertToken(d10.getId(), UserTypeEnum.MEMBER.getValue(), "tok-mem", LocalDateTime.now().plusMinutes(30));
        insertToken(d20.getId(), UserTypeEnum.ADMIN.getValue(), "tok-d20", LocalDateTime.now().plusMinutes(30));
        insertToken(sup.getId(), UserTypeEnum.ADMIN.getValue(), "tok-sup", LocalDateTime.now().plusMinutes(30));

        OAuth2AccessTokenPageReqVO reqVO = new OAuth2AccessTokenPageReqVO();
        SecurityFrameworkUtils.setLoginUser(adminUser(9001L), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(9001L)).thenReturn(perm(true, Set.of()));
        PageResult<OAuth2AccessTokenDO> allPage = oauth2AccessTokenMapper.selectPageByPlatform(reqVO, "business_admin");
        assertThat(allPage.getList()).extracting(OAuth2AccessTokenDO::getAccessToken)
                .containsExactlyInAnyOrder("tok-d10", "tok-d20");

        SecurityFrameworkUtils.setLoginUser(adminUser(9002L), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(9002L)).thenReturn(perm(false, Set.of(10L)));
        PageResult<OAuth2AccessTokenDO> deptPage = oauth2AccessTokenMapper.selectPageByPlatform(reqVO, "business_admin");
        assertThat(deptPage.getTotal()).isEqualTo(1L);
        assertThat(deptPage.getList()).extracting(OAuth2AccessTokenDO::getAccessToken).containsExactly("tok-d10");
    }

    /** 验证密码重置外层事务回滚时，{@code REQUIRES_NEW} 失败审计仍独立提交到数据库。 */
    @Test
    void resetPasswordFailureShouldRollbackOuterTxWhileCommittingAuditLog() {
        doThrow(exception(ErrorCodeConstants.SMS_CODE_NOT_FOUND)).when(smsCodeService).useSmsCode(any());
        assertThatThrownBy(() -> adminAuthService.resetPassword(new AuthResetPasswordReqVO("enc", "13900001111", "0")))
                .isInstanceOf(ServiceException.class);
        List<LoginLogDO> firstLogs = loginLogMapper.selectList();
        assertThat(firstLogs).hasSize(1);
        assertThat(firstLogs.get(0).getLogType()).isEqualTo(LoginLogTypeEnum.PASSWORD_RESET.getType());
        assertThat(firstLogs.get(0).getResult()).isEqualTo(LoginResultEnum.SMS_CODE_ERROR.getResult());
        assertThat(firstLogs.get(0).getUserId()).isZero();
        assertThat(firstLogs.get(0).getUserIp()).isEmpty();

        AdminUserDO sup = insertUser("super_reset", "13900002222", 10L, 0, "super_admin");
        when(adminUserService.getUserByMobile("13900002222")).thenAnswer(i -> adminUserMapper.selectByMobile("13900002222"));
        doAnswer(inv -> {
            AdminUserDO patch = new AdminUserDO();
            patch.setId(sup.getId());
            patch.setRemark("dirty-before-rollback");
            adminUserMapper.updateById(patch);
            return null;
        }).when(smsCodeService).useSmsCode(any());
        assertThatThrownBy(() -> adminAuthService.resetPassword(new AuthResetPasswordReqVO("enc", "13900002222", "1")))
                .isInstanceOf(ServiceException.class);
        assertThat(adminUserMapper.selectById(sup.getId()).getRemark()).isEqualTo("init");
        assertThat(loginLogMapper.selectList()).hasSize(2).anySatisfy(row -> {
            assertThat(row.getUserId()).isEqualTo(sup.getId());
            assertThat(row.getResult()).isEqualTo(LoginResultEnum.BAD_CREDENTIALS.getResult());
        });
    }

    /** 验证受保护的账号管理操作在 H2 真实 SQL 数据权限过滤下拒绝跨部门修改并放行同部门操作。 */
    @Test
    @SuppressWarnings("unchecked")
    void adminUserProtectedOperationsShouldEnforceRealDeptDataScope() {
        AdminUserDO dept10User = insertUser("scope_d10", "13900003331", 10L, 0, "business_admin");
        AdminUserDO dept20User = insertUser("scope_d20", "13900003332", 20L, 0, "business_admin");
        AdminUserServiceImpl realUserService = new AdminUserServiceImpl();
        ObjectProvider<PermissionService> permProvider = mock(ObjectProvider.class);
        when(permProvider.getIfAvailable()).thenReturn(mock(PermissionService.class));
        ReflectionTestUtils.setField(realUserService, "userMapper", adminUserMapper);
        ReflectionTestUtils.setField(realUserService, "permissionServiceProvider", permProvider);
        ReflectionTestUtils.setField(realUserService, "applicationContext", mock(ApplicationContext.class));
        ReflectionTestUtils.setField(realUserService, "passwordEncoder", new BCryptPasswordEncoder(4));
        ReflectionTestUtils.setField(realUserService, "securityAuditService", securityAuditService);

        SecurityFrameworkUtils.setLoginUser(adminUser(9010L), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(9010L)).thenReturn(perm(false, Set.of(10L)));
        assertThatThrownBy(() -> realUserService.updateUserStatus(dept20User.getId(), 1, "business_admin"))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.USER_NOT_EXISTS.getCode()));
        assertThatThrownBy(() -> realUserService.updateUserPassword(dept20User.getId(), "New#Pass1", "business_admin"))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.USER_NOT_EXISTS.getCode()));
        assertThatThrownBy(() -> realUserService.deleteUser(dept20User.getId(), "business_admin"))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodeConstants.USER_NOT_EXISTS.getCode()));

        realUserService.updateUserStatus(dept10User.getId(), 1, "business_admin");
        SecurityFrameworkUtils.setLoginUser(adminUser(9011L), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(9011L)).thenReturn(perm(true, Set.of()));
        assertThat(adminUserMapper.selectById(dept20User.getId()).getStatus()).isEqualTo(0);
        assertThat(adminUserMapper.selectById(dept10User.getId()).getStatus()).isEqualTo(1);
    }

    /** 验证登录日志分页在 H2 真实 SQL 下按平台与部门数据权限隔离，且未归属日志（user_id=0）仅对 super_admin+ALL 可见。 */
    @Test
    void loginLogPageEnforcesPlatformAndUnattributedIsolation() {
        AdminUserDO bizD10 = insertUser("biz_d10", "13900004401", 10L, 0, "business_admin");
        AdminUserDO bizD20 = insertUser("biz_d20", "13900004402", 20L, 0, "business_admin");
        AdminUserDO superOp = insertUser("sup_op", "13900004403", 10L, 0, "super_admin");
        insertLoginLog(bizD10.getId(), "biz_d10");
        insertLoginLog(bizD20.getId(), "biz_d20");
        insertLoginLog(superOp.getId(), "sup_op");
        insertLoginLog(0L, "unknown-probe");

        var pageReq = new com.basicframework.module.system.controller.admin.logger.vo.loginlog.LoginLogPageReqVO();

        // 1. 业务管理员（ALL 权限）只能看到 business_admin 平台日志，不可见 super_admin 及 user_id=0 未归属日志
        SecurityFrameworkUtils.setLoginUser(adminUser(bizD10.getId()), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(bizD10.getId())).thenReturn(perm(true, Set.of()));
        when(permissionService.getDeptDataPermission(bizD10.getId())).thenReturn(perm(true, Set.of()));
        PageResult<LoginLogDO> bizAll = loginLogService.getLoginLogPage(pageReq);
        assertThat(bizAll.getList()).extracting(LoginLogDO::getUsername)
                .containsExactlyInAnyOrder("biz_d10", "biz_d20");

        // 2. 业务管理员（仅 dept 10 权限）只能看到 dept 10 业务日志（使用新的 LoginUser 模拟新请求避免复用上一次请求级数据权限缓存）
        SecurityFrameworkUtils.setLoginUser(adminUser(bizD10.getId()), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(bizD10.getId())).thenReturn(perm(false, Set.of(10L)));
        when(permissionService.getDeptDataPermission(bizD10.getId())).thenReturn(perm(false, Set.of(10L)));
        PageResult<LoginLogDO> bizDept10 = loginLogService.getLoginLogPage(pageReq);
        assertThat(bizDept10.getList()).extracting(LoginLogDO::getUsername)
                .containsExactly("biz_d10");

        // 3. 超级管理员平台（ALL 权限）可见 super_admin 平台日志与 user_id=0 未归属日志，不可见 business_admin 日志
        SecurityFrameworkUtils.setLoginUser(adminUser(superOp.getId()), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(superOp.getId())).thenReturn(perm(true, Set.of()));
        when(permissionService.getDeptDataPermission(superOp.getId())).thenReturn(perm(true, Set.of()));
        PageResult<LoginLogDO> superAll = loginLogService.getLoginLogPage(pageReq);
        assertThat(superAll.getList()).extracting(LoginLogDO::getUsername)
                .containsExactlyInAnyOrder("sup_op", "unknown-probe");
    }

    /**
     * 验证登录/操作日志的列表、详情与看板聚合在归属用户软删前后可见性一致：
     * 保留的 system_users 行仍参与平台与部门数据权限判定；日志自身软删、跨平台、越权部门、空范围与未归属规则不变。
     */
    @Test
    void historicalLogsKeepScopedVisibilityAfterOwnerSoftDelete() throws Exception {
        AdminUserDO bizD10 = insertUser("hist_b10", "13900005501", 10L, 0, "business_admin");
        AdminUserDO bizD20 = insertUser("hist_b20", "13900005502", 20L, 0, "business_admin");
        AdminUserDO sup = insertUser("hist_sup", "13900005503", 10L, 0, "super_admin");
        Long b10Login = insertLoginLog(bizD10.getId(), "L-b10");
        insertLoginLog(bizD20.getId(), "L-b20");
        Long supLogin = insertLoginLog(sup.getId(), "L-sup");
        insertLoginLog(0L, "L-none");
        markRowDeleted("system_login_log", insertLoginLog(bizD10.getId(), "L-b10-removed"));
        Long b10Op = insertOperateLog(bizD10.getId(), "O-b10");
        insertOperateLog(bizD20.getId(), "O-b20");
        insertOperateLog(sup.getId(), "O-sup");
        insertOperateLog(0L, "O-none");
        markRowDeleted("system_operate_log", insertOperateLog(bizD10.getId(), "O-b10-removed"));
        LocalDateTime since = LocalDateTime.now().minusDays(1);

        for (boolean ownersSoftDeleted : new boolean[]{false, true}) {
            if (ownersSoftDeleted) {
                softDeleteUser(bizD10.getId());
                softDeleteUser(sup.getId());
            }
            // 业务平台全范围：本平台日志（含已软删归属人），排除超管平台、未归属与自身已软删日志
            asOperator(9101L, perm(true, Set.of()));
            assertThat(loginNames("business_admin", false)).containsExactlyInAnyOrder("L-b10", "L-b20");
            assertThat(operateTypes("business_admin", false)).containsExactlyInAnyOrder("O-b10", "O-b20");
            assertThat(loginLogMapper.selectRecentByPlatform("business_admin", true, since, 10))
                    .extracting(LoginLogDO::getUsername).containsExactlyInAnyOrder("L-b10", "L-b20");
            assertThat(operateLogMapper.selectRecentByPlatform("business_admin", true, since, 10))
                    .extracting(OperateLogDO::getType).containsExactlyInAnyOrder("O-b10", "O-b20");
            assertThat(loginTotal("business_admin", since)).isEqualTo(2L);
            assertThat(operateTotal("business_admin", since)).isEqualTo(2L);

            // 业务平台仅部门 10：已软删归属人仍在范围内可见；跨平台详情不可见
            asOperator(9102L, perm(false, Set.of(10L)));
            assertThat(loginNames("business_admin", false)).containsExactly("L-b10");
            assertThat(loginLogMapper.selectByIdByPlatform(b10Login, "business_admin", false)).isNotNull();
            assertThat(operateLogMapper.selectByIdByPlatform(b10Op, "business_admin", false)).isNotNull();
            assertThat(loginLogMapper.selectByIdByPlatform(supLogin, "business_admin", false)).isNull();

            // 业务平台仅部门 20：部门 10 的（已软删）归属人日志越权不可见
            asOperator(9103L, perm(false, Set.of(20L)));
            assertThat(loginNames("business_admin", false)).containsExactly("L-b20");
            assertThat(operateTypes("business_admin", false)).containsExactly("O-b20");
            assertThat(loginLogMapper.selectByIdByPlatform(b10Login, "business_admin", false)).isNull();
            assertThat(operateLogMapper.selectByIdByPlatform(b10Op, "business_admin", false)).isNull();
            assertThat(loginTotal("business_admin", since)).isEqualTo(1L);

            // 空数据范围：一律不可见
            asOperator(9104L, perm(false, Set.of()));
            assertThat(loginNames("business_admin", false)).isEmpty();
            assertThat(operateTypes("business_admin", false)).isEmpty();

            // 超管平台全范围：本平台（含已软删归属人）+ 未归属；不含未归属开关时仅本平台；不可跨平台读取业务日志详情
            asOperator(9105L, perm(true, Set.of()));
            assertThat(loginNames("super_admin", true)).containsExactlyInAnyOrder("L-sup", "L-none");
            assertThat(operateTypes("super_admin", true)).containsExactlyInAnyOrder("O-sup", "O-none");
            assertThat(loginNames("super_admin", false)).containsExactly("L-sup");
            assertThat(loginLogMapper.selectByIdByPlatform(b10Login, "super_admin", true)).isNull();
            assertThat(loginTotal("super_admin", since)).isEqualTo(1L);
        }
    }

    /**
     * 验证文件元数据列表在上传人软删前后可见性一致：保留的 system_users 行仍参与平台与部门数据权限判定，
     * 文件自身软删、越权部门、空范围与无创建人（仅全范围超管可见）规则不变。
     */
    @Test
    void historicalFileListKeepsScopedVisibilityAfterUploaderSoftDelete() throws Exception {
        // FileMapper 以 CAST(u.id AS CHAR) 关联 creator；H2 可能将无长度 CHAR 视为 CHAR(1)，故固定单位数用户 ID 以排除方言差异
        jdbcUpdate("ALTER TABLE system_users ALTER COLUMN id RESTART WITH 1");
        AdminUserDO bizD10 = insertUser("file_b10", "13900006601", 10L, 0, "business_admin");
        AdminUserDO bizD20 = insertUser("file_b20", "13900006602", 20L, 0, "business_admin");
        AdminUserDO sup = insertUser("file_sup", "13900006603", 10L, 0, "super_admin");
        insertFile(String.valueOf(bizD10.getId()), "f/b10");
        insertFile(String.valueOf(bizD20.getId()), "f/b20");
        insertFile(String.valueOf(sup.getId()), "f/sup");
        insertFile("", "f/none-empty");
        insertFile(null, "f/none-null");
        markRowDeleted("infra_file", insertFile(String.valueOf(bizD10.getId()), "f/b10-removed"));

        for (boolean ownersSoftDeleted : new boolean[]{false, true}) {
            if (ownersSoftDeleted) {
                softDeleteUser(bizD10.getId());
                softDeleteUser(sup.getId());
            }
            asOperator(9201L, perm(true, Set.of()));
            assertThat(filePaths("business_admin", false)).containsExactlyInAnyOrder("f/b10", "f/b20");
            asOperator(9202L, perm(false, Set.of(20L)));
            assertThat(filePaths("business_admin", false)).containsExactly("f/b20");
            asOperator(9203L, perm(false, Set.of()));
            assertThat(filePaths("business_admin", false)).isEmpty();
            asOperator(9204L, perm(true, Set.of()));
            assertThat(filePaths("super_admin", true)).containsExactlyInAnyOrder("f/sup", "f/none-empty", "f/none-null");
            assertThat(filePaths("super_admin", false)).containsExactly("f/sup");
        }
    }

    /** 以全新登录身份（避免复用请求级数据权限缓存）切换操作者部门数据范围。 */
    private void asOperator(Long operatorId, DeptDataPermissionRespDTO scope) {
        SecurityFrameworkUtils.setLoginUser(adminUser(operatorId), new MockHttpServletRequest());
        when(permissionCommonApi.getDeptDataPermission(operatorId)).thenReturn(scope);
    }

    private List<String> loginNames(String platform, boolean includeUnattributed) {
        return loginLogMapper.selectPageByPlatform(new LoginLogPageReqVO(), platform, includeUnattributed)
                .getList().stream().map(LoginLogDO::getUsername).toList();
    }

    private List<String> operateTypes(String platform, boolean includeUnattributed) {
        return operateLogMapper.selectPageByPlatform(new OperateLogPageReqVO(), platform, includeUnattributed)
                .getList().stream().map(OperateLogDO::getType).toList();
    }

    private List<String> filePaths(String platform, boolean includeUnattributed) {
        return fileMapper.selectPageByPlatform(new FilePageReqVO(), platform, includeUnattributed)
                .getList().stream().map(FileDO::getPath).toList();
    }

    private long loginTotal(String platform, LocalDateTime since) {
        return loginLogMapper.selectDailyStatsByPlatform(platform, "business_admin".equals(platform), since,
                        LoginResultEnum.SUCCESS.getResult())
                .stream().mapToLong(LoginLogMapper.DailyLoginStat::getTotalCount).sum();
    }

    private long operateTotal(String platform, LocalDateTime since) {
        return operateLogMapper.selectDailyStatsByPlatform(platform, "business_admin".equals(platform), since)
                .stream().mapToLong(OperateLogMapper.DailyOperateStat::getTotalCount).sum();
    }

    /** 模拟用户软删：仅标记逻辑删除，保留用户行（与 deleted_tag 唯一性约定一致）。 */
    private void softDeleteUser(Long userId) throws Exception {
        jdbcUpdate("UPDATE system_users SET deleted = 1, deleted_tag = id WHERE id = ?", userId);
    }

    /** 将指定测试表中的记录本身标记为逻辑删除（表名仅来自测试常量）。 */
    private void markRowDeleted(String table, Long id) throws Exception {
        jdbcUpdate("UPDATE " + table + " SET deleted = 1 WHERE id = ?", id);
    }

    /** 插入合成操作日志，以 type 作为断言标识。 */
    private Long insertOperateLog(Long userId, String type) throws Exception {
        return jdbcInsert("INSERT INTO system_operate_log (user_id, user_type, type, sub_type, biz_id)"
                + " VALUES (?, ?, ?, 'junit', 0)", userId, UserTypeEnum.ADMIN.getValue(), type);
    }

    /** 插入合成文件元数据，creator 可为 null / 空串以覆盖未归属规则。 */
    private Long insertFile(String creator, String path) throws Exception {
        return jdbcInsert("INSERT INTO infra_file (name, path, url, type, size, creator) VALUES (?, ?, ?, ?, ?, ?)",
                "synthetic.txt", path, "synthetic://" + path, "text/plain", 1L, creator);
    }

    private Long jdbcInsert(String sql, Object... args) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(ps, args);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private void jdbcUpdate(String sql, Object... args) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, Object... args) throws Exception {
        for (int i = 0; i < args.length; i++) {
            if (args[i] == null) {
                ps.setNull(i + 1, Types.VARCHAR);
            } else {
                ps.setObject(i + 1, args[i]);
            }
        }
    }

    /** 插入测试登录日志并返回主键。 */
    private Long insertLoginLog(Long userId, String username) {
        LoginLogDO log = new LoginLogDO();
        log.setLogType(LoginLogTypeEnum.LOGIN_USERNAME.getType());
        log.setTraceId("");
        log.setUserId(userId);
        log.setUserType(UserTypeEnum.ADMIN.getValue());
        log.setUsername(username);
        log.setResult(LoginResultEnum.SUCCESS.getResult());
        log.setUserIp("127.0.0.1");
        log.setUserAgent("junit");
        loginLogMapper.insert(log);
        return log.getId();
    }

    /** 插入测试用户。 */
    private AdminUserDO insertUser(String username, String mobile, Long deptId, Integer status, String userType) {
        AdminUserDO u = AdminUserDO.builder().username(username).password("pwd").passwordChangeRequired(false)
                .userType(userType).nickname(username).remark("init").deptId(deptId).mobile(mobile).status(status).build();
        u.setDeletedTag(0L);
        adminUserMapper.insert(u);
        return u;
    }

    /** 插入测试访问令牌。 */
    private void insertToken(Long userId, Integer userType, String token, LocalDateTime expiresTime) {
        OAuth2AccessTokenDO t = new OAuth2AccessTokenDO();
        t.setUserId(userId);
        t.setUserType(userType);
        t.setUserInfo(Map.of());
        t.setAccessToken(token);
        t.setRefreshToken("rf-" + token);
        t.setClientId("default");
        t.setExpiresTime(expiresTime);
        oauth2AccessTokenMapper.insert(t);
    }

    /** 构造管理员测试登录身份。 */
    private static LoginUser adminUser(Long id) {
        LoginUser u = new LoginUser();
        u.setId(id);
        u.setUserType(UserTypeEnum.ADMIN.getValue());
        return u;
    }

    /** 构造部门数据权限响应对象。 */
    private static DeptDataPermissionRespDTO perm(boolean all, Set<Long> deptIds) {
        DeptDataPermissionRespDTO dto = new DeptDataPermissionRespDTO();
        dto.setAll(all);
        dto.setDeptIds(deptIds);
        return dto;
    }

    /** 组装 H2 数据源、Spring 事务、MyBatis-Plus 数据权限链与目标服务的测试配置。 */
    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TestConfig {

        /** 创建 H2 MySQL 兼容内存数据源并初始化测试表结构。 */
        @Bean
        DataSource dataSource() throws Exception {
            String url = "jdbc:h2:mem:oauth2_audit_" + UUID.randomUUID()
                    + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=VALUE,KEY,USER;DB_CLOSE_DELAY=-1";
            SimpleDriverDataSource ds = new SimpleDriverDataSource(new Driver(), url, "sa", "");
            String auditCols = "creator VARCHAR(64) DEFAULT '', create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + " updater VARCHAR(64) DEFAULT '', update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, deleted SMALLINT NOT NULL DEFAULT 0";
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE system_dept (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(30) NOT NULL,"
                        + " parent_id BIGINT NOT NULL DEFAULT 0, role_type VARCHAR(32) NOT NULL DEFAULT 'business_admin',"
                        + " sort INT NOT NULL DEFAULT 0, leader_user_id BIGINT, phone VARCHAR(11), email VARCHAR(50), status SMALLINT NOT NULL DEFAULT 0, " + auditCols + ")");
                s.execute("CREATE TABLE system_users (id BIGINT AUTO_INCREMENT PRIMARY KEY, username VARCHAR(30) NOT NULL,"
                        + " password VARCHAR(100) NOT NULL DEFAULT '', password_change_required SMALLINT NOT NULL DEFAULT 0,"
                        + " user_type VARCHAR(32) NULL, nickname VARCHAR(30) NOT NULL DEFAULT '', remark VARCHAR(500), dept_id BIGINT,"
                        + " post_ids VARCHAR(255), email VARCHAR(50) DEFAULT '', mobile VARCHAR(11) DEFAULT '', sex SMALLINT DEFAULT 0,"
                        + " avatar VARCHAR(512) DEFAULT '', status SMALLINT NOT NULL DEFAULT 0, login_ip VARCHAR(50) DEFAULT '', login_date TIMESTAMP,"
                        + " deleted_tag BIGINT NOT NULL DEFAULT 0, " + auditCols + ")");
                s.execute("CREATE TABLE system_oauth2_access_token (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL DEFAULT 0,"
                        + " user_type SMALLINT NOT NULL, user_info VARCHAR(512) NOT NULL, access_token VARCHAR(255) NOT NULL,"
                        + " refresh_token VARCHAR(32) NOT NULL, client_id VARCHAR(255) NOT NULL, scopes VARCHAR(255), expires_time TIMESTAMP NOT NULL, " + auditCols + ")");
                s.execute("CREATE TABLE system_login_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, log_type INT NOT NULL, trace_id VARCHAR(64) NOT NULL DEFAULT '',"
                        + " user_id BIGINT NOT NULL DEFAULT 0, user_type SMALLINT NOT NULL DEFAULT 0, username VARCHAR(50) NOT NULL DEFAULT '',"
                        + " result SMALLINT NOT NULL, user_ip VARCHAR(50) NOT NULL, user_agent VARCHAR(512) NOT NULL, " + auditCols + ")");
                s.execute("CREATE TABLE system_operate_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, trace_id VARCHAR(64) NOT NULL DEFAULT '',"
                        + " user_id BIGINT NOT NULL DEFAULT 0, user_type SMALLINT NOT NULL DEFAULT 0, type VARCHAR(50) NOT NULL,"
                        + " sub_type VARCHAR(50) NOT NULL, biz_id BIGINT NOT NULL, action VARCHAR(2000) NOT NULL DEFAULT '',"
                        + " extra VARCHAR(2000) NOT NULL DEFAULT '', request_method VARCHAR(16) DEFAULT '', request_url VARCHAR(255) DEFAULT '',"
                        + " user_ip VARCHAR(50), user_agent VARCHAR(512), " + auditCols + ")");
                s.execute("CREATE TABLE infra_file (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(256), path VARCHAR(512) NOT NULL,"
                        + " url VARCHAR(1024) NOT NULL, type VARCHAR(128), size BIGINT NOT NULL,"
                        + " deleted_tag BIGINT NOT NULL DEFAULT 0, " + auditCols + ")");
            }
            return ds;
        }

        /** 注册 Spring JDBC 事务管理器。 */
        @Bean PlatformTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        /** 注册分页与数据权限共用的 MyBatis-Plus 拦截器链。 */
        @Bean MybatisPlusInterceptor mybatisPlusInterceptor() {
            MybatisPlusInterceptor i = new MybatisPlusInterceptor();
            i.addInnerInterceptor(new PaginationInnerInterceptor(DbType.H2));
            return i;
        }

        /** 构建 Spring 事务感知的 SqlSessionFactory 并注册目标 Mapper。 */
        @Bean SqlSessionFactory sqlSessionFactory(DataSource ds, MybatisPlusInterceptor interceptor) {
            JacksonTypeHandler.setObjectMapper(JsonUtils.getObjectMapper());
            MybatisConfiguration cfg = new MybatisConfiguration(new Environment("test", new SpringManagedTransactionFactory(), ds));
            cfg.setMapUnderscoreToCamelCase(true);
            cfg.addInterceptor(interceptor);
            GlobalConfig gc = GlobalConfigUtils.defaults();
            gc.setBanner(false);
            gc.setMetaObjectHandler(new DefaultDBFieldHandler());
            gc.getDbConfig().setIdType(IdType.AUTO);
            gc.getDbConfig().setLogicDeleteField("deleted");
            gc.getDbConfig().setLogicDeleteValue("1");
            gc.getDbConfig().setLogicNotDeleteValue("0");
            GlobalConfigUtils.setGlobalConfig(cfg, gc);
            for (Class<?> m : List.of(DeptMapper.class, AdminUserMapper.class, OAuth2AccessTokenMapper.class, LoginLogMapper.class,
                    OperateLogMapper.class, FileMapper.class)) {
                cfg.addMapper(m);
            }
            return new MybatisSqlSessionFactoryBuilder().build(cfg);
        }

        /** 注册 Spring 事务感知的 SqlSessionTemplate。 */
        @Bean SqlSessionTemplate sqlSessionTemplate(SqlSessionFactory f) { return new SqlSessionTemplate(f); }
        /** 注册 AdminUserMapper。 */
        @Bean AdminUserMapper adminUserMapper(SqlSessionTemplate t) { return t.getMapper(AdminUserMapper.class); }
        /** 注册 OAuth2AccessTokenMapper。 */
        @Bean OAuth2AccessTokenMapper oauth2AccessTokenMapper(SqlSessionTemplate t) { return t.getMapper(OAuth2AccessTokenMapper.class); }
        /** 注册 LoginLogMapper。 */
        @Bean LoginLogMapper loginLogMapper(SqlSessionTemplate t) { return t.getMapper(LoginLogMapper.class); }
        /** 注册 OperateLogMapper。 */
        @Bean OperateLogMapper operateLogMapper(SqlSessionTemplate t) { return t.getMapper(OperateLogMapper.class); }
        /** 注册 FileMapper。 */
        @Bean FileMapper fileMapper(SqlSessionTemplate t) { return t.getMapper(FileMapper.class); }
        /** 注册 Mock 权限 API。 */
        @Bean PermissionCommonApi permissionCommonApi() { return mock(PermissionCommonApi.class); }
        /** 注册 Mock 权限服务（供登录日志服务判定操作者数据范围）。 */
        @Bean PermissionService permissionService() { return mock(PermissionService.class); }
        /** 在 TableInfo 就绪后注册部门数据权限规则。 */
        @Bean DeptDataPermissionRule deptDataPermissionRule(PermissionCommonApi api, SqlSessionFactory ignored) {
            DeptDataPermissionRule rule = new DeptDataPermissionRule(api);
            new DataPermissionConfiguration().sysDeptDataPermissionRuleCustomizer().customize(rule);
            return rule;
        }
        /** 注册数据权限拦截器到分页插件之前。 */
        @Bean DataPermissionRuleHandler dataPermissionRuleHandler(MybatisPlusInterceptor i, DeptDataPermissionRule rule) {
            DataPermissionRuleHandler h = new DataPermissionRuleHandler(new DataPermissionRuleFactoryImpl(List.of(rule)));
            MyBatisUtils.addInterceptor(i, new DataPermissionInterceptor(h), 0);
            return h;
        }
        /** 注册数据权限注解切面。 */
        @Bean DataPermissionAnnotationAdvisor dataPermissionAnnotationAdvisor() { return new DataPermissionAnnotationAdvisor(); }
        /** 注册方法级参数校验处理器。 */
        @Bean static MethodValidationPostProcessor methodValidationPostProcessor() { return new MethodValidationPostProcessor(); }
        /** 注册 Bean Validation 验证器。 */
        @Bean Validator validator() { return new LocalValidatorFactoryBean(); }
        /** 注册真实登录日志服务。 */
        @Bean LoginLogService loginLogService() { return new LoginLogServiceImpl(); }
        /** 注册安全审计服务。 */
        @Bean SecurityAuditService securityAuditService(LoginLogService s) { return new SecurityAuditService(s); }
        /** 注册 Mock 用户服务。 */
        @Bean AdminUserService adminUserService() { return mock(AdminUserService.class); }
        /** 注册 Mock 令牌服务。 */
        @Bean OAuth2TokenService oauth2TokenService() { return mock(OAuth2TokenService.class); }
        /** 注册 Mock 验证码服务。 */
        @Bean CaptchaService captchaService() { return mock(CaptchaService.class); }
        /** 注册 Mock 短信验证码服务。 */
        @Bean SmsCodeService smsCodeService() { return mock(SmsCodeService.class); }
        /** 注册 Mock 账号锁定服务。 */
        @Bean LoginFailureLockService loginFailureLockService() { return mock(LoginFailureLockService.class); }
        /** 注册 Mock 短信锁定服务。 */
        @Bean SmsLoginFailureLockService smsLoginFailureLockService() { return mock(SmsLoginFailureLockService.class); }
        /** 注册真实认证服务。 */
        @Bean AdminAuthService adminAuthService() { return new AdminAuthServiceImpl(); }
    }
}
