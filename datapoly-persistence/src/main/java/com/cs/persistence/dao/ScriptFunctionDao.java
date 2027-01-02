// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cs.persistence.entity.ScriptFunctionEntity;
import com.cs.persistence.mapper.ScriptFunctionMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;

import jakarta.annotation.Resource;
import java.util.List;

/**
 * The shared script functions. {@link #listEnabled} is what the executor's registry loads (the manager's
 * debug registry loads the saved rows the same way); a row is replaced whole on update, the nullable
 * columns included ({@code updateStrategy = ALWAYS}).
 */
@Repository
public class ScriptFunctionDao {

    @Resource
    private ScriptFunctionMapper scriptFunctionMapper;

    public void insert(ScriptFunctionEntity entity) {
        scriptFunctionMapper.insert(entity);
    }

    public ScriptFunctionEntity getById(Long id) {
        return scriptFunctionMapper.selectById(id);
    }

    public ScriptFunctionEntity getByName(String name) {
        return scriptFunctionMapper.selectOne(Wrappers.<ScriptFunctionEntity>lambdaQuery().eq(ScriptFunctionEntity::getName, name));
    }

    /** Every function, enabled or not, newest first — the management list. */
    public List<ScriptFunctionEntity> listAll(String searchText) {
        return scriptFunctionMapper.selectList(Wrappers.<ScriptFunctionEntity>lambdaQuery()
                .like(StringUtils.isNotBlank(searchText), ScriptFunctionEntity::getName, searchText)
                .orderByDesc(ScriptFunctionEntity::getId));
    }

    /** The functions a script may call: enabled only. What the registries load. */
    public List<ScriptFunctionEntity> listEnabled() {
        return scriptFunctionMapper.selectList(Wrappers.<ScriptFunctionEntity>lambdaQuery()
                .eq(ScriptFunctionEntity::getEnabled, true)
                .orderByAsc(ScriptFunctionEntity::getId));
    }

    public void updateById(ScriptFunctionEntity entity) {
        scriptFunctionMapper.updateById(entity);
    }

    public void deleteById(Long id) {
        scriptFunctionMapper.deleteById(id);
    }

    /** Whether any function carries the name (the uniqueness check before an insert, for a message of its own). */
    public boolean existsByName(String name) {
        return scriptFunctionMapper.selectCount(Wrappers.<ScriptFunctionEntity>lambdaQuery().eq(ScriptFunctionEntity::getName, name)) > 0;
    }
}
