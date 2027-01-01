// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.mapper.ApiContextMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.Resource;
import java.util.List;

@Repository
public class ApiContextDao {

    @Resource
    private ApiContextMapper apiContextMapper;

    @Transactional(rollbackFor = Exception.class)
    public void batchInsert(List<ApiContextEntity> records) {
        if (null != records && records.size() > 0) {
            records.forEach(apiContextMapper::insert);
        }
    }

    public List<ApiContextEntity> getByApiConfigId(Long apiId) {
        QueryWrapper<ApiContextEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(ApiContextEntity::getApiId, apiId);
        return apiContextMapper.selectList(queryWrapper);
    }

    public void deleteByApiConfigId(Long apiId) {
        QueryWrapper<ApiContextEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(ApiContextEntity::getApiId, apiId);
        apiContextMapper.delete(queryWrapper);
    }

    /** Every context whose text matches the LIKE pattern (escaped and wrapped by the caller), by engine when given. */
    public List<ApiContextEntity> searchByContent(String pattern, String engine) {
        return apiContextMapper.searchByContent(pattern, engine);
    }

}
