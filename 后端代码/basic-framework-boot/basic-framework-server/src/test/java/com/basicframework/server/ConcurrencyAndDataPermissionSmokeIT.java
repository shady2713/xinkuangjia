package com.basicframework.server;

import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.security.core.LoginUser;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.dal.mysql.oauth2.OAuth2AccessTokenMapper;
import com.basicframework.module.system.dal.mysql.user.AdminUserMapper;
import com.basicframework.module.system.enums.oauth2.OAuth2ClientConstants;
import com.basicframework.module.system.service.oauth2.OAuth2TokenService;
import com.basicframework.module.system.service.user.AdminUserService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.UNAUTHORIZED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 面向真实 MySQL 8 InnoDB + Redis 7 环境的并发令牌互斥与数据权限集成验证（由 CI smoke 作业触发）。
 *
 * @author shady
 */
@SpringBootTest(properties = {"basic-framework.captcha.enable=false",
        "logging.level.root=OFF", "spring.main.banner-mode=off"})
@ActiveProfiles({"local", "real-attachment-it"})
@EnabledIfEnvironmentVariable(named = "SMOKE_CAPTCHA_ACCEPTANCE", matches = "true")
class ConcurrencyAndDataPermissionSmokeIT {

    @Resource
    private DataSource dataSource;
    @Resource
    private PlatformTransactionManager transactionManager;
    @Resource
    private AdminUserMapper adminUserMapper;
    @Resource
    private AdminUserService adminUserService;
    @Resource
    private OAuth2TokenService tokenService;
    @Resource
    private OAuth2AccessTokenMapper accessTokenMapper;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void mysqlInnoDbRowLockAndDataPermissionHoldUnderRealConcurrency() throws Exception {
        try (var conn = dataSource.getConnection()) {
            assertEquals("MySQL", conn.getMetaData().getDatabaseProductName());
        }
        AdminUserDO smokeUser = adminUserService.getUserByUsername("smokemember");
        assertNotNull(smokeUser, "seeded smokemember must exist");

        // 1. 真实 MySQL InnoDB FOR UPDATE 并发互斥：密码修改锁行期间，持旧哈希的在途登录必须被 401 拒绝
        String originalHash = smokeUser.getPassword();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TransactionTemplate tt = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> updater = pool.submit(() -> tt.executeWithoutResult(status -> {
                adminUserMapper.selectByIdForUpdate(smokeUser.getId());
                locked.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                AdminUserDO upd = new AdminUserDO();
                upd.setId(smokeUser.getId());
                upd.setPassword("$2a$10$smokeTempHashForConcurrencyLockCheck000000000000000000000");
                adminUserMapper.updateById(upd);
                tokenService.removeAccessToken(smokeUser.getId(), UserTypeEnum.ADMIN.getValue());
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            Future<OAuth2AccessTokenDO> inFlight = pool.submit(() -> tokenService.createAccessToken(
                    smokeUser.getId(), UserTypeEnum.ADMIN.getValue(),
                    OAuth2ClientConstants.CLIENT_ID_SYSTEM, null, originalHash));
            Thread.sleep(150L);
            release.countDown();

            updater.get(10, TimeUnit.SECONDS);
            try {
                inFlight.get(10, TimeUnit.SECONDS);
                fail("in-flight token issuance with stale password hash should have been rejected");
            } catch (Exception ex) {
                assertTrue(ex.getCause() instanceof ServiceException se
                        && UNAUTHORIZED.getCode().equals(se.getCode()));
            }
            assertTrue(accessTokenMapper.selectListByUserIdAndUserType(
                    smokeUser.getId(), UserTypeEnum.ADMIN.getValue()).isEmpty());
        } finally {
            // 恢复种子用户原哈希，不影响后续 browser smoke
            AdminUserDO restore = new AdminUserDO();
            restore.setId(smokeUser.getId());
            restore.setPassword(originalHash);
            adminUserMapper.updateById(restore);
            pool.shutdownNow();
        }

        // 2. 真实 MyBatis DataPermissionInterceptor 在 MySQL 8 下执行：普通登录态可见自身记录
        LoginUser loginUser = new LoginUser();
        loginUser.setId(smokeUser.getId());
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
        List<AdminUserDO> visible = adminUserMapper.selectList();
        assertFalse(visible.isEmpty());
        assertTrue(visible.stream().anyMatch(u -> smokeUser.getId().equals(u.getId())));
    }
}
