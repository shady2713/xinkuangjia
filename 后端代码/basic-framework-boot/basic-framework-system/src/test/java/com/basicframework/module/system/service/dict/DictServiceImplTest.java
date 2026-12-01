package com.basicframework.module.system.service.dict;

import com.basicframework.framework.common.enums.CommonStatusEnum;
import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.module.system.controller.admin.dict.vo.data.DictDataPageReqVO;
import com.basicframework.module.system.controller.admin.dict.vo.data.DictDataSaveReqVO;
import com.basicframework.module.system.controller.admin.dict.vo.type.DictTypePageReqVO;
import com.basicframework.module.system.controller.admin.dict.vo.type.DictTypeSaveReqVO;
import com.basicframework.module.system.dal.dataobject.dict.DictDataDO;
import com.basicframework.module.system.dal.dataobject.dict.DictTypeDO;
import com.basicframework.module.system.dal.mysql.dict.DictDataMapper;
import com.basicframework.module.system.dal.mysql.dict.DictTypeMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_DATA_NOT_ENABLE;
import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_DATA_NOT_EXISTS;
import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_DATA_VALUE_DUPLICATE;
import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_TYPE_HAS_CHILDREN;
import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_TYPE_NAME_DUPLICATE;
import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_TYPE_NOT_ENABLE;
import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_TYPE_NOT_EXISTS;
import static com.basicframework.module.system.enums.ErrorCodeConstants.DICT_TYPE_TYPE_DUPLICATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证 {@link DictTypeServiceImpl} 与 {@link DictDataServiceImpl} 的完整 CRUD、唯一性、子数据保护及校验边界。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class DictServiceImplTest {

    @Mock
    private DictTypeMapper dictTypeMapper;
    @Mock
    private DictDataMapper dictDataMapper;
    @Mock
    private ObjectProvider<DictDataService> dictDataServiceProvider;

    private DictTypeServiceImpl dictTypeService;
    private DictDataServiceImpl dictDataService;

    @BeforeEach
    void setUp() {
        dictTypeService = new DictTypeServiceImpl();
        ReflectionTestUtils.setField(dictTypeService, "dictTypeMapper", dictTypeMapper);
        ReflectionTestUtils.setField(dictTypeService, "dictDataServiceProvider", dictDataServiceProvider);

        dictDataService = new DictDataServiceImpl();
        ReflectionTestUtils.setField(dictDataService, "dictDataMapper", dictDataMapper);
        ReflectionTestUtils.setField(dictDataService, "dictTypeService", dictTypeService);
        lenient().when(dictDataServiceProvider.getObject()).thenReturn(dictDataService);
    }

    @Test
    void dictTypeCrudAndConstraintsWorkAsExpected() {
        DictTypeSaveReqVO createReq = new DictTypeSaveReqVO();
        createReq.setName(" 用户性别 ");
        createReq.setType(" sys_sex ");
        createReq.setStatus(CommonStatusEnum.ENABLE.getStatus());
        doAnswer(inv -> {
            inv.<DictTypeDO>getArgument(0).setId(10L);
            return 1;
        }).when(dictTypeMapper).insert(any(DictTypeDO.class));
        assertThat(dictTypeService.createDictType(createReq)).isEqualTo(10L);

        DictTypeDO existing = dictType(10L, "用户性别", "sys_sex", CommonStatusEnum.ENABLE.getStatus());
        when(dictTypeMapper.selectById(10L)).thenReturn(existing);
        when(dictTypeMapper.selectByName("用户性别")).thenReturn(existing);
        when(dictTypeMapper.selectByType("sys_sex")).thenReturn(existing);

        // 重名 / 重编码拒绝
        DictTypeDO other = dictType(11L, "用户性别", "sys_sex", CommonStatusEnum.ENABLE.getStatus());
        when(dictTypeMapper.selectByName("用户性别")).thenReturn(other);
        assertThatThrownBy(() -> dictTypeService.createDictType(createReq))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_NAME_DUPLICATE.getCode()));
        when(dictTypeMapper.selectByName("用户性别")).thenReturn(null);
        when(dictTypeMapper.selectByType("sys_sex")).thenReturn(other);
        assertThatThrownBy(() -> dictTypeService.createDictType(createReq))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_TYPE_DUPLICATE.getCode()));

        // 有子字典数据时禁止改编码与删除
        DictTypeSaveReqVO renameReq = new DictTypeSaveReqVO();
        renameReq.setId(10L);
        renameReq.setName("用户性别");
        renameReq.setType("sys_gender");
        renameReq.setStatus(CommonStatusEnum.ENABLE.getStatus());
        when(dictDataMapper.selectCountByDictType("sys_sex")).thenReturn(2L);
        assertThatThrownBy(() -> dictTypeService.updateDictType(renameReq))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_HAS_CHILDREN.getCode()));
        assertThatThrownBy(() -> dictTypeService.deleteDictType(10L))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_HAS_CHILDREN.getCode()));

        // 无子数据时更新与删除放行
        when(dictDataMapper.selectCountByDictType("sys_sex")).thenReturn(0L);
        when(dictTypeMapper.selectByType("sys_gender")).thenReturn(null);
        dictTypeService.updateDictType(renameReq);
        verify(dictTypeMapper).updateById(any(DictTypeDO.class));
        dictTypeService.deleteDictType(10L);
        verify(dictTypeMapper).deleteById(10L);

        // 批量删除校验空元素、缺失项、含子项以及正常删除
        dictTypeService.deleteDictTypeList(List.of());
        assertThatThrownBy(() -> dictTypeService.deleteDictTypeList(java.util.Arrays.asList(10L, null)))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_NOT_EXISTS.getCode()));
        when(dictTypeMapper.selectByIds(List.of(10L, 11L))).thenReturn(List.of(existing));
        assertThatThrownBy(() -> dictTypeService.deleteDictTypeList(List.of(10L, 11L)))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_NOT_EXISTS.getCode()));
        when(dictTypeMapper.selectByIds(List.of(10L))).thenReturn(List.of(existing));
        when(dictDataMapper.selectCountByDictTypes(List.of("sys_sex"))).thenReturn(1L);
        assertThatThrownBy(() -> dictTypeService.deleteDictTypeList(List.of(10L)))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_HAS_CHILDREN.getCode()));
        when(dictDataMapper.selectCountByDictTypes(List.of("sys_sex"))).thenReturn(0L);
        dictTypeService.deleteDictTypeList(List.of(10L, 10L));
        verify(dictTypeMapper).deleteByIds(List.of(10L));

        // 查询路径
        DictTypePageReqVO pageReq = new DictTypePageReqVO();
        when(dictTypeMapper.selectPage(pageReq)).thenReturn(new PageResult<>(List.of(existing), 1L));
        assertThat(dictTypeService.getDictTypePage(pageReq).getTotal()).isEqualTo(1L);
        assertThat(dictTypeService.getDictType(10L)).isSameAs(existing);
        when(dictTypeMapper.selectList()).thenReturn(List.of(existing));
        assertThat(dictTypeService.getDictTypeList()).containsExactly(existing);
    }

    @Test
    void dictDataCrudValidationAndQueriesWorkAsExpected() {
        DictTypeDO enabledType = dictType(1L, "性别", "sys_sex", CommonStatusEnum.ENABLE.getStatus());
        DictTypeDO disabledType = dictType(2L, "停用字典", "sys_off", CommonStatusEnum.DISABLE.getStatus());
        when(dictTypeMapper.selectByType("sys_sex")).thenReturn(enabledType);
        when(dictTypeMapper.selectByType("sys_off")).thenReturn(disabledType);

        DictDataSaveReqVO createReq = new DictDataSaveReqVO();
        createReq.setDictType(" sys_sex ");
        createReq.setLabel(" 男 ");
        createReq.setValue(" 1 ");
        createReq.setSort(1);
        createReq.setStatus(CommonStatusEnum.ENABLE.getStatus());
        doAnswer(inv -> {
            inv.<DictDataDO>getArgument(0).setId(100L);
            return 1;
        }).when(dictDataMapper).insert(any(DictDataDO.class));
        assertThat(dictDataService.createDictData(createReq)).isEqualTo(100L);

        // 停用类型拒绝新增，重复值拒绝新增
        createReq.setDictType("sys_off");
        assertThatThrownBy(() -> dictDataService.createDictData(createReq))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_TYPE_NOT_ENABLE.getCode()));
        createReq.setDictType("sys_sex");
        DictDataDO existing = dictData(100L, "sys_sex", "男", "1", 2, CommonStatusEnum.ENABLE.getStatus());
        when(dictDataMapper.selectByDictTypeAndValue("sys_sex", "1")).thenReturn(existing);
        assertThatThrownBy(() -> dictDataService.createDictData(createReq))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_DATA_VALUE_DUPLICATE.getCode()));

        // 更新与删除
        createReq.setId(null);
        assertThatThrownBy(() -> dictDataService.updateDictData(createReq))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_DATA_NOT_EXISTS.getCode()));
        createReq.setId(100L);
        when(dictDataMapper.selectById(100L)).thenReturn(existing);
        dictDataService.updateDictData(createReq);
        verify(dictDataMapper).updateById(any(DictDataDO.class));

        assertThatThrownBy(() -> dictDataService.deleteDictData(null))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_DATA_NOT_EXISTS.getCode()));
        dictDataService.deleteDictData(100L);
        verify(dictDataMapper).deleteById(100L);

        dictDataService.deleteDictDataList(List.of());
        when(dictDataMapper.selectByIds(Set.of(100L))).thenReturn(List.of(existing));
        dictDataService.deleteDictDataList(List.of(100L, 100L));
        verify(dictDataMapper).deleteByIds(Set.of(100L));

        // 列表排序、校验、分页与解析
        DictDataDO itemA = dictData(101L, "sys_sex", "女", "2", 1, CommonStatusEnum.DISABLE.getStatus());
        when(dictDataMapper.selectListByStatusAndDictType(null, "sys_sex"))
                .thenReturn(new ArrayList<>(List.of(existing, itemA)));
        assertThat(dictDataService.getDictDataList(null, "sys_sex")).containsExactly(itemA, existing);

        when(dictDataMapper.selectByDictTypeAndValues("sys_sex", List.of("1", "2")))
                .thenReturn(List.of(existing, itemA));
        assertThatThrownBy(() -> dictDataService.validateDictDataList("sys_sex", List.of("1", "2")))
                .isInstanceOfSatisfying(ServiceException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(DICT_DATA_NOT_ENABLE.getCode()));
        when(dictDataMapper.selectByDictTypeAndValues("sys_sex", List.of("1"))).thenReturn(List.of(existing));
        dictDataService.validateDictDataList("sys_sex", List.of("1"));

        DictDataPageReqVO pageReq = new DictDataPageReqVO();
        when(dictDataMapper.selectPage(pageReq)).thenReturn(new PageResult<>(List.of(existing), 1L));
        assertThat(dictDataService.getDictDataPage(pageReq).getTotal()).isEqualTo(1L);
        assertThat(dictDataService.getDictData(100L)).isSameAs(existing);
        assertThat(dictDataService.getDictData("sys_sex", "1")).isSameAs(existing);
        when(dictDataMapper.selectByDictTypeAndLabel("sys_sex", "男")).thenReturn(existing);
        assertThat(dictDataService.parseDictData("sys_sex", "男")).isSameAs(existing);
        when(dictDataMapper.selectList(
                any(com.baomidou.mybatisplus.core.toolkit.support.SFunction.class),
                org.mockito.ArgumentMatchers.eq("sys_sex")))
                .thenReturn(new ArrayList<>(List.of(existing, itemA)));
        assertThat(dictDataService.getDictDataListByDictType("sys_sex")).containsExactly(itemA, existing);
    }

    private static DictTypeDO dictType(Long id, String name, String type, Integer status) {
        DictTypeDO entity = new DictTypeDO();
        entity.setId(id);
        entity.setName(name);
        entity.setType(type);
        entity.setStatus(status);
        return entity;
    }

    private static DictDataDO dictData(Long id, String dictType, String label, String value, int sort, Integer status) {
        DictDataDO entity = new DictDataDO();
        entity.setId(id);
        entity.setDictType(dictType);
        entity.setLabel(label);
        entity.setValue(value);
        entity.setSort(sort);
        entity.setStatus(status);
        return entity;
    }
}
