package com.basicframework.module.system.service.oauth2;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.operatelog.core.annotation.OperateLog;
import com.basicframework.framework.security.config.SecurityProperties;
import com.basicframework.framework.security.core.LoginUser;

import com.basicframework.module.system.controller.admin.oauth2.vo.token.OAuth2AccessTokenPageReqVO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2ClientDO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2RefreshTokenDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import com.basicframework.module.system.dal.mysql.oauth2.OAuth2AccessTokenMapper;
import com.basicframework.module.system.dal.mysql.oauth2.OAuth2RefreshTokenMapper;
import com.basicframework.module.system.dal.redis.oauth2.OAuth2AccessTokenRedisDAO;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import com.basicframework.module.system.enums.oauth2.OAuth2ClientConstants;
import com.basicframework.module.system.service.user.AdminUserService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.*;
import static com.basicframework.framework.common.util.collection.CollectionUtils.convertSet;
import static com.basicframework.module.system.enums.ErrorCodeConstants.SYSTEM_PLATFORM_ACCESS_DENIED;
import static com.basicframework.module.system.enums.LogRecordConstants.*;

/**
 * OAuth2.0 Token Service 实现类
 *
 * @author shady
 */
@Service
@Slf4j
public class OAuth2TokenServiceImpl implements OAuth2TokenService {

    /** 密码学安全随机源，用于生成 128 位不可预测的访问令牌与刷新令牌。 */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    /** 令牌字节长度（16 字节编码为 32 位十六进制字符串，适配数据库列宽）。 */
    private static final int TOKEN_BYTE_LENGTH = 16;

    @Resource
    private OAuth2AccessTokenMapper oauth2AccessTokenMapper;
    @Resource
    private OAuth2RefreshTokenMapper oauth2RefreshTokenMapper;

    @Resource
    private OAuth2AccessTokenRedisDAO oauth2AccessTokenRedisDAO;

    @Resource
    private OAuth2ClientService oauth2ClientService;
    @Resource
    private AdminUserService adminUserService;
    @Resource
    private SecurityProperties securityProperties;

    /**
     * 创建访问令牌。
     *
     * @param userId 用户编号
     * @param userType userType 参数
     * @param clientId 第三方客户端编号
     * @param scopes scopes 数据集合
     * @return 操作结果
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public OAuth2AccessTokenDO createAccessToken(Long userId, Integer userType, String clientId, List<String> scopes) {
        return createAccessToken(userId, userType, clientId, scopes, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OAuth2AccessTokenDO createAccessToken(Long userId, Integer userType, String clientId,
                                                 List<String> scopes, String expectedPasswordHash) {
        OAuth2ClientDO clientDO = resolveClient(clientId);
        AdminUserDO lockedUser = lockAndRequireEnabledAdminUser(userId, userType);
        // 密码登录与锁屏复验在用户行锁内复核当前存储的密码哈希未被并发修改或重置，防止在途登录用旧凭据签发新会话。
        if (lockedUser != null && StrUtil.isNotEmpty(expectedPasswordHash)
                && !Objects.equals(expectedPasswordHash, lockedUser.getPassword())) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
        }
        // 创建刷新令牌
        OAuth2RefreshTokenDO refreshTokenDO = createOAuth2RefreshToken(userId, userType, clientDO, scopes);
        // 创建访问令牌
        return createOAuth2AccessToken(refreshTokenDO, clientDO, lockedUser);
    }

    /**
     * 为 {@code client_credentials} 模式创建纯客户端访问令牌，不签发刷新令牌。
     *
     * @param clientId 客户端编号
     * @param scopes   授权范围
     * @return 访问令牌信息
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public OAuth2AccessTokenDO createClientAccessToken(String clientId, List<String> scopes) {
        OAuth2ClientDO clientDO = resolveClient(clientId);
        OAuth2AccessTokenDO accessTokenDO = new OAuth2AccessTokenDO();
        accessTokenDO.setAccessToken(generateAccessToken());
        accessTokenDO.setUserId(0L);
        accessTokenDO.setUserType(0);
        accessTokenDO.setUserInfo(Collections.emptyMap());
        accessTokenDO.setClientId(clientDO.getClientId());
        accessTokenDO.setScopes(scopes);
        // 数据库 refresh_token 列非空；客户端模式按 RFC 6749 §4.4.3 不落库 refresh_token 记录。
        accessTokenDO.setRefreshToken("");
        accessTokenDO.setExpiresTime(LocalDateTime.now().plusSeconds(clientDO.getAccessTokenValiditySeconds()));
        oauth2AccessTokenMapper.insert(accessTokenDO);
        return accessTokenDO;
    }

    /**
     * 刷新访问令牌。
     *
     * @param refreshToken refreshToken 参数
     * @param clientId 第三方客户端编号
     * @return 操作结果
     */
    @Override
    @Transactional(rollbackFor = Exception.class, noRollbackFor = ServiceException.class)
    public OAuth2AccessTokenDO refreshAccessToken(String refreshToken, String clientId) {
        // 先无锁定位刷新令牌所属用户，再按 system_users -> refresh_token 固定锁序加锁，消除与改密/停用/删除的并发竞态和死锁。
        OAuth2RefreshTokenDO initialRefreshToken = oauth2RefreshTokenMapper.selectByRefreshTokenNoLock(refreshToken);
        if (initialRefreshToken == null) {
            throw exception0(GlobalErrorCodeConstants.BAD_REQUEST.getCode(), "无效的刷新令牌");
        }
        if (isLegacyDefaultClient(initialRefreshToken.getClientId())) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
        }

        AdminUserDO lockedUser = null;
        boolean isAdminToken = UserTypeEnum.ADMIN.getValue().equals(initialRefreshToken.getUserType())
                && initialRefreshToken.getUserId() != null && initialRefreshToken.getUserId() > 0;
        if (isAdminToken) {
            lockedUser = adminUserService.lockAndGetUser(initialRefreshToken.getUserId());
        }

        // 加行锁重新读取刷新令牌，确认在等待用户行锁期间未被并发吊销或删除。
        OAuth2RefreshTokenDO refreshTokenDO = oauth2RefreshTokenMapper.selectByRefreshToken(refreshToken);
        if (refreshTokenDO == null) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
        }
        if (isLegacyDefaultClient(refreshTokenDO.getClientId())) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
        }

        // 校验 Client 匹配
        OAuth2ClientDO clientDO = resolveClient(clientId);
        if (ObjectUtil.notEqual(clientId, refreshTokenDO.getClientId())) {
            throw exception0(GlobalErrorCodeConstants.BAD_REQUEST.getCode(), "刷新令牌的客户端编号不正确");
        }

        // 移除相关的访问令牌；刷新前先确认会话仍在空闲窗口内，避免空闲用户靠刷新令牌续期。
        List<OAuth2AccessTokenDO> accessTokenDOs = oauth2AccessTokenMapper.selectListByRefreshToken(refreshToken);
        assertSessionActive(refreshTokenDO, accessTokenDOs);
        if (CollUtil.isNotEmpty(accessTokenDOs)) {
            oauth2AccessTokenMapper.deleteByIds(convertSet(accessTokenDOs, OAuth2AccessTokenDO::getId));
            Set<String> oldTokens = convertSet(accessTokenDOs, OAuth2AccessTokenDO::getAccessToken);
            runAfterCommitOrNow(() -> oauth2AccessTokenRedisDAO.deleteList(oldTokens));
        }

        // 已过期的情况下，删除刷新令牌
        if (refreshTokenDO.getExpiresTime().isBefore(LocalDateTime.now())) {
            oauth2RefreshTokenMapper.deleteById(refreshTokenDO.getId());
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "刷新令牌已过期");
        }
        // 已停用或已删除的管理员账号不得继续通过刷新令牌换发新的访问令牌
        if (isAdminToken && (lockedUser == null || !CommonStatusEnum.ENABLE.getStatus().equals(lockedUser.getStatus()))) {
            oauth2RefreshTokenMapper.deleteById(refreshTokenDO.getId());
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
        }

        // 创建访问令牌
        return createOAuth2AccessToken(refreshTokenDO, clientDO, lockedUser);
    }

    /**
     * 根据访问令牌读取数据库中的持久化会话记录；数据库记录是鉴权的唯一权威来源，不使用 Redis 实体缓存。
     *
     * @param accessToken 访问令牌
     * @return 令牌信息，未找到时返回 {@code null}
     */
    @Override
    public OAuth2AccessTokenDO getAccessToken(String accessToken) {
        return oauth2AccessTokenMapper.selectByAccessToken(accessToken);
    }

    /**
     * 检查访问令牌。
     *
     * @param accessToken accessToken 参数
     * @return 方法处理结果
     */
    @Override
    public OAuth2AccessTokenDO checkAccessToken(String accessToken) {
        OAuth2AccessTokenDO accessTokenDO = getAccessToken(accessToken);
        if (accessTokenDO == null) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "访问令牌不存在");
        }
        if (accessTokenDO.getExpiresTime().isBefore(LocalDateTime.now())) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "访问令牌已过期");
        }
        // 默认客户端已停用；拒绝其残留访问令牌，避免升级窗口内继续访问。
        if (isLegacyDefaultClient(accessTokenDO.getClientId())) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
        }
        // 非内部会话客户端需核验客户端仍处于启用状态，确保禁用或删除客户端后既有令牌立即失效。
        if (!isInternalSession(accessTokenDO.getClientId())) {
            try {
                oauth2ClientService.validOAuthClientFromCache(accessTokenDO.getClientId());
            } catch (ServiceException ex) {
                throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "客户端已停用或不存在");
            }
        }
        assertAccessTokenActive(accessTokenDO);
        return accessTokenDO;
    }

    /**
     * 移除访问令牌。
     *
     * @param accessToken accessToken 参数
     * @return 操作结果
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public OAuth2AccessTokenDO removeAccessToken(String accessToken) {
        OAuth2AccessTokenDO accessTokenDO = oauth2AccessTokenMapper.selectByAccessToken(accessToken);
        if (accessTokenDO == null) {
            return null;
        }
        lockAdminUserForRevocation(accessTokenDO);
        revokeAccessTokenRecord(accessTokenDO);
        return accessTokenDO;
    }

    /**
     * 按令牌记录编号与操作者平台隔离吊销访问令牌。
     *
     * @param id 令牌记录编号
     * @param operatorPlatformType 操作者管理平台类型
     * @return 被移除的访问令牌；不存在时返回 null
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperateLog(type = SYSTEM_OAUTH2_TOKEN_TYPE, subType = SYSTEM_OAUTH2_TOKEN_DELETE_SUB_TYPE, bizId = "#id",
            action = SYSTEM_OAUTH2_TOKEN_DELETE_SUCCESS, recordFailure = true,
            failAction = SYSTEM_OAUTH2_TOKEN_DELETE_FAIL)
    public OAuth2AccessTokenDO removeAccessTokenById(Long id, String operatorPlatformType) {
        if (id == null) {
            return null;
        }
        OAuth2AccessTokenDO accessTokenDO = oauth2AccessTokenMapper.selectById(id);
        if (accessTokenDO == null) {
            return null;
        }
        if (!UserTypeEnum.ADMIN.getValue().equals(accessTokenDO.getUserType())) {
            throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
        }
        // 同步校验目标用户的平台归属、部门数据权限范围及超级管理员保护边界，防止按令牌编号越权强退。
        adminUserService.validateUserManageable(accessTokenDO.getUserId(), operatorPlatformType);
        lockAdminUserForRevocation(accessTokenDO);
        revokeAccessTokenRecord(accessTokenDO);
        return accessTokenDO;
    }

    /**
     * 在单一事务内全量前置校验所有目标令牌及用户可管理性，再统一删除数据库记录并在提交后清理 Redis。
     *
     * @param ids 令牌记录编号集合
     * @param operatorPlatformType 操作者管理平台类型
     * @return 实际被移除的访问令牌列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperateLog(type = SYSTEM_OAUTH2_TOKEN_TYPE, subType = SYSTEM_OAUTH2_TOKEN_DELETE_LIST_SUB_TYPE,
            action = SYSTEM_OAUTH2_TOKEN_DELETE_LIST_SUCCESS, recordFailure = true,
            failAction = SYSTEM_OAUTH2_TOKEN_DELETE_LIST_FAIL, batchIds = "#ids")
    public List<OAuth2AccessTokenDO> removeAccessTokenByIds(Collection<Long> ids, String operatorPlatformType) {
        if (CollUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        List<OAuth2AccessTokenDO> targets = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        for (Long id : ids) {
            if (id == null || !seenIds.add(id)) {
                continue;
            }
            OAuth2AccessTokenDO accessTokenDO = oauth2AccessTokenMapper.selectById(id);
            if (accessTokenDO == null) {
                continue;
            }
            if (!UserTypeEnum.ADMIN.getValue().equals(accessTokenDO.getUserType())) {
                throw exception(SYSTEM_PLATFORM_ACCESS_DENIED);
            }
            adminUserService.validateUserManageable(accessTokenDO.getUserId(), operatorPlatformType);
            targets.add(accessTokenDO);
        }
        // 按 userId 升序获取排他行锁，与并发刷新/登录保持统一锁序且防止多批次交叉强退死锁。
        Set<Long> adminUserIdsToLock = new TreeSet<>();
        for (OAuth2AccessTokenDO target : targets) {
            if (isAdminUserToken(target.getUserId(), target.getUserType())) {
                adminUserIdsToLock.add(target.getUserId());
            }
        }
        for (Long userId : adminUserIdsToLock) {
            adminUserService.lockAndGetUser(userId);
        }
        for (OAuth2AccessTokenDO target : targets) {
            revokeAccessTokenRecord(target);
        }
        return targets;
    }

    private void lockAdminUserForRevocation(OAuth2AccessTokenDO accessTokenDO) {
        if (accessTokenDO != null && isAdminUserToken(accessTokenDO.getUserId(), accessTokenDO.getUserType())) {
            adminUserService.lockAndGetUser(accessTokenDO.getUserId());
        }
    }

    private static boolean isAdminUserToken(Long userId, Integer userType) {
        return UserTypeEnum.ADMIN.getValue().equals(userType) && userId != null && userId > 0;
    }

    /**
     * 在已持有用户排他行锁的前提下，先锁定并删除刷新令牌，再读取同刷新令牌下的全部访问令牌（含并发刷新刚签发的新令牌）
     * 并统一删除数据库记录与 Redis 缓存/活动标记。
     */
    private void revokeAccessTokenRecord(OAuth2AccessTokenDO accessTokenDO) {
        Set<Long> accessTokenIds = new java.util.LinkedHashSet<>();
        Set<String> tokenValues = new java.util.LinkedHashSet<>();
        if (accessTokenDO.getId() != null) {
            accessTokenIds.add(accessTokenDO.getId());
        }
        if (StrUtil.isNotBlank(accessTokenDO.getAccessToken())) {
            tokenValues.add(accessTokenDO.getAccessToken());
        }
        if (StrUtil.isNotBlank(accessTokenDO.getRefreshToken())) {
            // 先对刷新令牌行加 FOR UPDATE 锁再删刷新令牌，确保并发 refreshAccessToken 要么在此前提交完毕、要么被阻塞后看到已删除状态。
            oauth2RefreshTokenMapper.selectByRefreshToken(accessTokenDO.getRefreshToken());
            oauth2RefreshTokenMapper.deleteByRefreshToken(accessTokenDO.getRefreshToken());
            List<OAuth2AccessTokenDO> siblings = oauth2AccessTokenMapper.selectListByRefreshToken(accessTokenDO.getRefreshToken());
            if (CollUtil.isNotEmpty(siblings)) {
                for (OAuth2AccessTokenDO sibling : siblings) {
                    if (sibling.getId() != null) {
                        accessTokenIds.add(sibling.getId());
                    }
                    if (StrUtil.isNotBlank(sibling.getAccessToken())) {
                        tokenValues.add(sibling.getAccessToken());
                    }
                }
            }
        }
        if (accessTokenIds.size() == 1) {
            oauth2AccessTokenMapper.deleteById(accessTokenIds.iterator().next());
        } else if (!accessTokenIds.isEmpty()) {
            oauth2AccessTokenMapper.deleteByIds(accessTokenIds);
        }
        if (tokenValues.size() == 1) {
            String singleToken = tokenValues.iterator().next();
            runAfterCommitOrNow(() -> {
                oauth2AccessTokenRedisDAO.delete(singleToken);
                oauth2AccessTokenRedisDAO.deleteActive(singleToken);
            });
        } else if (!tokenValues.isEmpty()) {
            runAfterCommitOrNow(() -> oauth2AccessTokenRedisDAO.deleteList(tokenValues));
        }
    }

    /**
     * 移除指定用户的全部访问令牌与刷新令牌。
     *
     * @param userId 用户编号
     * @param userType 用户类型
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeAccessToken(Long userId, Integer userType) {
        if (UserTypeEnum.ADMIN.getValue().equals(userType) && userId != null && userId > 0) {
            // 统一按 system_users -> refresh_token -> access_token 顺序加锁，防止并发刷新或登录在吊销后重新写入孤儿令牌。
            adminUserService.lockAndGetUser(userId);
        }
        oauth2RefreshTokenMapper.deleteByUserIdAndUserType(userId, userType);
        List<OAuth2AccessTokenDO> accessTokens = oauth2AccessTokenMapper.selectListByUserIdAndUserType(userId, userType);
        if (CollUtil.isNotEmpty(accessTokens)) {
            oauth2AccessTokenMapper.deleteByIds(convertSet(accessTokens, OAuth2AccessTokenDO::getId));
            Set<String> tokenValues = convertSet(accessTokens, OAuth2AccessTokenDO::getAccessToken);
            runAfterCommitOrNow(() -> oauth2AccessTokenRedisDAO.deleteList(tokenValues));
        }
    }

    /**
     * 按调用者管理平台分页查询在线访问令牌，并将平台隔离与 {@code system_users} 数据权限下推至数据库执行。
     *
     * @param reqVO 分页条件
     * @param operatorPlatformType 操作者所属管理平台类型
     * @return 过滤后的在线令牌分页
     */
    @Override
    public PageResult<OAuth2AccessTokenDO> getAccessTokenPage(OAuth2AccessTokenPageReqVO reqVO, String operatorPlatformType) {
        return oauth2AccessTokenMapper.selectPageByPlatform(reqVO, AdminPlatformTypeEnum.defaultType(operatorPlatformType));
    }

    /**
     * 对管理员账号加排他行锁并校验其仍处于启用状态。
     */
    private AdminUserDO lockAndRequireEnabledAdminUser(Long userId, Integer userType) {
        if (!UserTypeEnum.ADMIN.getValue().equals(userType) || userId == null || userId <= 0) {
            return null;
        }
        AdminUserDO user = adminUserService.lockAndGetUser(userId);
        if (user == null || !CommonStatusEnum.ENABLE.getStatus().equals(user.getStatus())) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
        }
        return user;
    }

    /**
     * 创建 OAuth2 访问令牌，在事务提交释放行锁前预写入 Redis 活动标记并注册回滚清理回调，消除并发刷新时的短暂 401 窗口。
     */
    private OAuth2AccessTokenDO createOAuth2AccessToken(OAuth2RefreshTokenDO refreshTokenDO,
                                                        OAuth2ClientDO clientDO,
                                                        AdminUserDO lockedUser) {
        OAuth2AccessTokenDO accessTokenDO = new OAuth2AccessTokenDO();
        accessTokenDO.setAccessToken(generateAccessToken());
        accessTokenDO.setUserId(refreshTokenDO.getUserId());
        accessTokenDO.setUserType(refreshTokenDO.getUserType());
        accessTokenDO.setUserInfo(buildUserInfo(refreshTokenDO.getUserId(), refreshTokenDO.getUserType(), lockedUser));
        accessTokenDO.setClientId(clientDO.getClientId());
        accessTokenDO.setScopes(refreshTokenDO.getScopes());
        accessTokenDO.setRefreshToken(refreshTokenDO.getRefreshToken());
        accessTokenDO.setExpiresTime(LocalDateTime.now().plusSeconds(clientDO.getAccessTokenValiditySeconds()));
        oauth2AccessTokenMapper.insert(accessTokenDO);
        markActiveWithRollbackCleanup(accessTokenDO);
        return accessTokenDO;
    }

    /**
     * 立即写入新令牌的活动标记；若当前处于事务中且最终回滚，则清理预写入的活动标记。
     */
    private void markActiveWithRollbackCleanup(OAuth2AccessTokenDO accessTokenDO) {
        markActive(accessTokenDO);
        if (!isIdleCheckEnabled() || !isInternalSession(accessTokenDO.getClientId())) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            String tokenValue = accessTokenDO.getAccessToken();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        try {
                            oauth2AccessTokenRedisDAO.deleteActive(tokenValue);
                        } catch (RuntimeException ex) {
                            log.warn("[markActiveWithRollbackCleanup][回滚清理活动标记失败: {}]", ex.getClass().getSimpleName());
                        }
                    }
                }
            });
        }
    }

    /**
     * 创建OAuth2Refresh令牌。
     */
    private OAuth2RefreshTokenDO createOAuth2RefreshToken(Long userId, Integer userType, OAuth2ClientDO clientDO, List<String> scopes) {
        OAuth2RefreshTokenDO refreshToken = new OAuth2RefreshTokenDO();
        refreshToken.setRefreshToken(generateRefreshToken());
        refreshToken.setUserId(userId);
        refreshToken.setUserType(userType);
        refreshToken.setClientId(clientDO.getClientId());
        refreshToken.setScopes(scopes);
        refreshToken.setExpiresTime(LocalDateTime.now().plusSeconds(clientDO.getRefreshTokenValiditySeconds()));
        oauth2RefreshTokenMapper.insert(refreshToken);
        return refreshToken;
    }

    /**
     * 加载用户信息，方便 {@link com.basicframework.framework.security.core.LoginUser} 获取到昵称、部门等信息
     *
     * @param userId 用户编号
     * @param userType 用户类型
     * @param lockedUser 已锁定的管理员用户（可为空）
     * @return 用户信息
     */
    private Map<String, String> buildUserInfo(Long userId, Integer userType, AdminUserDO lockedUser) {
        if (userId == null || userId <= 0) {
            return Collections.emptyMap();
        }
        if (userType.equals(UserTypeEnum.ADMIN.getValue())) {
            AdminUserDO user = lockedUser != null ? lockedUser : adminUserService.getUser(userId);
            if (user == null) {
                throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已失效，请重新登录");
            }
            return MapUtil.builder(LoginUser.INFO_KEY_NICKNAME, user.getNickname())
                    .put(LoginUser.INFO_KEY_DEPT_ID, user.getDeptId() != null ? user.getDeptId().toString() : null).build();
        } else if (userType.equals(UserTypeEnum.MEMBER.getValue())) {
            // 注意：目前 Member 暂时不读取，可以按需实现
            return Collections.emptyMap();
        }
        throw exception0(GlobalErrorCodeConstants.BAD_REQUEST.getCode(), "用户类型不正确");
    }

    /**
     * 使用密码学安全随机数生成器签发 128 位十六进制访问令牌。
     *
     * @return 32 位小写十六进制令牌
     */
    private static String generateAccessToken() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * 使用密码学安全随机数生成器签发 128 位十六进制刷新令牌。
     *
     * @return 32 位小写十六进制令牌
     */
    private static String generateRefreshToken() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * 若当前存在活动 Spring 事务则延迟到事务成功提交后执行 Redis 同步，否则立即执行。
     *
     * @param action Redis 同步动作
     */
    private static void runAfterCommitOrNow(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                /** 事务提交后执行外部缓存同步。 */
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
            return;
        }
        action.run();
    }

    /**
     * 解析令牌所属客户端；内部会话客户端使用代码内置配置，其余客户端仍走持久化校验。
     *
     * @param clientId 客户端编号
     * @return 客户端配置
     */
    private OAuth2ClientDO resolveClient(String clientId) {
        if (OAuth2ClientConstants.CLIENT_ID_SYSTEM.equals(clientId)) {
            return oauth2ClientService.getSystemClient();
        }
        return oauth2ClientService.validOAuthClientFromCache(clientId);
    }

    /**
     * 记录管理后台访问令牌的一次有效活动，并重置空闲计时。
     *
     * <p>空闲超时只作用于内部会话客户端；开放接口客户端继续使用各自登记的有效期，
     * 不因后台会话配置提前失效。</p>
     *
     * @param accessTokenDO 访问令牌
     */
    private void markActive(OAuth2AccessTokenDO accessTokenDO) {
        if (!isIdleCheckEnabled() || !isInternalSession(accessTokenDO.getClientId())) {
            return;
        }
        try {
            oauth2AccessTokenRedisDAO.setActive(accessTokenDO.getAccessToken(), idleTimeout());
        } catch (RuntimeException ex) {
            // 令牌已经创建成功，活动标记写入失败不能回滚登录；Redis 不可用时后续校验会失败关闭。
            log.error("[markActive][访问令牌活动标记写入失败: {}]", ex.getClass().getSimpleName());
        }
    }

    /**
     * 校验管理后台访问令牌是否仍在空闲窗口内，并顺延活动时间。
     *
     * <p>Redis 不可用时按失败关闭处理，避免空闲超时在依赖故障期间静默失效。</p>
     *
     * @param accessTokenDO 访问令牌
     */
    private void assertAccessTokenActive(OAuth2AccessTokenDO accessTokenDO) {
        if (!isIdleCheckEnabled() || !isInternalSession(accessTokenDO.getClientId())) {
            return;
        }
        try {
            if (!oauth2AccessTokenRedisDAO.refreshActive(accessTokenDO.getAccessToken(), idleTimeout())) {
                throw sessionIdleTimeout();
            }
        } catch (ServiceException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.error("[assertAccessTokenActive][空闲校验不可用: {}]", ex.getClass().getSimpleName());
            throw sessionIdleTimeout();
        }
    }

    /**
     * 刷新令牌前校验旧访问令牌是否仍有活动记录，防止空闲会话通过刷新继续续期。
     *
     * @param refreshTokenDO 刷新令牌
     * @param accessTokens 该刷新令牌关联的访问令牌
     */
    private void assertSessionActive(OAuth2RefreshTokenDO refreshTokenDO,
                                     List<OAuth2AccessTokenDO> accessTokens) {
        if (!isIdleCheckEnabled() || !isInternalSession(refreshTokenDO.getClientId())) {
            return;
        }
        try {
            boolean active = CollUtil.isNotEmpty(accessTokens) && accessTokens.stream()
                    .anyMatch(token -> oauth2AccessTokenRedisDAO.isActive(token.getAccessToken()));
            if (!active) {
                throw sessionIdleTimeout();
            }
        } catch (ServiceException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.error("[assertSessionActive][刷新令牌空闲校验不可用: {}]", ex.getClass().getSimpleName());
            throw sessionIdleTimeout();
        }
    }

    /**
     * 判断客户端是否为管理后台内部会话客户端。
     *
     * @param clientId 客户端编号
     * @return 内部会话返回 true
     */
    private boolean isInternalSession(String clientId) {
        return OAuth2ClientConstants.CLIENT_ID_SYSTEM.equals(clientId);
    }

    /**
     * 判断是否为已停用的历史默认客户端。
     *
     * @param clientId 客户端编号
     * @return 历史默认客户端返回 true
     */
    private boolean isLegacyDefaultClient(String clientId) {
        return OAuth2ClientConstants.CLIENT_ID_LEGACY_DEFAULT.equals(clientId);
    }

    /**
     * 判断是否启用会话空闲校验。
     *
     * @return 启用返回 true
     */
    private boolean isIdleCheckEnabled() {
        return idleTimeout() != null && !idleTimeout().isZero() && !idleTimeout().isNegative();
    }

    /**
     * 读取会话空闲超时配置。
     *
     * @return 空闲超时
     */
    private Duration idleTimeout() {
        return securityProperties.getSession().getIdleTimeout();
    }

    /**
     * 构造空闲超时错误，使用 401 让前端触发重新认证而不是普通业务提示。
     *
     * @return 未抛出的服务异常
     */
    private ServiceException sessionIdleTimeout() {
        return exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "登录已超时，请重新登录");
    }

}
