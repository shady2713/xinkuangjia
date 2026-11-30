package com.basicframework.framework.mybatis.core.util;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.func.Func1;
import cn.hutool.core.lang.func.LambdaUtil;
import cn.hutool.core.util.StrUtil;
import com.basicframework.framework.common.pojo.PageParam;
import com.basicframework.framework.common.pojo.SortingField;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.core.toolkit.StringPool;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * MyBatis 工具类
 * @author shady
 */
public class MyBatisUtils {

    private static final String MYSQL_ESCAPE_CHARACTER = "`";

    /**
     * 构建分页数据。
     *
     * @param pageParam 分页数据Param参数
     * @return 构建结果
     */
    public static <T> Page<T> buildPage(PageParam pageParam) {
        return buildPage(pageParam, null);
    }

    /** 严禁参与外部排序的敏感或内部持久化列名。 */
    private static final java.util.Set<String> FORBIDDEN_SORT_COLUMNS = java.util.Set.of(
            "password", "secret", "access_token", "refresh_token", "deleted", "deleted_tag"
    );

    /**
     * 构建分页对象（带允许排序列白名单校验，防止传入非法列名触发 500 或对敏感列排序泄露）。
     *
     * @param pageParam      分页参数
     * @param sortingFields  排序字段集合
     * @param allowedColumns 允许排序的数据库列名白名单；为空时仅应用标识符与敏感列黑名单校验
     * @return MyBatis-Plus 分页对象
     */
    public static <T> Page<T> buildPage(PageParam pageParam, Collection<SortingField> sortingFields,
                                        java.util.Set<String> allowedColumns) {
        // 页码 + 数量
        Page<T> page = new Page<>(pageParam.getPageNo(), pageParam.getPageSize());
        page.setOptimizeJoinOfCountSql(false); // 关联 issue：https://example.com/external/basicframework/basic_framework-cloud/issues/ID2QLL
        // 排序字段
        if (CollUtil.isNotEmpty(sortingFields)) {
            for (SortingField sortingField : sortingFields) {
                String column = validateAndResolveSortColumn(sortingField, allowedColumns);
                page.addOrder(new OrderItem().setAsc(SortingField.ORDER_ASC.equals(sortingField.getOrder()))
                        .setColumn(column));
            }
        }
        return page;
    }

    /**
     * 构建分页数据。
     *
     * @param pageParam 分页数据Param参数
     * @param sortingFields sortingFields参数
     * @return 构建结果
     */
    public static <T> Page<T> buildPage(PageParam pageParam, Collection<SortingField> sortingFields) {
        return buildPage(pageParam, sortingFields, null);
    }

    /**
     * 新增Order。
     *
     * @param wrapper wrapper参数
     * @param sortingFields sortingFields参数
     */
    public static <T> void addOrder(Wrapper<T> wrapper, Collection<SortingField> sortingFields) {
        addOrder(wrapper, sortingFields, null);
    }

    /**
     * 为查询条件追加白名单校验后的排序项；避免通过 {@code last("ORDER BY ...")} 与既有 {@code ORDER BY} 子句冲突。
     *
     * @param wrapper        查询条件包装器
     * @param sortingFields  排序字段集合
     * @param allowedColumns 允许排序的数据库列名白名单
     */
    @SuppressWarnings("PatternVariableCanBeUsed")
    public static <T> void addOrder(Wrapper<T> wrapper, Collection<SortingField> sortingFields,
                                    java.util.Set<String> allowedColumns) {
        if (CollUtil.isEmpty(sortingFields)) {
            return;
        }
        if (wrapper instanceof QueryWrapper<T>) {
            QueryWrapper<T> query = (QueryWrapper<T>) wrapper;
            for (SortingField sortingField : sortingFields) {
                String column = validateAndResolveSortColumn(sortingField, allowedColumns);
                query.orderBy(true, SortingField.ORDER_ASC.equals(sortingField.getOrder()), column);
            }
        } else if (wrapper instanceof LambdaQueryWrapper<T>) {
            LambdaQueryWrapper<T> lambdaQuery = (LambdaQueryWrapper<T>) wrapper;
            String existingSql = lambdaQuery.getSqlSegment();
            boolean hasOrderBy = existingSql != null
                    && existingSql.toUpperCase(java.util.Locale.ROOT).contains("ORDER BY");
            StringBuilder orderBy = new StringBuilder();
            for (SortingField sortingField : sortingFields) {
                String column = validateAndResolveSortColumn(sortingField, allowedColumns);
                if (StrUtil.isNotEmpty(orderBy)) {
                    orderBy.append(", ");
                }
                orderBy.append(column)
                       .append(" ")
                       .append(SortingField.ORDER_ASC.equalsIgnoreCase(sortingField.getOrder()) ? "ASC" : "DESC");
            }
            lambdaQuery.last((hasOrderBy ? ", " : "ORDER BY ") + orderBy);
        } else {
            throw new IllegalArgumentException("Unsupported wrapper type: " + wrapper.getClass().getName());
        }
    }

    /**
     * 校验排序字段格式、敏感列黑名单与实体列白名单，防止 SQL 注入、无效列 500 报错与敏感列排序泄露。
     *
     * @param sortingField   排序字段
     * @param allowedColumns 实体允许排序的列名集合（可选）
     * @return 校验通过的下划线数据库列名
     */
    private static String validateAndResolveSortColumn(SortingField sortingField,
                                                       java.util.Set<String> allowedColumns) {
        if (sortingField == null || !SortingField.isValidField(sortingField.getField())) {
            throw new IllegalArgumentException("Invalid sorting field: "
                    + (sortingField != null ? sortingField.getField() : null));
        }
        if (!SortingField.isValidOrder(sortingField.getOrder())) {
            throw new IllegalArgumentException("Invalid sorting order: " + sortingField.getOrder());
        }
        String column = StrUtil.toUnderlineCase(sortingField.getField()).toLowerCase(java.util.Locale.ROOT);
        if (FORBIDDEN_SORT_COLUMNS.contains(column)
                || (allowedColumns != null && !allowedColumns.isEmpty() && !allowedColumns.contains(column))) {
            throw new com.basicframework.framework.common.exception.ServiceException(
                    com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST.getCode(),
                    "不支持的排序字段");
        }
        return column;
    }

    /**
     * 将拦截器添加到链中
     * 由于 MybatisPlusInterceptor 不支持添加拦截器，所以只能全量设置
     *
     * @param interceptor 链
     * @param inner       拦截器
     * @param index       位置
     */
    public static void addInterceptor(MybatisPlusInterceptor interceptor, InnerInterceptor inner, int index) {
        List<InnerInterceptor> inners = new ArrayList<>(interceptor.getInterceptors());
        inners.add(index, inner);
        interceptor.setInterceptors(inners);
    }

    /**
     * 获得 Table 对应的表名
     * <p>
     * 兼容 MySQL 转义表名 `t_xxx`
     *
     * @param table 表
     * @return 去除转移字符后的表名
     */
    public static String getTableName(Table table) {
        String tableName = table.getName();
        if (tableName.startsWith(MYSQL_ESCAPE_CHARACTER) && tableName.endsWith(MYSQL_ESCAPE_CHARACTER)) {
            tableName = tableName.substring(1, tableName.length() - 1);
        }
        return tableName;
    }

    /**
     * 构建 Column 对象
     *
     * @param tableName  表名
     * @param tableAlias 别名
     * @param column     字段名
     * @return Column 对象
     */
    public static Column buildColumn(String tableName, Alias tableAlias, String column) {
        if (tableAlias != null) {
            tableName = tableAlias.getName();
        }
        return new Column(tableName + StringPool.DOT + column);
    }

    /**
     * 将驼峰命名转换为下划线命名
     *
     * @param func 字段名函数(驼峰命名)
     * @return 字段名(下划线命名)
     */
    public static <T> String toUnderlineCase(Func1<T, ?> func) {
        String fieldName = LambdaUtil.getFieldName(func);
        return StrUtil.toUnderlineCase(fieldName);
    }

}
