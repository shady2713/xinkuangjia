package com.basicframework.module.system.convert.user;

import com.basicframework.module.system.controller.admin.user.vo.profile.UserProfileRespVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserRespVO;
import com.basicframework.module.system.controller.admin.user.vo.user.UserSimpleRespVO;
import com.basicframework.module.system.dal.dataobject.dept.DeptDO;
import com.basicframework.module.system.dal.dataobject.permission.RoleDO;
import com.basicframework.module.system.dal.dataobject.user.AdminUserDO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 {@link UserConvert} 在部门映射存在与缺失时的转换与脱敏边界。
 *
 * @author shady
 */
class UserConvertTest {

    @Test
    void convertsUserListsAndProfileWithDeptFallback() {
        AdminUserDO userWithDept = new AdminUserDO();
        userWithDept.setId(1L);
        userWithDept.setUsername("alice");
        userWithDept.setNickname("Alice");
        userWithDept.setDeptId(10L);

        AdminUserDO userMissingDept = new AdminUserDO();
        userMissingDept.setId(2L);
        userMissingDept.setUsername("bob");
        userMissingDept.setNickname("Bob");
        userMissingDept.setDeptId(99L);

        DeptDO dept = new DeptDO();
        dept.setId(10L);
        dept.setName("研发部");

        List<UserRespVO> list = UserConvert.INSTANCE.convertList(List.of(userWithDept, userMissingDept), Map.of(10L, dept));
        assertThat(list).hasSize(2);
        assertThat(list.get(0).getDeptName()).isEqualTo("研发部");
        assertThat(list.get(1).getDeptId()).isNull();

        List<UserSimpleRespVO> simple = UserConvert.INSTANCE.convertSimpleList(
                List.of(userWithDept, userMissingDept), Map.of(10L, dept));
        assertThat(simple.get(0).getDeptName()).isEqualTo("研发部");
        assertThat(simple.get(1).getDeptName()).isNull();

        RoleDO role = new RoleDO();
        role.setId(5L);
        role.setName("管理员");
        UserProfileRespVO profile = UserConvert.INSTANCE.convert(userWithDept, List.of(role), dept);
        assertThat(profile.getDept().getName()).isEqualTo("研发部");
        assertThat(profile.getRoles()).hasSize(1);
    }
}
