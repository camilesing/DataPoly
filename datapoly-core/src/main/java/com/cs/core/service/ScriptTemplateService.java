// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import com.cs.core.dto.EntitySearchRequest;
import com.cs.common.dto.ItemParam;
import com.cs.common.enums.ExecuteEngineEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.ScriptDiagnostic;
import com.cs.core.dto.ScriptTemplateSaveRequest;
import com.cs.core.exec.engine.impl.ScriptCompiler;
import com.cs.persistence.util.PageUtils;
import com.cs.persistence.dao.ScriptTemplateDao;
import com.cs.persistence.entity.ScriptTemplateEntity;
import com.cs.persistence.util.JsonUtils;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The script templates' save path (round 3, D1): a name that is unique, an engine of the three, a body that is
 * compiled under the sandbox when it is Groovy (the API script's own save check), parameters as the interface
 * page declares them. A builtin row — one of {@code script-templates.json}, refreshed at every manager start — is
 * neither editable nor deletable (copy it to make it yours); the upsert is idempotent by name.
 */
@Slf4j
@Service
public class ScriptTemplateService {

    public static final List<String> ENGINES = Arrays.asList(ExecuteEngineEnum.SQL.name(),
            ExecuteEngineEnum.SCRIPT.name(), ExecuteEngineEnum.GRAPHQL.name());

    @Resource
    private ScriptTemplateDao scriptTemplateDao;

    public com.cs.common.dto.PageResult<ScriptTemplateEntity> list(EntitySearchRequest request, String engine) {
        // the page of the list, the way every list of the manager does it
        com.cs.common.dto.PageResult page = PageUtils.getPage(
                () -> scriptTemplateDao.listAll(request.getSearchText(), StringUtils.isBlank(engine) ? null : engine.toUpperCase()),
                request.getPage(), request.getSize());
        return page;
    }

    public ScriptTemplateEntity detail(Long id) {
        ScriptTemplateEntity entity = scriptTemplateDao.getById(id);
        if (null == entity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", id);
        }
        return entity;
    }

    public List<ScriptTemplateEntity> listEnabled(String engine) {
        return scriptTemplateDao.listEnabled(StringUtils.isBlank(engine) ? null : engine.toUpperCase());
    }

    public Long create(ScriptTemplateSaveRequest request, String user) {
        validate(request);
        if (scriptTemplateDao.existsByName(request.getName())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.name.taken", request.getName());
        }
        ScriptTemplateEntity entity = toEntity(request, user);
        entity.setBuiltin(false);
        scriptTemplateDao.insert(entity);
        return entity.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(ScriptTemplateSaveRequest request, String user) {
        if (null == request.getId()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "common.id.not.found", (Object) null);
        }
        ScriptTemplateEntity stored = scriptTemplateDao.getById(request.getId());
        if (null == stored) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", request.getId());
        }
        if (Boolean.TRUE.equals(stored.getBuiltin())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.builtin.readonly", stored.getName());
        }
        validate(request);
        if (!stored.getName().equals(request.getName()) && scriptTemplateDao.existsByName(request.getName())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.name.taken", request.getName());
        }
        ScriptTemplateEntity entity = toEntity(request, user);
        entity.setId(stored.getId());
        entity.setBuiltin(false);
        scriptTemplateDao.updateById(entity);
    }

    public void delete(Long id) {
        ScriptTemplateEntity stored = scriptTemplateDao.getById(id);
        if (null == stored) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", id);
        }
        if (Boolean.TRUE.equals(stored.getBuiltin())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.builtin.readonly", stored.getName());
        }
        scriptTemplateDao.deleteById(id);
    }

    /**
     * The built-in templates at every start (round 3, D1): by name, a missing one is inserted, a present one is
     * refreshed to the file's wording — a builtin row cannot be edited, so nobody's change is overwritten. Idempotent.
     */
    public synchronized int upsertBuiltins(List<ScriptTemplateSaveRequest> builtins) {
        int written = 0;
        for (ScriptTemplateSaveRequest builtin : builtins) {
            if (null == builtin || StringUtils.isBlank(builtin.getName())) {
                continue;
            }
            validate(builtin);
            ScriptTemplateEntity entity = toEntity(builtin, "system");
            entity.setBuiltin(true);
            ScriptTemplateEntity stored = scriptTemplateDao.getByName(builtin.getName());
            if (null == stored) {
                scriptTemplateDao.insert(entity);
                written++;
            } else if (Boolean.TRUE.equals(stored.getBuiltin())) {
                entity.setId(stored.getId());
                scriptTemplateDao.updateById(entity);
                written++;
            } else {
                // a user made a template of that name before the builtin existed: theirs stays
                log.info("Script template [{}] is a user's; the builtin of that name is left out", builtin.getName());
            }
        }
        return written;
    }

    private static void validate(ScriptTemplateSaveRequest request) {
        if (null == request || StringUtils.isBlank(request.getName())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.name.required");
        }
        if (request.getName().length() > 64) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.name.too.long");
        }
        if (StringUtils.isBlank(request.getEngine()) || !ENGINES.contains(request.getEngine().toUpperCase())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.engine.invalid");
        }
        if (StringUtils.isBlank(request.getScript())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.script.required");
        }
        if (ExecuteEngineEnum.SCRIPT.name().equals(request.getEngine().toUpperCase())) {
            // the API script's own save check: the body compiles under the sandbox
            List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(request.getScript());
            if (!diagnostics.isEmpty()) {
                ScriptDiagnostic first = diagnostics.get(0);
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.script.invalid",
                        String.valueOf(first.getLine()), String.valueOf(first.getColumn()), first.getMessage());
            }
        }
        if (null != request.getParams()) {
            for (ItemParam param : request.getParams()) {
                if (null == param || StringUtils.isBlank(param.getName())) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.template.param.name.required");
                }
                com.cs.core.util.ParamValidator.checkDeclaration(param);
            }
        }
    }

    private static ScriptTemplateEntity toEntity(ScriptTemplateSaveRequest request, String user) {
        ScriptTemplateEntity entity = new ScriptTemplateEntity();
        entity.setName(request.getName().trim());
        entity.setDescription(StringUtils.trimToNull(request.getDescription()));
        entity.setEngine(request.getEngine().toUpperCase());
        entity.setScript(request.getScript());
        entity.setParams(null == request.getParams() || request.getParams().isEmpty() ? null : JsonUtils.toJsonString(request.getParams()));
        entity.setPostScript(StringUtils.trimToNull(request.getPostScript()));
        entity.setEnabled(!Boolean.FALSE.equals(request.getEnabled()));
        entity.setCreateBy(user);
        entity.setUpdateBy(user);
        return entity;
    }
}
