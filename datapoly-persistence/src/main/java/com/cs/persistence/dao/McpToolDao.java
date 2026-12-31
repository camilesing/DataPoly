// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cs.persistence.entity.McpToolEntity;
import com.cs.persistence.mapper.McpToolMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;

import jakarta.annotation.Resource;
import java.util.List;

@Repository
public class McpToolDao {

    @Resource
    private McpToolMapper mcpToolMapper;


    public void insert(McpToolEntity entity) {
        mcpToolMapper.insert(entity);
    }

    public McpToolEntity getById(Long id) {
        return mcpToolMapper.selectById(id);
    }

    public List<McpToolEntity> listAll(String searchText) {
        return mcpToolMapper.selectList(
                Wrappers.<McpToolEntity>lambdaQuery()
                        .like(StringUtils.isNotBlank(searchText), McpToolEntity::getName, searchText)
                        .orderByDesc(McpToolEntity::getCreateTime)
                        .orderByDesc(McpToolEntity::getId)
        );
    }

    public void updateById(McpToolEntity entity) {
        mcpToolMapper.updateById(entity);
    }

    public void deleteById(Long id) {
        mcpToolMapper.deleteById(id);
    }
}
