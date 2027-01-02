// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cs.persistence.entity.ScriptTemplateEntity;
import com.cs.persistence.mapper.ScriptTemplateMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;

import jakarta.annotation.Resource;
import java.util.List;

/**
 * The script templates. A row is replaced whole on update, the nullable columns included ({@code updateStrategy =
 * ALWAYS}); the list reads by name and engine, builtin first.
 */
@Repository
public class ScriptTemplateDao {

    @Resource
    private ScriptTemplateMapper scriptTemplateMapper;

    public void insert(ScriptTemplateEntity entity) {
        scriptTemplateMapper.insert(entity);
    }

    public ScriptTemplateEntity getById(Long id) {
        return scriptTemplateMapper.selectById(id);
    }

    public ScriptTemplateEntity getByName(String name) {
        return scriptTemplateMapper.selectOne(Wrappers.<ScriptTemplateEntity>lambdaQuery().eq(ScriptTemplateEntity::getName, name));
    }

    /** Every template, enabled or not, builtin first then newest — the management list. */
    public List<ScriptTemplateEntity> listAll(String searchText, String engine) {
        return scriptTemplateMapper.selectList(Wrappers.<ScriptTemplateEntity>lambdaQuery()
                .like(StringUtils.isNotBlank(searchText), ScriptTemplateEntity::getName, searchText)
                .eq(StringUtils.isNotBlank(engine), ScriptTemplateEntity::getEngine, engine)
                .orderByDesc(ScriptTemplateEntity::getBuiltin)
                .orderByDesc(ScriptTemplateEntity::getId));
    }

    /** What the interface page offers: enabled only, by engine when given (the engine as stored, upper case — PostgreSQL compares case-sensitively). */
    public List<ScriptTemplateEntity> listEnabled(String engine) {
        return scriptTemplateMapper.selectList(Wrappers.<ScriptTemplateEntity>lambdaQuery()
                .eq(ScriptTemplateEntity::getEnabled, true)
                .eq(StringUtils.isNotBlank(engine), ScriptTemplateEntity::getEngine, StringUtils.upperCase(engine))
                .orderByAsc(ScriptTemplateEntity::getId));
    }

    public void updateById(ScriptTemplateEntity entity) {
        scriptTemplateMapper.updateById(entity);
    }

    public void deleteById(Long id) {
        scriptTemplateMapper.deleteById(id);
    }

    public boolean existsByName(String name) {
        return scriptTemplateMapper.selectCount(Wrappers.<ScriptTemplateEntity>lambdaQuery().eq(ScriptTemplateEntity::getName, name)) > 0;
    }
}
