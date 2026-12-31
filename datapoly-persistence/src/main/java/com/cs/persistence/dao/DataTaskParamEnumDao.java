// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cs.persistence.entity.DataTaskParamEnumEntity;
import com.cs.persistence.mapper.DataTaskParamEnumMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.Resource;
import java.util.*;

/**
 * Stored candidate values of enum-typed export parameters. Writes are always whole-parameter
 * replacements (fetch first, then swap), so a failed refresh keeps the previous values and no
 * unique index is needed; duplicates are removed here instead. Each replacement is its own
 * transaction (joining the caller's when there is one): the manual refresh and the scheduled
 * one reach these methods with no transaction around them, and the table carries no unique
 * index, so a failure between the delete and its inserts — or a save interleaving with a
 * refresh — would leave a parameter with partial or doubled values.
 */
@Repository
public class DataTaskParamEnumDao {

    @Resource
    private DataTaskParamEnumMapper dataTaskParamEnumMapper;

    public List<DataTaskParamEnumEntity> listByDefId(Long defId) {
        if (null == defId) {
            return Collections.emptyList();
        }
        return dataTaskParamEnumMapper.selectList(
                Wrappers.<DataTaskParamEnumEntity>lambdaQuery()
                        .eq(DataTaskParamEnumEntity::getDefId, defId)
                        .orderByAsc(DataTaskParamEnumEntity::getId));
    }

    /** Values grouped by parameter, preserving the stored order. */
    public Map<String, List<String>> valuesByDefId(Long defId) {
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (DataTaskParamEnumEntity row : listByDefId(defId)) {
            if (StringUtils.isBlank(row.getParamName())) {
                continue;
            }
            grouped.computeIfAbsent(row.getParamName(), key -> new ArrayList<>()).add(row.getEnumValue());
        }
        return grouped;
    }

    public void deleteByDefId(Long defId) {
        if (null == defId) {
            return;
        }
        dataTaskParamEnumMapper.delete(
                Wrappers.<DataTaskParamEnumEntity>lambdaQuery()
                        .eq(DataTaskParamEnumEntity::getDefId, defId));
    }

    public void deleteByDefIdAndParam(Long defId, String paramName) {
        if (null == defId || StringUtils.isBlank(paramName)) {
            return;
        }
        dataTaskParamEnumMapper.delete(
                Wrappers.<DataTaskParamEnumEntity>lambdaQuery()
                        .eq(DataTaskParamEnumEntity::getDefId, defId)
                        .eq(DataTaskParamEnumEntity::getParamName, paramName));
    }

    /**
     * Whole-definition replacement: the map is the desired end state. A null map means "do not
     * touch" (an older caller that knows nothing about enums); an empty map clears everything.
     */
    @Transactional(rollbackFor = Exception.class)
    public void replaceByDefId(Long defId, Map<String, List<String>> values) {
        if (null == defId || null == values) {
            return;
        }
        deleteByDefId(defId);
        for (Map.Entry<String, List<String>> entry : values.entrySet()) {
            insertValues(defId, entry.getKey(), entry.getValue());
        }
    }

    /** Replacement of one parameter, used by a manual/scheduled refresh of that parameter. */
    @Transactional(rollbackFor = Exception.class)
    public void replaceByParam(Long defId, String paramName, List<String> values) {
        if (null == defId || StringUtils.isBlank(paramName) || null == values) {
            return;
        }
        deleteByDefIdAndParam(defId, paramName);
        insertValues(defId, paramName, values);
    }

    private void insertValues(Long defId, String paramName, List<String> values) {
        if (StringUtils.isBlank(paramName) || null == values) {
            return;
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                distinct.add(value);
            }
        }
        for (String value : distinct) {
            dataTaskParamEnumMapper.insert(DataTaskParamEnumEntity.builder()
                    .defId(defId)
                    .paramName(paramName)
                    .enumValue(value)
                    .build());
        }
    }
}