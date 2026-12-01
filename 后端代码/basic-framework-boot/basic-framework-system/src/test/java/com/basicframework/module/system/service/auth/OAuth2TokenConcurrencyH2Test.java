package com.basicframework.module.system.service.auth;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.basicframework.framework.common.biz.system.permission.PermissionCommonApi;
import com.basicframework.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.datapermission.core.db.DataPermissionRuleHandler;
import com.basicframework.framework.datapermission.core.rule.DataPermissionRuleFactoryImpl;
import com.basicframework.framework.datapermission.core.rule.dept.DeptDataPermissionRule;
import com.basicframework.framework.security.config.SecurityProperties;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.module.system.dal.dataobject.dept.DeptDO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2ClientDO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2RefreshTokenDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.dal.mysql.dept.DeptMapper;
import com.basicframework.module.system.dal.mysql.oauth2.OAuth2AccessTokenMapper;
import com.basicframework.module.system.dal.mysql.oauth2.OAuth2RefreshTokenMapper;
import com.basicframework.module.system.dal.mysql.user.AdminUserMapper;
import com.basicframework.module.system.dal.redis.oauth2.OAuth2AccessTokenRedisDAO;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.oauth2.OAuth2ClientConstants;
import com.basicframework.module.system.service.oauth2.OAuth2ClientService;
import com.basicframework.module.system.service.oauth2.OAuth2TokenService;
import com.basicframework.module.system.service.oauth2.OAuth2TokenServiceImpl;
import com.basicframework.module.system.service.user.AdminUserService;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.h2.Driver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.UNAUTHORIZED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * 基于 H2（MySQL 兼容 + 行级锁）的真实数据库多线程并发事务与数据权限 SQL 集成测试：
 * 1) 并发登录 vs 改密行锁串行化；
 * 2) 并发 refreshAccessToken vs removeAccessTokenById 无孤儿令牌；
 * 3) 交叉顺序批量 removeAccessTokenByIds([2,1]) vs ([1,2]) 零死锁；
 * 4) MyBatis {@link DeptDataPermissionRule} 真实 SQL 改写执行。
 *
 * @author shady
 */
@SpringJUnitConfig(OAuth2TokenConcurrencyH2Test.TestConfig.class)
class OAuth2TokenConcurrencyH2Test {

    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager txManager;
    @Autowired private AdminUserMapper adminUserMapper;
    @Autowired private DeptMapper deptMapper;
    @Autowired private OAuth2AccessTokenMapper accessTokenMapper;
    @Autowired private OAuth2RefreshTokenMapper refreshTokenMapper;
    @Autowired private OAuth2TokenService tokenService;
    @Autowired private OAuth2AccessTokenRedisDAO redisDAO;
    @Autowired private PermissionCommonApi permissionCommonApi;

    @BeforeEach
    void initSchema() throws Exception {
        reset(redisDAO, permissionCommonApi);
        when(redisDAO.isActive(anyString())).thenReturn(true);
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS system_oauth2_access_token");
            st.execute("DROP TABLE IF EXISTS system_oauth2_refresh_token");
            st.execute("DROP TABLE IF EXISTS system_users");
            st.execute("DROP TABLE IF EXISTS system_dept");
            st.execute("""
                    CREATE TABLE system_dept (
                        id BIGINT PRIMARY KEY,
                        name VARCHAR(64),
                        parent_id BIGINT DEFAULT 0,
                        sort INT DEFAULT 0,
                        leader_user_id BIGINT,
                        phone VARCHAR(32),
                        email VARCHAR(64),
                        status TINYINT DEFAULT 0,
                        role_type VARCHAR(32),
                        creator VARCHAR(64) DEFAULT '',
                        create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        updater VARCHAR(64) DEFAULT '',
                        update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        deleted BOOLEAN DEFAULT FALSE
                    )""");
            st.execute("""
                    CREATE TABLE system_users (
                        id BIGINT PRIMARY KEY,
                        username VARCHAR(64),
                        password VARCHAR(128),
                        nickname VARCHAR(64),
                        remark VARCHAR(255),
                        dept_id BIGINT,
                        email VARCHAR(64),
                        mobile VARCHAR(32),
                        sex TINYINT,
                        avatar VARCHAR(255),
                        status TINYINT DEFAULT 0,
                        user_type VARCHAR(32),
                        password_change_required BOOLEAN DEFAULT FALSE,
                        login_ip VARCHAR(64),
                        login_date TIMESTAMP,
                        creator VARCHAR(64) DEFAULT '',
                        create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        updater VARCHAR(64) DEFAULT '',
                        update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        deleted BOOLEAN DEFAULT FALSE,
                        deleted_tag BIGINT DEFAULT 0
                    )""");
            st.execute("""
                    CREATE TABLE system_oauth2_refresh_token (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        user_id BIGINT NOT NULL,
                        user_type TINYINT NOT NULL,
                        refresh_token VARCHAR(64) NOT NULL,
                        client_id VARCHAR(64) NOT NULL,
                        scopes VARCHAR(255),
                        expires_time TIMESTAMP NOT NULL,
                        creator VARCHAR(64) DEFAULT '',
                        create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        updater VARCHAR(64) DEFAULT '',
                        update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        deleted BOOLEAN DEFAULT FALSE
                    )""");
            st.execute("""
                    CREATE TABLE system_oauth2_access_token (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        user_id BIGINT NOT NULL,
                        user_type TINYINT NOT NULL,
                        user_info VARCHAR(512),
                        access_token VARCHAR(64) NOT NULL,
                        refresh_token VARCHAR(64) NOT NULL,
                        client_id VARCHAR(64) NOT NULL,
                        scopes VARCHAR(255),
                        expires_time TIMESTAMP NOT NULL,
                        creator VARCHAR(64) DEFAULT '',
                        create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        updater VARCHAR(64) DEFAULT '',
                        update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        deleted BOOLEAN DEFAULT FALSE
                    )""");
            st.execute("INSERT INTO system_dept (id, name, parent_id, sort, status, role_type) VALUES (10, '研发一部', 0, 1, 0, 'business_admin')");
            st.execute("INSERT INTO system_dept (id, name, parent_id, sort, status, role_type) VALUES (20, '研发二部', 0, 2, 0, 'business_admin')");
            st.execute("INSERT INTO system_users (id, username, password, nickname, dept_id, status, user_type) VALUES (100, 'u100', '$2a$10$oldHash', '用户100', 10, 0, 'business_admin')");
            st.execute("INSERT INTO system_users (id, username, password, nickname, dept_id, status, user_type) VALUES (200, 'u200', '$2a$10$hash200', '用户200', 20, 0, 'business_admin')");
        }
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void concurrentPasswordChangeBlocksInFlightTokenIssuanceUnderRealRowLock() throws Exception {
        CountDownLatch passwordChangeLockedUser = new CountDownLatch(1);
        CountDownLatch releasePasswordChange = new CountDownLatch(1);
        TransactionTemplate tt = new TransactionTemplate(txManager);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> pwdFuture = pool.submit(() -> tt.executeWithoutResult(status -> {
                adminUserMapper.selectByIdForUpdate(100L);
                passwordChangeLockedUser.countDown();
                try {
                    assertThat(releasePasswordChange.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                AdminUserDO upd = new AdminUserDO();
                upd.setId(100L);
                upd.setPassword("$2a$10$newHashAfterChange");
                adminUserMapper.updateById(upd);
                tokenService.removeAccessToken(100L, UserTypeEnum.ADMIN.getValue());
            }));

            assertThat(passwordChangeLockedUser.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> loginFuture = pool.submit(() -> tokenService.createAccessToken(
                    100L, UserTypeEnum.ADMIN.getValue(), OAuth2ClientConstants.CLIENT_ID_SYSTEM,
                    null, "$2a$10$oldHash"));
            Thread.sleep(100L);
            releasePasswordChange.countDown();

            pwdFuture.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> loginFuture.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(ServiceException.class)
                    .cause()
                    .satisfies(ex -> assertThat(((ServiceException) ex).getCode()).isEqualTo(UNAUTHORIZED.getCode()));
            assertThat(accessTokenMapper.selectListByUserIdAndUserType(100L, UserTypeEnum.ADMIN.getValue())).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentRefreshAndRevokeLeavesZeroOrphanTokensAndCrossBatchRevokeHasNoDeadlock() throws Exception {
        OAuth2AccessTokenDO t100 = tokenService.createAccessToken(
                100L, UserTypeEnum.ADMIN.getValue(), OAuth2ClientConstants.CLIENT_ID_SYSTEM, null);
        OAuth2AccessTokenDO t200 = tokenService.createAccessToken(
                200L, UserTypeEnum.ADMIN.getValue(), OAuth2ClientConstants.CLIENT_ID_SYSTEM, null);

        // 并发 refresh 与 removeAccessTokenById 竞争同一会话：结果必为 0 残留令牌
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<?> refreshF = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    tokenService.refreshAccessToken(t100.getRefreshToken(), OAuth2ClientConstants.CLIENT_ID_SYSTEM);
                } catch (ServiceException ignored) {
                    // 吊销先完成时刷新必然被 401 拒绝
                }
                return null;
            });
            Future<?> revokeF = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                tokenService.removeAccessTokenById(t100.getId(), AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
                return null;
            });
            start.countDown();
            refreshF.get(5, TimeUnit.SECONDS);
            revokeF.get(5, TimeUnit.SECONDS);
            assertThat(accessTokenMapper.selectListByUserIdAndUserType(100L, UserTypeEnum.ADMIN.getValue())).isEmpty();
            assertThat(refreshTokenMapper.selectByRefreshTokenNoLock(t100.getRefreshToken())).isNull();

            // 交叉顺序批量强退 ([t200, t100b] vs [t100b, t200]) 无死锁且全部清空
            OAuth2AccessTokenDO t100b = tokenService.createAccessToken(
                    100L, UserTypeEnum.ADMIN.getValue(), OAuth2ClientConstants.CLIENT_ID_SYSTEM, null);
            CountDownLatch startBatch = new CountDownLatch(1);
            Future<?> b1 = pool.submit(() -> {
                startBatch.await(5, TimeUnit.SECONDS);
                tokenService.removeAccessTokenByIds(List.of(t200.getId(), t100b.getId()),
                        AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
                return null;
            });
            Future<?> b2 = pool.submit(() -> {
                startBatch.await(5, TimeUnit.SECONDS);
                tokenService.removeAccessTokenByIds(List.of(t100b.getId(), t200.getId()),
                        AdminPlatformTypeEnum.BUSINESS_ADMIN.getType());
                return null;
            });
            startBatch.countDown();
            b1.get(5, TimeUnit.SECONDS);
            b2.get(5, TimeUnit.SECONDS);
            assertThat(accessTokenMapper.selectListByUserIdAndUserType(100L, UserTypeEnum.ADMIN.getValue())).isEmpty();
            assertThat(accessTokenMapper.selectListByUserIdAndUserType(200L, UserTypeEnum.ADMIN.getValue())).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void dataPermissionInterceptorFiltersRealSqlRowsByDeptAndSelfScopes() {
        // 1. 仅部门 10 可见
        setAdminLogin(100L);
        DeptDataPermissionRespDTO dept10 = new DeptDataPermissionRespDTO();
        dept10.setAll(false);
        dept10.setSelf(false);
        dept10.setDeptIds(Set.of(10L));
        when(permissionCommonApi.getDeptDataPermission(100L)).thenReturn(dept10);

        List<AdminUserDO> deptUsers = adminUserMapper.selectList();
        assertThat(deptUsers).extracting(AdminUserDO::getId).containsExactly(100L);
        List<DeptDO> visibleDepts = deptMapper.selectList();
        assertThat(visibleDepts).extracting(DeptDO::getId).containsExactly(10L);

        // 2. 仅本人可见（对无 userColumn 的 system_dept fail-closed 返回空）
        setAdminLogin(200L);
        DeptDataPermissionRespDTO selfOnly = new DeptDataPermissionRespDTO();
        selfOnly.setAll(false);
        selfOnly.setSelf(true);
        selfOnly.setDeptIds(Set.of());
        when(permissionCommonApi.getDeptDataPermission(200L)).thenReturn(selfOnly);

        assertThat(adminUserMapper.selectList()).extracting(AdminUserDO::getId).containsExactly(200L);
        assertThat(deptMapper.selectList()).isEmpty();
    }

    private static void setAdminLogin(Long userId) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfig {

        @Bean
        DataSource dataSource() {
            String url = "jdbc:h2:mem:conc_" + UUID.randomUUID().toString().replace("-", "")
                    + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
            return new SimpleDriverDataSource(new Driver(), url, "sa", "");
        }

        @Bean
        PlatformTransactionManager txManager(DataSource ds) {
            return new DataSourceTransactionManager(ds);
        }

        @Bean
        PermissionCommonApi permissionCommonApi() {
            return mock(PermissionCommonApi.class);
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource ds, PermissionCommonApi permissionApi) {
            MybatisConfiguration cfg = new MybatisConfiguration();
            cfg.setMapUnderscoreToCamelCase(true);
            cfg.setEnvironment(new Environment("h2-conc", new SpringManagedTransactionFactory(), ds));

            DeptDataPermissionRule deptRule = new DeptDataPermissionRule(permissionApi);
            deptRule.addDeptColumn("system_users", "dept_id");
            deptRule.addUserColumn("system_users", "id");
            deptRule.addDeptColumn("system_dept", "id");

            MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
            interceptor.addInnerInterceptor(new DataPermissionInterceptor(
                    new DataPermissionRuleHandler(new DataPermissionRuleFactoryImpl(List.of(deptRule)))));
            interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.H2));
            cfg.addInterceptor(interceptor);

            GlobalConfig gc = GlobalConfigUtils.defaults();
            gc.getDbConfig().setIdType(IdType.AUTO);
            gc.getDbConfig().setLogicDeleteValue("1");
            gc.getDbConfig().setLogicNotDeleteValue("0");
            GlobalConfigUtils.setGlobalConfig(cfg, gc);

            cfg.addMapper(AdminUserMapper.class);
            cfg.addMapper(DeptMapper.class);
            cfg.addMapper(OAuth2AccessTokenMapper.class);
            cfg.addMapper(OAuth2RefreshTokenMapper.class);
            return new MybatisSqlSessionFactoryBuilder().build(cfg);
        }

        @Bean
        SqlSessionTemplate sqlSessionTemplate(SqlSessionFactory factory) {
            return new SqlSessionTemplate(factory);
        }

        @Bean AdminUserMapper adminUserMapper(SqlSessionTemplate tpl) { return tpl.getMapper(AdminUserMapper.class); }
        @Bean DeptMapper deptMapper(SqlSessionTemplate tpl) { return tpl.getMapper(DeptMapper.class); }
        @Bean OAuth2AccessTokenMapper accessTokenMapper(SqlSessionTemplate tpl) { return tpl.getMapper(OAuth2AccessTokenMapper.class); }
        @Bean OAuth2RefreshTokenMapper refreshTokenMapper(SqlSessionTemplate tpl) { return tpl.getMapper(OAuth2RefreshTokenMapper.class); }

        @Bean
        org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate() {
            return mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        }

        @Bean
        OAuth2AccessTokenRedisDAO redisDAO() {
            return mock(OAuth2AccessTokenRedisDAO.class);
        }

        @Bean
        OAuth2ClientService oauth2ClientService() {
            OAuth2ClientService svc = mock(OAuth2ClientService.class);
            OAuth2ClientDO sysClient = new OAuth2ClientDO();
            sysClient.setClientId(OAuth2ClientConstants.CLIENT_ID_SYSTEM);
            sysClient.setStatus(CommonStatusEnum.ENABLE.getStatus());
            sysClient.setAccessTokenValiditySeconds(1800);
            sysClient.setRefreshTokenValiditySeconds(3600);
            when(svc.getSystemClient()).thenReturn(sysClient);
            return svc;
        }

        @Bean
        AdminUserService adminUserService(AdminUserMapper userMapper) {
            AdminUserService svc = mock(AdminUserService.class);
            when(svc.lockAndGetUser(anyLong())).thenAnswer(inv -> userMapper.selectByIdForUpdate(inv.getArgument(0)));
            when(svc.validateUserManageable(anyLong(), anyString())).thenAnswer(inv -> userMapper.selectById(inv.getArgument(0)));
            return svc;
        }

        @Bean
        SecurityProperties securityProperties() {
            SecurityProperties props = new SecurityProperties();
            props.getSession().setIdleTimeout(Duration.ofMinutes(30));
            props.getSession().setAccessTokenValidity(Duration.ofMinutes(30));
            props.getSession().setRefreshTokenValidity(Duration.ofDays(30));
            return props;
        }

        @Bean
        OAuth2TokenService tokenService(OAuth2AccessTokenMapper accessMapper,
                                        OAuth2RefreshTokenMapper refreshMapper,
                                        OAuth2AccessTokenRedisDAO redisDAO,
                                        OAuth2ClientService clientService,
                                        AdminUserService userService,
                                        SecurityProperties securityProperties) {
            OAuth2TokenServiceImpl svc = new OAuth2TokenServiceImpl();
            ReflectionTestUtils.setField(svc, "oauth2AccessTokenMapper", accessMapper);
            ReflectionTestUtils.setField(svc, "oauth2RefreshTokenMapper", refreshMapper);
            ReflectionTestUtils.setField(svc, "oauth2AccessTokenRedisDAO", redisDAO);
            ReflectionTestUtils.setField(svc, "oauth2ClientService", clientService);
            ReflectionTestUtils.setField(svc, "adminUserService", userService);
            ReflectionTestUtils.setField(svc, "securityProperties", securityProperties);
            return svc;
        }
    }
}
