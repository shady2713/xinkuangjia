package com.basicframework.module.infra.dal.mysql.file;

import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.mybatis.core.mapper.BaseMapperX;
import com.basicframework.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.basicframework.module.infra.controller.admin.file.vo.file.FilePageReqVO;
import com.basicframework.module.infra.dal.dataobject.file.FileDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 文件操作 Mapper
 *
 * @author shady
 */
@Mapper
public interface FileMapper extends BaseMapperX<FileDO> {

    /**
     * 分页查询文件元数据。
     *
     * @param reqVO 分页查询条件
     * @return 文件分页结果
     */
    default PageResult<FileDO> selectPage(FilePageReqVO reqVO) {
        return selectPage(reqVO, buildBasePageQuery(reqVO));
    }

    /**
     * 按操作者所属管理平台及部门数据权限分页查询文件元数据。
     *
     * @param reqVO 分页查询条件
     * @param operatorPlatformType 操作者管理平台类型（{@code super_admin} / {@code business_admin}）
     * @param includeUnattributed 是否允许查看无创建人记录，仅全范围 super_admin 可见
     * @return 过滤后的文件分页结果
     */
    default PageResult<FileDO> selectPageByPlatform(FilePageReqVO reqVO,
                                                    String operatorPlatformType,
                                                    boolean includeUnattributed) {
        LambdaQueryWrapperX<FileDO> query = buildBasePageQuery(reqVO);
        // 上传人 ID 与 creator 精确十进制文本匹配：两侧均 CAST 为 CHAR(64)，MySQL 中结果统一采用连接字符集/排序规则，
        // 避免 Illegal mix of collations；显式长度避免 H2 中裸 AS CHAR 截断为单字符
        String ownerMatch = "CAST(u.id AS CHAR(64)) = CAST(infra_file.creator AS CHAR(64))";
        // 历史文件元数据按保留的 system_users 行（含已软删上传人）判定归属；文件自身逻辑删除仍由全局逻辑删除生效
        if ("super_admin".equals(operatorPlatformType)) {
            if (includeUnattributed) {
                query.apply("(infra_file.creator IS NULL OR infra_file.creator = {0}"
                                + " OR EXISTS (SELECT 1 FROM system_users u WHERE " + ownerMatch
                                + " AND u.user_type = {1}))",
                        "", "super_admin");
            } else {
                query.apply("EXISTS (SELECT 1 FROM system_users u WHERE " + ownerMatch
                                + " AND u.user_type = {0})",
                        "super_admin");
            }
        } else {
            query.apply("EXISTS (SELECT 1 FROM system_users u WHERE " + ownerMatch
                            + " AND (u.user_type = {0} OR u.user_type IS NULL OR u.user_type = {1}))",
                    "business_admin", "");
        }
        return selectPage(reqVO, query);
    }

    private static LambdaQueryWrapperX<FileDO> buildBasePageQuery(FilePageReqVO reqVO) {
        return new LambdaQueryWrapperX<FileDO>()
                .likeIfPresent(FileDO::getPath, reqVO.getPath())
                .likeIfPresent(FileDO::getType, reqVO.getType())
                .betweenIfPresent(FileDO::getCreateTime, reqVO.getCreateTime())
                .orderByDesc(FileDO::getId);
    }

    /**
     * 按对象路径查询未逻辑删除的最新文件记录，用于下载前校验文件仍处于有效状态。
     *
     * @param path 对象存储相对路径
     * @return 活跃文件元数据；不存在或已软删时返回 null
     */
    default FileDO selectByPath(String path) {
        return selectOne(new LambdaQueryWrapperX<FileDO>()
                .eq(FileDO::getPath, path)
                .orderByDesc(FileDO::getId)
                .last("LIMIT 1"));
    }

}
