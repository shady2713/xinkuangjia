package com.basicframework.module.system.service.oauth2;

import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.module.system.controller.admin.oauth2.vo.token.OAuth2AccessTokenPageReqVO;
import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2AccessTokenDO;

import java.util.Collection;
import java.util.List;

/**
 * OAuth2 令牌服务接口。
 * <p>
 * 提供访问令牌、刷新令牌的签发、校验、刷新、撤销和分页查询能力。
 *
 * @author shady
 */
public interface OAuth2TokenService {

    /**
     * 创建访问令牌。
     * <p>
     * 创建访问令牌时会同步创建刷新令牌。
     *
     * @param userId   用户编号
     * @param userType 用户类型
     * @param clientId 客户端标识
     * @param scopes   授权范围
     * @return 访问令牌信息
     */
    OAuth2AccessTokenDO createAccessToken(Long userId, Integer userType, String clientId, List<String> scopes);

    /**
     * 创建访问令牌，并在用户排他行锁内复核预期密码哈希未发生并发变更。
     *
     * @param userId               用户编号
     * @param userType             用户类型
     * @param clientId             客户端标识
     * @param scopes               授权范围
     * @param expectedPasswordHash 登录校验阶段已验证的密码哈希；为空时跳过密码一致性复核（如短信登录）
     * @return 访问令牌信息
     */
    default OAuth2AccessTokenDO createAccessToken(Long userId, Integer userType, String clientId,
                                                  List<String> scopes, String expectedPasswordHash) {
        return createAccessToken(userId, userType, clientId, scopes);
    }

    /**
     * 为 {@code client_credentials} 模式创建访问令牌，遵循 RFC 6749 第 4.4.3 节不签发刷新令牌。
     *
     * @param clientId 客户端标识
     * @param scopes   授权范围
     * @return 访问令牌信息（{@code refreshToken} 为空串）
     */
    default OAuth2AccessTokenDO createClientAccessToken(String clientId, List<String> scopes) {
        return createAccessToken(0L, 0, clientId, scopes);
    }

    /**
     * 使用刷新令牌换取新的访问令牌。
     *
     * @param refreshToken 刷新令牌
     * @param clientId     客户端标识
     * @return 新访问令牌信息
     */
    OAuth2AccessTokenDO refreshAccessToken(String refreshToken, String clientId);

    /**
     * 获取访问令牌。
     *
     * @param accessToken 访问令牌
     * @return 访问令牌信息
     */
    OAuth2AccessTokenDO getAccessToken(String accessToken);

    /**
     * 校验访问令牌是否有效。
     *
     * @param accessToken 访问令牌
     * @return 有效访问令牌信息
     */
    OAuth2AccessTokenDO checkAccessToken(String accessToken);

    /**
     * 移除访问令牌并同步移除关联刷新令牌。
     *
     * @param accessToken 访问令牌
     * @return 被移除的访问令牌信息
     */
    OAuth2AccessTokenDO removeAccessToken(String accessToken);

    /**
     * 按令牌记录主键及调用者所属管理平台移除访问令牌，防止跨平台下线其他平台管理员会话。
     *
     * @param id 令牌记录编号
     * @param operatorPlatformType 操作者所属管理平台类型
     * @return 被移除的访问令牌信息；不存在时返回 null
     */
    OAuth2AccessTokenDO removeAccessTokenById(Long id, String operatorPlatformType);

    /**
     * 按令牌记录主键集合在单一事务内原子校验并批量吊销访问令牌。
     *
     * @param ids 令牌记录编号集合
     * @param operatorPlatformType 操作者所属管理平台类型
     * @return 实际被移除的访问令牌列表
     */
    List<OAuth2AccessTokenDO> removeAccessTokenByIds(Collection<Long> ids, String operatorPlatformType);

    /**
     * 移除指定用户的访问令牌和关联刷新令牌。
     *
     * @param userId   用户编号
     * @param userType 用户类型
     */
    void removeAccessToken(Long userId, Integer userType);

    /**
     * 按调用者所属管理平台隔离分页查询在线访问令牌。
     *
     * @param reqVO 查询参数
     * @param operatorPlatformType 操作者所属管理平台类型
     * @return 当前管理平台可见的访问令牌分页结果
     */
    PageResult<OAuth2AccessTokenDO> getAccessTokenPage(OAuth2AccessTokenPageReqVO reqVO, String operatorPlatformType);

}
