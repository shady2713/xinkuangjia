package com.basicframework.module.system.dal.mysql.oauth2;

import com.basicframework.framework.mybatis.core.mapper.BaseMapperX;
import com.basicframework.framework.mybatis.core.query.LambdaQueryWrapperX;

import com.basicframework.module.system.dal.dataobject.oauth2.OAuth2RefreshTokenDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * OAuth2RefreshTokenMapper 数据访问接口，负责持久化查询与写入。
 *
 * @author shady
 */
@Mapper
public interface OAuth2RefreshTokenMapper extends BaseMapperX<OAuth2RefreshTokenDO> {

    /**
     * 删除By刷新令牌。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param refreshToken 刷新令牌参数
     * @return 操作结果
     */
    default int deleteByRefreshToken(String refreshToken) {
        return delete(new LambdaQueryWrapperX<OAuth2RefreshTokenDO>()
                .eq(OAuth2RefreshTokenDO::getRefreshToken, refreshToken));
    }

    /**
     * 删除指定用户的全部刷新令牌，用于改密、重置密码和删除用户后的统一吊销。
     *
     * @param userId 用户编号
     * @param userType 用户类型
     * @return 删除的记录数
     */
    default int deleteByUserIdAndUserType(Long userId, Integer userType) {
        return delete(new LambdaQueryWrapperX<OAuth2RefreshTokenDO>()
                .eq(OAuth2RefreshTokenDO::getUserId, userId)
                .eq(OAuth2RefreshTokenDO::getUserType, userType));
    }

    /**
     * 按刷新令牌无锁读取，用于在加锁前解析目标用户主键以遵循 system_users -> refresh_token 锁序。
     *
     * @param refreshToken 刷新令牌参数
     * @return 查询结果
     */
    default OAuth2RefreshTokenDO selectByRefreshTokenNoLock(String refreshToken) {
        return selectOne(OAuth2RefreshTokenDO::getRefreshToken, refreshToken);
    }

    /**
     * 按刷新令牌加行锁查询，串行化同一会话的并发令牌刷新，避免生成多个并存访问令牌。
     *
     * @param refreshToken 刷新令牌参数
     * @return 查询结果
     */
    default OAuth2RefreshTokenDO selectByRefreshToken(String refreshToken) {
        return selectOne(new LambdaQueryWrapperX<OAuth2RefreshTokenDO>()
                .eq(OAuth2RefreshTokenDO::getRefreshToken, refreshToken)
                .last("FOR UPDATE"));
    }

}
