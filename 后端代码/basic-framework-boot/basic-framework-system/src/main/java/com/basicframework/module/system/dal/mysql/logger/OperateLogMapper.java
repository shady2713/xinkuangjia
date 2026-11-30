package com.basicframework.module.system.dal.mysql.logger;

import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.mybatis.core.mapper.BaseMapperX;
import com.basicframework.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.basicframework.module.system.controller.admin.logger.vo.operatelog.OperateLogPageReqVO;
import com.basicframework.module.system.dal.dataobject.logger.OperateLogDO;
import com.basicframework.module.system.enums.common.AdminPlatformTypeEnum;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * OperateLogMapper 数据访问接口，负责持久化查询与写入。
 *
 * @author shady
 */
@Mapper
public interface OperateLogMapper extends BaseMapperX<OperateLogDO> {

    /**
     * 查询分页数据。
     *
     * @param pageReqDTO 分页数据ReqDTO参数
     * @return 查询结果
     */
    default PageResult<OperateLogDO> selectPage(OperateLogPageReqVO pageReqDTO) {
        return selectPage(pageReqDTO, buildBaseQuery(pageReqDTO));
    }

    /**
     * 按操作者管理平台及部门数据权限分页查询操作日志。
     *
     * @param pageReqDTO 分页条件
     * @param operatorPlatformType 操作者管理平台类型
     * @param includeUnattributed 是否允许查看系统内部任务（user_id 为空或 0）的操作日志，仅全范围 super_admin 可见
     * @return 过滤后的操作日志分页
     */
    default PageResult<OperateLogDO> selectPageByPlatform(OperateLogPageReqVO pageReqDTO,
                                                          String operatorPlatformType,
                                                          boolean includeUnattributed) {
        LambdaQueryWrapperX<OperateLogDO> query = buildBaseQuery(pageReqDTO);
        applyPlatformFilter(query, operatorPlatformType, includeUnattributed);
        return selectPage(pageReqDTO, query);
    }

    /**
     * 按操作者管理平台及部门数据权限查询单条操作日志。
     *
     * @param id 操作日志编号
     * @param operatorPlatformType 操作者管理平台类型
     * @param includeUnattributed 是否允许查看系统内部任务（user_id 为空或 0）的操作日志
     * @return 符合可见性边界的操作日志；不可见或不存在时返回 null
     */
    default OperateLogDO selectByIdByPlatform(Long id,
                                              String operatorPlatformType,
                                              boolean includeUnattributed) {
        LambdaQueryWrapperX<OperateLogDO> query = new LambdaQueryWrapperX<OperateLogDO>()
                .eq(OperateLogDO::getId, id);
        applyPlatformFilter(query, operatorPlatformType, includeUnattributed);
        return selectOne(query);
    }

    private static LambdaQueryWrapperX<OperateLogDO> buildBaseQuery(OperateLogPageReqVO pageReqDTO) {
        return new LambdaQueryWrapperX<OperateLogDO>()
                .eqIfPresent(OperateLogDO::getUserId, pageReqDTO.getUserId())
                .eqIfPresent(OperateLogDO::getBizId, pageReqDTO.getBizId())
                .likeIfPresent(OperateLogDO::getType, pageReqDTO.getType())
                .likeIfPresent(OperateLogDO::getSubType, pageReqDTO.getSubType())
                .likeIfPresent(OperateLogDO::getAction, pageReqDTO.getAction())
                .betweenIfPresent(OperateLogDO::getCreateTime, pageReqDTO.getCreateTime())
                .orderByDesc(OperateLogDO::getId);
    }

    /**
     * 历史审计归属过滤：按保留的 system_users 行（含已软删用户）判定平台与部门数据权限，
     * 不再要求归属用户处于未删除状态；日志自身的逻辑删除仍由 MyBatis-Plus 全局逻辑删除生效。
     */
    private static void applyPlatformFilter(LambdaQueryWrapperX<OperateLogDO> query,
                                            String operatorPlatformType,
                                            boolean includeUnattributed) {
        String normalizedPlatform = AdminPlatformTypeEnum.defaultType(operatorPlatformType);
        if (AdminPlatformTypeEnum.BUSINESS_ADMIN.getType().equals(normalizedPlatform)) {
            query.apply("EXISTS (SELECT 1 FROM system_users u WHERE u.id = system_operate_log.user_id"
                            + " AND (u.user_type = {0} OR u.user_type IS NULL OR u.user_type = {1}))",
                    normalizedPlatform, "");
        } else if (includeUnattributed) {
            query.apply("(system_operate_log.user_id IS NULL OR system_operate_log.user_id = 0"
                            + " OR EXISTS (SELECT 1 FROM system_users u WHERE u.id = system_operate_log.user_id"
                            + " AND u.user_type = {0}))",
                    normalizedPlatform);
        } else {
            query.apply("EXISTS (SELECT 1 FROM system_users u WHERE u.id = system_operate_log.user_id"
                            + " AND u.user_type = {0})",
                    normalizedPlatform);
        }
    }

    /**
     * 按日聚合指定平台用户在起始时间之后的操作日志统计（数据库侧 GROUP BY，避免全量加载明细）。
     *
     * @param platformType 目标平台类型
     * @param businessPlatform 是否为业务管理平台（兼容历史空平台用户）
     * @param startTime 起始创建时间（含）
     * @return 按日聚合统计列表
     */
    @Select("""
            <script>
            SELECT CAST(l.create_time AS DATE) AS stat_date,
                   COUNT(1) AS total_count
            FROM system_operate_log l
            INNER JOIN system_users u ON u.id = l.user_id
            WHERE l.deleted = 0
              AND l.create_time &gt;= #{startTime}
              <choose>
                <when test="businessPlatform">
                  AND (u.user_type = #{platformType} OR u.user_type IS NULL OR u.user_type = '')
                </when>
                <otherwise>
                  AND u.user_type = #{platformType}
                </otherwise>
              </choose>
            GROUP BY CAST(l.create_time AS DATE)
            </script>
            """)
    List<DailyOperateStat> selectDailyStatsByPlatform(@Param("platformType") String platformType,
                                                      @Param("businessPlatform") boolean businessPlatform,
                                                      @Param("startTime") LocalDateTime startTime);

    /**
     * 查询指定平台用户在起始时间之后的最近操作明细（限制条数）。
     *
     * @param platformType 目标平台类型
     * @param businessPlatform 是否为业务管理平台（兼容历史空平台用户）
     * @param startTime 起始创建时间（含）
     * @param limit 最大返回条数
     * @return 最近操作日志列表
     */
    @Select("""
            <script>
            SELECT l.id, l.type, l.sub_type, l.action, l.create_time
            FROM system_operate_log l
            INNER JOIN system_users u ON u.id = l.user_id
            WHERE l.deleted = 0
              AND l.create_time &gt;= #{startTime}
              <choose>
                <when test="businessPlatform">
                  AND (u.user_type = #{platformType} OR u.user_type IS NULL OR u.user_type = '')
                </when>
                <otherwise>
                  AND u.user_type = #{platformType}
                </otherwise>
              </choose>
            ORDER BY l.id DESC
            LIMIT #{limit}
            </script>
            """)
    List<OperateLogDO> selectRecentByPlatform(@Param("platformType") String platformType,
                                              @Param("businessPlatform") boolean businessPlatform,
                                              @Param("startTime") LocalDateTime startTime,
                                              @Param("limit") int limit);

    /**
     * 操作日志按日聚合统计投影。
     */
    @Data
    class DailyOperateStat {
        private LocalDate statDate;
        private Long totalCount;
    }

}
