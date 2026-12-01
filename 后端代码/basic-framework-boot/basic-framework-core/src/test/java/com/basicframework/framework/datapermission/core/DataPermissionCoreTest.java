package com.basicframework.framework.datapermission.core;

import com.basicframework.framework.common.biz.system.permission.PermissionCommonApi;
import com.basicframework.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import com.basicframework.framework.common.enums.UserTypeEnum;
import com.basicframework.framework.datapermission.core.annotation.DataPermission;
import com.basicframework.framework.datapermission.core.aop.DataPermissionContextHolder;
import com.basicframework.framework.datapermission.core.db.DataPermissionRuleHandler;
import com.basicframework.framework.datapermission.core.rule.DataPermissionRule;
import com.basicframework.framework.datapermission.core.rule.DataPermissionRuleFactoryImpl;
import com.basicframework.framework.datapermission.core.rule.dept.DeptDataPermissionRule;
import com.basicframework.framework.datapermission.core.util.DataPermissionUtils;
import com.basicframework.framework.security.core.LoginUser;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证核心数据权限内核：{@link DeptDataPermissionRule}、{@link DataPermissionRuleHandler}、
 * {@link DataPermissionRuleFactoryImpl} 与 {@link DataPermissionUtils}。
 *
 * @author shady
 */
class DataPermissionCoreTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        DataPermissionContextHolder.clear();
    }

    @Test
    void deptDataPermissionRuleCoversAllScopesAndFailClosedBoundaries() {
        PermissionCommonApi permissionApi = mock(PermissionCommonApi.class);
        DeptDataPermissionRule rule = new DeptDataPermissionRule(permissionApi);
        rule.addDeptColumn("system_users", "dept_id");
        rule.addUserColumn("system_users", "id");
        rule.addDeptColumn("system_dept", "id");
        assertThat(rule.getTableNames()).containsExactlyInAnyOrder("system_users", "system_dept");

        // 未登录与非管理员不追加过滤条件
        assertThat(rule.getExpression("system_users", null)).isNull();
        setLoginUser(10L, UserTypeEnum.MEMBER.getValue());
        assertThat(rule.getExpression("system_users", null)).isNull();

        // 1. ALL 范围返回 null（无额外 WHERE 条件），且缓存到 LoginUser 上下文避免重复查询
        setLoginUser(1L, UserTypeEnum.ADMIN.getValue());
        DeptDataPermissionRespDTO allPerm = new DeptDataPermissionRespDTO();
        allPerm.setAll(true);
        when(permissionApi.getDeptDataPermission(1L)).thenReturn(allPerm);
        assertThat(rule.getExpression("system_users", new Alias("u"))).isNull();
        assertThat(rule.getExpression("system_dept", null)).isNull();
        verify(permissionApi, times(1)).getDeptDataPermission(1L);

        // 2. 空部门且 self=false 必须 fail-closed（null = null）
        setLoginUser(2L, UserTypeEnum.ADMIN.getValue());
        DeptDataPermissionRespDTO nonePerm = new DeptDataPermissionRespDTO();
        nonePerm.setAll(false);
        nonePerm.setSelf(false);
        nonePerm.setDeptIds(Set.of());
        when(permissionApi.getDeptDataPermission(2L)).thenReturn(nonePerm);
        Expression emptyExpr = rule.getExpression("system_users", null);
        assertThat(emptyExpr).isInstanceOf(EqualsTo.class);
        assertThat(emptyExpr.toString()).isEqualTo("null = null");

        // 3. 仅部门范围（带别名）
        setLoginUser(3L, UserTypeEnum.ADMIN.getValue());
        DeptDataPermissionRespDTO deptPerm = new DeptDataPermissionRespDTO();
        deptPerm.setAll(false);
        deptPerm.setSelf(false);
        deptPerm.setDeptIds(new LinkedHashSet<>(List.of(100L, 101L)));
        when(permissionApi.getDeptDataPermission(3L)).thenReturn(deptPerm);
        Expression deptExpr = rule.getExpression("system_users", new Alias("u"));
        assertThat(deptExpr.toString()).isEqualTo("u.dept_id IN (100, 101)");

        // 4. 仅本人范围（对未配置 userColumn 的 system_dept fail-closed）
        setLoginUser(4L, UserTypeEnum.ADMIN.getValue());
        DeptDataPermissionRespDTO selfPerm = new DeptDataPermissionRespDTO();
        selfPerm.setAll(false);
        selfPerm.setSelf(true);
        selfPerm.setDeptIds(Set.of());
        when(permissionApi.getDeptDataPermission(4L)).thenReturn(selfPerm);
        assertThat(rule.getExpression("system_users", new Alias("u")).toString()).isEqualTo("u.id = 4");
        assertThat(rule.getExpression("system_dept", null).toString()).isEqualTo("null = null");

        // 5. 部门 + 本人并存使用括号包裹的 OR
        setLoginUser(5L, UserTypeEnum.ADMIN.getValue());
        DeptDataPermissionRespDTO bothPerm = new DeptDataPermissionRespDTO();
        bothPerm.setAll(false);
        bothPerm.setSelf(true);
        bothPerm.setDeptIds(Set.of(200L));
        when(permissionApi.getDeptDataPermission(5L)).thenReturn(bothPerm);
        assertThat(rule.getExpression("system_users", null).toString())
                .isEqualTo("(system_users.dept_id IN (200) OR system_users.id = 5)");

        // 6. 权限接口返回 null 时显式 fail-fast
        setLoginUser(6L, UserTypeEnum.ADMIN.getValue());
        when(permissionApi.getDeptDataPermission(6L)).thenReturn(null);
        assertThatThrownBy(() -> rule.getExpression("system_users", new Alias("u")))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("system_users/u");
    }

    @Test
    void ruleFactoryAndHandlerCombineMultipleRulesAndRespectAnnotations() throws Exception {
        DataPermissionRule ruleA = new FixedRuleA();
        DataPermissionRule ruleB = new FixedRuleB();
        DataPermissionRuleFactoryImpl factory = new DataPermissionRuleFactoryImpl(List.of(ruleA, ruleB));
        DataPermissionRuleHandler handler = new DataPermissionRuleHandler(factory);

        assertThat(factory.getDataPermissionRules()).containsExactly(ruleA, ruleB);
        Table matchedTable = new Table("system_users");
        matchedTable.setAlias(new Alias("u"));

        // 无注解时全部生效并按 AND 拼接
        Expression combined = handler.getSqlSegment(matchedTable, null, "UserMapper.selectList");
        assertThat(combined.toString()).isEqualTo("u.dept_id = 1 AND u.status = 0");

        // 未命中表名返回 null
        assertThat(handler.getSqlSegment(new Table("other_table"), null, "OtherMapper.selectList")).isNull();

        // includeRules 仅保留指定规则
        DataPermission includeAnn = AnnotationHolder.class.getDeclaredMethod("includeOnlyA")
                .getAnnotation(DataPermission.class);
        DataPermissionContextHolder.add(includeAnn);
        try {
            assertThat(factory.getDataPermissionRule("stmt")).containsExactly(ruleA);
            assertThat(handler.getSqlSegment(matchedTable, null, "stmt").toString()).isEqualTo("u.dept_id = 1");
        } finally {
            DataPermissionContextHolder.remove();
        }

        // excludeRules 排除指定规则
        DataPermission excludeAnn = AnnotationHolder.class.getDeclaredMethod("excludeA")
                .getAnnotation(DataPermission.class);
        DataPermissionContextHolder.add(excludeAnn);
        try {
            assertThat(factory.getDataPermissionRule("stmt")).containsExactly(ruleB);
        } finally {
            DataPermissionContextHolder.remove();
        }

        // DataPermissionUtils.executeIgnore 嵌套忽略后完整恢复外层上下文
        DataPermissionContextHolder.add(includeAnn);
        try {
            String inner = DataPermissionUtils.executeIgnore(() -> {
                assertThat(factory.getDataPermissionRule("stmt")).isEmpty();
                assertThat(handler.getSqlSegment(matchedTable, null, "stmt")).isNull();
                return "ok";
            });
            assertThat(inner).isEqualTo("ok");
            assertThat(factory.getDataPermissionRule("stmt")).containsExactly(ruleA);

            DataPermissionUtils.executeIgnore(() -> assertThat(factory.getDataPermissionRule("stmt")).isEmpty());
            assertThat(factory.getDataPermissionRule("stmt")).containsExactly(ruleA);
        } finally {
            DataPermissionContextHolder.remove();
        }
    }

    private static void setLoginUser(Long userId, Integer userType) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        loginUser.setUserType(userType);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null));
    }

    private static final class FixedRuleA implements DataPermissionRule {
        @Override
        public Set<String> getTableNames() {
            return Set.of("system_users");
        }

        @Override
        public Expression getExpression(String tableName, Alias tableAlias) {
            return new EqualsTo(new Column(tableAlias.getName() + ".dept_id"), new LongValue(1L));
        }
    }

    private static final class FixedRuleB implements DataPermissionRule {
        @Override
        public Set<String> getTableNames() {
            return Set.of("system_users");
        }

        @Override
        public Expression getExpression(String tableName, Alias tableAlias) {
            return new EqualsTo(new Column(tableAlias.getName() + ".status"), new LongValue(0L));
        }
    }

    private static final class AnnotationHolder {
        @DataPermission(includeRules = FixedRuleA.class)
        void includeOnlyA() {
        }

        @DataPermission(excludeRules = FixedRuleA.class)
        void excludeA() {
        }
    }
}
