package com.basicframework.module.system.service.dict;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.common.util.object.BeanUtils;
import com.basicframework.framework.operatelog.core.annotation.OperateLog;
import com.basicframework.module.system.controller.admin.dict.vo.type.DictTypePageReqVO;
import com.basicframework.module.system.controller.admin.dict.vo.type.DictTypeSaveReqVO;
import com.basicframework.module.system.dal.dataobject.dict.DictTypeDO;
import com.basicframework.module.system.dal.mysql.dict.DictTypeMapper;
import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.module.system.enums.ErrorCodeConstants.*;
import static com.basicframework.module.system.enums.LogRecordConstants.*;

/**
 * 字典类型 Service 实现类
 *
 * @author shady
 */
@Service
public class DictTypeServiceImpl implements DictTypeService {

    @Resource
    private ObjectProvider<DictDataService> dictDataServiceProvider;

    @Resource
    private DictTypeMapper dictTypeMapper;

    /**
     * 分页查询字典类型。
     *
     * @param pageReqVO 分页请求
     * @return 分页结果
     */
    @Override
    public PageResult<DictTypeDO> getDictTypePage(DictTypePageReqVO pageReqVO) {
        return dictTypeMapper.selectPage(pageReqVO);
    }

    /**
     * 按编号查询字典类型。
     *
     * @param id 字典类型编号
     * @return 字典类型
     */
    @Override
    public DictTypeDO getDictType(Long id) {
        return dictTypeMapper.selectById(id);
    }

    /**
     * 按类型编码查询字典类型。
     *
     * @param type 类型编码
     * @return 字典类型
     */
    @Override
    public DictTypeDO getDictType(String type) {
        return dictTypeMapper.selectByType(type);
    }

    /**
     * 校验唯一性并创建字典类型。
     *
     * @param createReqVO 创建请求
     * @return 新字典类型编号
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperateLog(type = SYSTEM_DICT_TYPE_TYPE, subType = SYSTEM_DICT_TYPE_CREATE_SUB_TYPE, bizId = "#result",
            action = SYSTEM_DICT_TYPE_CREATE_SUCCESS)
    public Long createDictType(DictTypeSaveReqVO createReqVO) {
        String normalizedName = StrUtil.trim(createReqVO.getName());
        String normalizedType = StrUtil.trim(createReqVO.getType());
        // 校验字典类型的名字的唯一性
        validateDictTypeNameUnique(null, normalizedName);
        // 校验字典类型的类型的唯一性
        validateDictTypeUnique(null, normalizedType);

        // 插入字典类型
        DictTypeDO dictType = BeanUtils.toBean(createReqVO, DictTypeDO.class);
        dictType.setId(null);
        dictType.setName(normalizedName);
        dictType.setType(normalizedType);
        dictTypeMapper.insert(dictType);
        return dictType.getId();
    }

    /**
     * 校验存在性和唯一性后更新字典类型。
     *
     * @param updateReqVO 更新请求
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperateLog(type = SYSTEM_DICT_TYPE_TYPE, subType = SYSTEM_DICT_TYPE_UPDATE_SUB_TYPE, bizId = "#updateReqVO.id",
            action = SYSTEM_DICT_TYPE_UPDATE_SUCCESS)
    public void updateDictType(DictTypeSaveReqVO updateReqVO) {
        // 校验自己存在
        DictTypeDO existing = validateDictTypeExists(updateReqVO.getId());
        String normalizedName = StrUtil.trim(updateReqVO.getName());
        String normalizedType = StrUtil.trim(updateReqVO.getType());
        // 已存在字典数据时禁止修改字典类型编码，避免子字典数据成为孤儿记录。
        if (!Objects.equals(existing.getType(), normalizedType)
                && getDictDataService().getDictDataCountByDictType(existing.getType()) > 0) {
            throw exception(DICT_TYPE_HAS_CHILDREN);
        }
        // 校验字典类型的名字的唯一性
        validateDictTypeNameUnique(updateReqVO.getId(), normalizedName);
        // 校验字典类型的类型的唯一性
        validateDictTypeUnique(updateReqVO.getId(), normalizedType);

        // 更新字典类型
        DictTypeDO updateObj = BeanUtils.toBean(updateReqVO, DictTypeDO.class);
        updateObj.setName(normalizedName);
        updateObj.setType(normalizedType);
        dictTypeMapper.updateById(updateObj);
    }

    /**
     * 确认没有字典数据后软删除字典类型。
     *
     * @param id 字典类型编号
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperateLog(type = SYSTEM_DICT_TYPE_TYPE, subType = SYSTEM_DICT_TYPE_DELETE_SUB_TYPE, bizId = "#id",
            action = SYSTEM_DICT_TYPE_DELETE_SUCCESS)
    public void deleteDictType(Long id) {
        // 校验是否存在
        DictTypeDO dictType = validateDictTypeExists(id);
        // 校验是否有字典数据
        if (getDictDataService().getDictDataCountByDictType(dictType.getType()) > 0) {
            throw exception(DICT_TYPE_HAS_CHILDREN);
        }
        // 逻辑删除字典类型（由拦截器自动同步设置 deleted_tag = id 释放唯一索引）。
        dictTypeMapper.deleteById(id);
    }

    /**
     * 一次性校验子数据并批量软删除字典类型。
     *
     * @param ids 字典类型编号列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperateLog(type = SYSTEM_DICT_TYPE_TYPE, subType = SYSTEM_DICT_TYPE_DELETE_LIST_SUB_TYPE,
            action = SYSTEM_DICT_TYPE_DELETE_LIST_SUCCESS, batchIds = "#ids")
    public void deleteDictTypeList(List<Long> ids) {
        if (CollUtil.isEmpty(ids)) {
            return;
        }
        if (ids.stream().anyMatch(Objects::isNull)) {
            throw exception(DICT_TYPE_NOT_EXISTS);
        }
        List<Long> distinctIds = ids.stream().distinct().toList();
        List<DictTypeDO> dictTypes = dictTypeMapper.selectByIds(distinctIds);
        if (dictTypes.size() != distinctIds.size()) {
            throw exception(DICT_TYPE_NOT_EXISTS);
        }
        List<String> dictTypeCodes = dictTypes.stream().map(DictTypeDO::getType).toList();
        if (getDictDataService().getDictDataCountByDictTypes(dictTypeCodes) > 0) {
            throw exception(DICT_TYPE_HAS_CHILDREN);
        }

        // 校验通过后一次性逻辑删除，避免逐项计数和逐项删除造成 2N 次数据库访问。
        dictTypeMapper.deleteByIds(distinctIds);
    }

    /**
     * 查询全部字典类型。
     *
     * @return 字典类型列表
     */
    @Override
    public List<DictTypeDO> getDictTypeList() {
        return dictTypeMapper.selectList();
    }

    /**
     * 校验字典名称在其他记录中不存在。
     *
     * @param id 当前字典类型编号，创建时为空
     * @param name 字典名称
     */
    @VisibleForTesting
    void validateDictTypeNameUnique(Long id, String name) {
        DictTypeDO dictType = dictTypeMapper.selectByName(name);
        if (dictType == null) {
            return;
        }
        // 如果 id 为空，说明不用比较是否为相同 id 的字典类型
        if (id == null) {
            throw exception(DICT_TYPE_NAME_DUPLICATE);
        }
        if (!dictType.getId().equals(id)) {
            throw exception(DICT_TYPE_NAME_DUPLICATE);
        }
    }

    /**
     * 校验字典类型编码在其他记录中不存在。
     *
     * @param id 当前字典类型编号，创建时为空
     * @param type 字典类型编码
     */
    @VisibleForTesting
    void validateDictTypeUnique(Long id, String type) {
        if (StrUtil.isEmpty(type)) {
            return;
        }
        DictTypeDO dictType = dictTypeMapper.selectByType(type);
        if (dictType == null) {
            return;
        }
        // 如果 id 为空，说明不用比较是否为相同 id 的字典类型
        if (id == null) {
            throw exception(DICT_TYPE_TYPE_DUPLICATE);
        }
        if (!dictType.getId().equals(id)) {
            throw exception(DICT_TYPE_TYPE_DUPLICATE);
        }
    }

    /**
     * 延迟获取字典数据服务，避免两个字典服务形成初始化循环依赖。
     *
     * @return 字典数据服务
     */
    private DictDataService getDictDataService() {
        return dictDataServiceProvider.getObject();
    }

    /**
     * 校验字典类型存在并返回记录。
     *
     * @param id 字典类型编号
     * @return 字典类型；编号为空时返回空
     */
    @VisibleForTesting
    DictTypeDO validateDictTypeExists(Long id) {
        if (id == null) {
            throw exception(DICT_TYPE_NOT_EXISTS);
        }
        DictTypeDO dictType = dictTypeMapper.selectById(id);
        if (dictType == null) {
            throw exception(DICT_TYPE_NOT_EXISTS);
        }
        return dictType;
    }

}
