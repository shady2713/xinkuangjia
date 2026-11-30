package com.basicframework.framework.mybatis.core.mapper;

import cn.hutool.core.collection.CollUtil;
import com.basicframework.framework.common.pojo.PageParam;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.common.pojo.SortingField;
import com.basicframework.framework.mybatis.core.util.JdbcUtils;
import com.basicframework.framework.mybatis.core.util.MyBatisUtils;
import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.toolkit.Db;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/**
 * 在 MyBatis Plus 的 {@link BaseMapper} 基础上拓展常用分页、条件查询与批量操作方法。
 *
 * @author shady
 */
public interface BaseMapperX<T> extends BaseMapper<T> {

    /**
     * 查询分页数据。
     *
     * <p>排序取自分页参数中的 {@code sortingFields}。未传时不追加排序。</p>
     *
     * @param pageParam 分页参数，可携带排序字段
     * @param queryWrapper 查询条件
     * @return 分页结果
     */
    default PageResult<T> selectPage(PageParam pageParam, @Param("ew") Wrapper<T> queryWrapper) {
        return selectPage(pageParam, pageParam.getSortingFields(), queryWrapper);
    }

    /**
     * 查询分页数据。
     *
     * @param pageParam 分页数据Param参数
     * @param sortingFields sortingFields参数
     * @param queryWrapper queryWrapper参数
     * @return 查询结果
     */
    default PageResult<T> selectPage(PageParam pageParam, Collection<SortingField> sortingFields, @Param("ew") Wrapper<T> queryWrapper) {
        java.util.Set<String> allowedSortColumns = resolveAllowedSortColumns(queryWrapper);
        // 特殊：不分页模式也受全局分页上限约束（10,000 条），避免无界全表加载引发 OOM。
        if (PageParam.PAGE_SIZE_NONE.equals(pageParam.getPageSize())) {
            PageParam bounded = new PageParam();
            bounded.setPageNo(1);
            bounded.setPageSize(10_000);
            IPage<T> mpPage = MyBatisUtils.buildPage(bounded, sortingFields, allowedSortColumns);
            selectPage(mpPage, queryWrapper);
            return new PageResult<>(mpPage.getRecords(), mpPage.getTotal());
        }

        // MyBatis Plus 查询
        IPage<T> mpPage = MyBatisUtils.buildPage(pageParam, sortingFields, allowedSortColumns);
        selectPage(mpPage, queryWrapper);
        // 转换返回
        return new PageResult<>(mpPage.getRecords(), mpPage.getTotal());
    }

    /**
     * 解析当前实体映射的合法数据库列名集合，供排序字段白名单校验使用。
     */
    private java.util.Set<String> resolveAllowedSortColumns(Wrapper<T> queryWrapper) {
        Class<?> entityClass = queryWrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw
                ? aw.getEntityClass() : null;
        if (entityClass == null) {
            entityClass = org.springframework.core.ResolvableType.forClass(getClass())
                    .as(BaseMapper.class)
                    .getGeneric(0)
                    .resolve();
        }
        if (entityClass == null) {
            return java.util.Collections.emptySet();
        }
        com.baomidou.mybatisplus.core.metadata.TableInfo tableInfo =
                com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(entityClass);
        if (tableInfo == null) {
            return java.util.Collections.emptySet();
        }
        java.util.Set<String> columns = new java.util.HashSet<>();
        if (tableInfo.getKeyColumn() != null) {
            columns.add(tableInfo.getKeyColumn().toLowerCase(java.util.Locale.ROOT));
        }
        tableInfo.getFieldList().forEach(field -> {
            if (field.getColumn() != null) {
                columns.add(field.getColumn().toLowerCase(java.util.Locale.ROOT));
            }
        });
        return columns;
    }

    /**
     * 查询单条。
     *
     * @param field field参数
     * @param value 输入值
     * @return 查询结果
     */
    default T selectOne(String field, Object value) {
        return selectOne(new QueryWrapper<T>().eq(field, value));
    }

    /**
     * 查询单条。
     *
     * @param field field参数
     * @param value 输入值
     * @return 查询结果
     */
    default T selectOne(SFunction<T, ?> field, Object value) {
        return selectOne(new LambdaQueryWrapper<T>().eq(field, value));
    }

    /**
     * 查询单条。
     *
     * @param field1 field1参数
     * @param value1 值1参数
     * @param field2 field2参数
     * @param value2 值2参数
     * @return 查询结果
     */
    default T selectOne(String field1, Object value1, String field2, Object value2) {
        return selectOne(new QueryWrapper<T>().eq(field1, value1).eq(field2, value2));
    }

    /**
     * 查询单条。
     *
     * @param field1 field1参数
     * @param value1 值1参数
     * @param field2 field2参数
     * @param value2 值2参数
     * @return 查询结果
     */
    default T selectOne(SFunction<T, ?> field1, Object value1, SFunction<T, ?> field2, Object value2) {
        return selectOne(new LambdaQueryWrapper<T>().eq(field1, value1).eq(field2, value2));
    }

    /**
     * 查询单条。
     *
     * @param field1 field1参数
     * @param value1 值1参数
     * @param field2 field2参数
     * @param value2 值2参数
     * @param field3 field3参数
     * @param value3 值3参数
     * @return 查询结果
     */
    default T selectOne(SFunction<T, ?> field1, Object value1, SFunction<T, ?> field2, Object value2,
                        SFunction<T, ?> field3, Object value3) {
        return selectOne(new LambdaQueryWrapper<T>().eq(field1, value1).eq(field2, value2).eq(field3, value3));
    }

    /**
     * 获取满足条件的第 1 条记录
     *
     * 目的：解决并发场景下，插入多条记录后，使用 selectOne 会报错的问题
     *
     * @param field 字段名
     * @param value 字段值
     * @return 实体
     */
    default T selectFirstOne(SFunction<T, ?> field, Object value) {
        // 如果明确使用 MySQL 等场景，可以考虑使用 LIMIT 1 进行优化
        List<T> list = selectList(new LambdaQueryWrapper<T>().eq(field, value));
        return CollUtil.getFirst(list);
    }

    /**
     * 查询首条单条。
     *
     * @param field1 field1参数
     * @param value1 值1参数
     * @param field2 field2参数
     * @param value2 值2参数
     * @return 查询结果
     */
    default T selectFirstOne(SFunction<T, ?> field1, Object value1, SFunction<T, ?> field2, Object value2) {
        List<T> list = selectList(new LambdaQueryWrapper<T>().eq(field1, value1).eq(field2, value2));
        return CollUtil.getFirst(list);
    }

    /**
     * 查询首条单条。
     *
     * @param field1 field1参数
     * @param value1 值1参数
     * @param field2 field2参数
     * @param value2 值2参数
     * @param field3 field3参数
     * @param value3 值3参数
     * @return 查询结果
     */
    default T selectFirstOne(SFunction<T,?> field1, Object value1, SFunction<T,?> field2, Object value2,
                             SFunction<T,?> field3, Object value3) {
        List<T> list = selectList(new LambdaQueryWrapper<T>().eq(field1, value1).eq(field2, value2).eq(field3, value3));
        return CollUtil.getFirst(list);
    }


    /**
     * 查询数量。
     *
     * @return 统计数量
     */
    default Long selectCount() {
        return selectCount(new QueryWrapper<>());
    }

    /**
     * 查询数量。
     *
     * @param field field参数
     * @param value 输入值
     * @return 统计数量
     */
    default Long selectCount(String field, Object value) {
        return selectCount(new QueryWrapper<T>().eq(field, value));
    }

    /**
     * 查询数量。
     *
     * @param field field参数
     * @param value 输入值
     * @return 统计数量
     */
    default Long selectCount(SFunction<T, ?> field, Object value) {
        return selectCount(new LambdaQueryWrapper<T>().eq(field, value));
    }

    /**
     * 查询列表。
     *
     * @return 查询结果
     */
    default List<T> selectList() {
        return selectList(new QueryWrapper<>());
    }

    /**
     * 查询列表。
     *
     * @param field field参数
     * @param value 输入值
     * @return 查询结果
     */
    default List<T> selectList(String field, Object value) {
        return selectList(new QueryWrapper<T>().eq(field, value));
    }

    /**
     * 查询列表。
     *
     * @param field field参数
     * @param value 输入值
     * @return 查询结果
     */
    default List<T> selectList(SFunction<T, ?> field, Object value) {
        return selectList(new LambdaQueryWrapper<T>().eq(field, value));
    }

    /**
     * 查询列表。
     *
     * @param field field参数
     * @param values 输入值集合
     * @return 查询结果
     */
    default List<T> selectList(String field, Collection<?> values) {
        if (CollUtil.isEmpty(values)) {
            return CollUtil.newArrayList();
        }
        return selectList(new QueryWrapper<T>().in(field, values));
    }

    /**
     * 查询列表。
     *
     * @param field field参数
     * @param values 输入值集合
     * @return 查询结果
     */
    default List<T> selectList(SFunction<T, ?> field, Collection<?> values) {
        if (CollUtil.isEmpty(values)) {
            return CollUtil.newArrayList();
        }
        return selectList(new LambdaQueryWrapper<T>().in(field, values));
    }

    /**
     * 查询列表。
     *
     * @param field1 field1参数
     * @param value1 值1参数
     * @param field2 field2参数
     * @param value2 值2参数
     * @return 查询结果
     */
    default List<T> selectList(SFunction<T, ?> field1, Object value1, SFunction<T, ?> field2, Object value2) {
        return selectList(new LambdaQueryWrapper<T>().eq(field1, value1).eq(field2, value2));
    }

    /**
     * 批量插入，适合大量数据插入
     *
     * @param entities 实体们
     */
    default Boolean insertBatch(Collection<T> entities) {
        // 特殊：SQL Server 批量插入后，获取 id 会报错，因此通过循环处理
        DbType dbType = JdbcUtils.getDbType();
        if (JdbcUtils.isSQLServer(dbType)) {
            entities.forEach(this::insert);
            return CollUtil.isNotEmpty(entities);
        }
        return Db.saveBatch(entities);
    }

    /**
     * 批量插入，适合大量数据插入
     *
     * @param entities 实体们
     * @param size     插入数量 Db.saveBatch 默认为 1000
     */
    default Boolean insertBatch(Collection<T> entities, int size) {
        // 特殊：SQL Server 批量插入后，获取 id 会报错，因此通过循环处理
        DbType dbType = JdbcUtils.getDbType();
        if (JdbcUtils.isSQLServer(dbType)) {
            entities.forEach(this::insert);
            return CollUtil.isNotEmpty(entities);
        }
        return Db.saveBatch(entities, size);
    }

    /**
     * 更新批量。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param update update参数
     * @return 操作结果
     */
    default int updateBatch(T update) {
        return update(update, new QueryWrapper<>());
    }

    /**
     * 更新批量。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param entities entities参数
     * @return 操作结果
     */
    default Boolean updateBatch(Collection<T> entities) {
        return Db.updateBatchById(entities);
    }

    /**
     * 更新批量。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param entities entities参数
     * @param size size参数
     * @return 操作结果
     */
    default Boolean updateBatch(Collection<T> entities, int size) {
        return Db.updateBatchById(entities, size);
    }

    /**
     * 删除指定数据。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param field field参数
     * @param value 输入值
     * @return 操作结果
     */
    default int delete(String field, String value) {
        return delete(new QueryWrapper<T>().eq(field, value));
    }

    /**
     * 删除指定数据。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param field field参数
     * @param value 输入值
     * @return 操作结果
     */
    default int delete(SFunction<T, ?> field, Object value) {
        return delete(new LambdaQueryWrapper<T>().eq(field, value));
    }

    /**
     * 删除批量。
     *
     * <p>该操作可能更新业务状态、持久化数据或外部资源。</p>
     *
     * @param field field参数
     * @param values 输入值集合
     * @return 操作结果
     */
    default int deleteBatch(SFunction<T, ?> field, Collection<?> values) {
        if (CollUtil.isEmpty(values)) {
            return 0;
        }
        return delete(new LambdaQueryWrapper<T>().in(field, values));
    }

}
