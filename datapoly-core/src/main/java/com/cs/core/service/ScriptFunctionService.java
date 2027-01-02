// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import com.cs.common.consts.Constants;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.util.I18nUtils;
import com.cs.core.dto.ScriptDiagnostic;
import com.cs.core.dto.ScriptFunctionResponse;
import com.cs.core.dto.ScriptFunctionSaveRequest;
import com.cs.core.dto.ScriptFunctionUsageResponse;
import com.cs.core.exec.engine.impl.ScriptCompiler;
import com.cs.core.exec.engine.impl.ScriptExecutorService;
import com.cs.core.exec.module.FunctionParameter;
import com.cs.core.exec.module.ScriptFunctionRegistry;
import com.cs.persistence.dao.ApiAssignmentDao;
import com.cs.persistence.dao.ApiContextDao;
import com.cs.persistence.dao.ScriptFunctionDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.ScriptFunctionEntity;
import com.cs.persistence.util.JsonUtils;
import com.cs.persistence.util.PageUtils;
import com.cs.common.dto.PageResult;
import com.cs.core.dto.EntitySearchRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The shared script functions' management (D3): what the editor saves, lists and inspects. The save path is the
 * sandbox's: a body that does not compile or that the sandbox refuses is rejected with its line and reason
 * ({@link ScriptCompiler#check}, the same check the API script's save applies); the name must be a plain
 * lowercase identifier that reads apart from every module variable and from Groovy's keywords, and once the
 * function exists the name is fixed — an update that carries another name is refused.
 *
 * <p>The registry both services execute through is the one the manager holds (the debug path's); a save
 * invalidates it so the editor's very next debug sees the new body, while the executor's registry picks it up
 * within its own refresh interval.
 */
@Slf4j
@Service
public class ScriptFunctionService {

    /** The name: lowercase first, then letters, digits and underscores; at most 64. */
    static final Pattern NAME = Pattern.compile("[a-z][A-Za-z0-9_]*");
    static final int NAME_MAX = 64;
    static final int SNIPPET = 80;

    @Resource
    private ScriptFunctionDao scriptFunctionDao;
    @Resource
    private ApiContextDao apiContextDao;
    @Resource
    private ApiAssignmentDao apiAssignmentDao;
    /** The manager's registry (the debug path's); null when the service wired none, the saves are still validated. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ScriptFunctionRegistry functionRegistry;

    public PageResult<ScriptFunctionResponse> list(EntitySearchRequest request) {
        // the page of entities becomes the page of responses in place, the way every list of the manager does it
        PageResult page = PageUtils.getPage(
                () -> scriptFunctionDao.listAll(request.getSearchText()), request.getPage(), request.getSize());
        List<ScriptFunctionResponse> responses = new ArrayList<>();
        if (null != page.getData()) {
            for (Object entity : (List<?>) page.getData()) {
                responses.add(toResponse((ScriptFunctionEntity) entity));
            }
        }
        page.setData(responses);
        return page;
    }

    public ScriptFunctionResponse detail(Long id) {
        ScriptFunctionEntity entity = scriptFunctionDao.getById(id);
        if (null == entity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "script.function.not.found", id);
        }
        return toResponse(entity);
    }

    public Long create(ScriptFunctionSaveRequest request, String user) {
        String name = validate(request, null);
        ScriptFunctionEntity entity = new ScriptFunctionEntity();
        entity.setName(name);
        apply(entity, request);
        entity.setEnabled(null == request.getEnabled() || request.getEnabled());
        entity.setCreateBy(user);
        entity.setUpdateBy(user);
        if (scriptFunctionDao.existsByName(name)) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, "script.function.name.taken", name);
        }
        scriptFunctionDao.insert(entity);
        invalidate();
        return entity.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(ScriptFunctionSaveRequest request, String user) {
        if (null == request.getId()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.id.required");
        }
        ScriptFunctionEntity stored = scriptFunctionDao.getById(request.getId());
        if (null == stored) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "script.function.not.found", request.getId());
        }
        // the name is the function's identity to every caller: an update cannot change it
        if (null != request.getName() && !stored.getName().equals(request.getName().trim())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.rename.refused", stored.getName());
        }
        String name = validate(request, stored);
        ScriptFunctionEntity entity = new ScriptFunctionEntity();
        entity.setId(stored.getId());
        entity.setName(name);
        apply(entity, request);
        // the whole row is replaced: the audit columns the request does not carry are written back as they were
        entity.setEnabled(null == request.getEnabled() ? stored.getEnabled() : request.getEnabled());
        entity.setCreateBy(stored.getCreateBy());
        entity.setUpdateBy(user);
        scriptFunctionDao.updateById(entity);
        invalidate();
    }

    public void delete(Long id) {
        if (null == scriptFunctionDao.getById(id)) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "script.function.not.found", id);
        }
        scriptFunctionDao.deleteById(id);
        invalidate();
    }

    /**
     * The APIs whose script calls the function: the SCRIPT contexts holding {@code fn.<name>(} as text, with the
     * first matching line and its head — the same literal match the content search is, so the listing is a hint
     * for the editor (a call built dynamically is not seen).
     */
    public List<ScriptFunctionUsageResponse> usages(Long id) {
        ScriptFunctionEntity entity = scriptFunctionDao.getById(id);
        if (null == entity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "script.function.not.found", id);
        }
        String needle = "fn." + entity.getName() + "(";
        String pattern = "%" + escapeLike(needle) + "%";
        List<ApiContextEntity> contexts = apiContextDao.searchByContent(pattern, "SCRIPT");
        List<ScriptFunctionUsageResponse> usages = new ArrayList<>();
        if (contexts.isEmpty()) {
            return usages;
        }
        java.util.Map<Long, ApiAssignmentEntity> apis = new java.util.HashMap<>();
        for (ApiAssignmentEntity api : apiAssignmentDao.getByIds(contexts.stream().map(ApiContextEntity::getApiId).distinct()
                .collect(java.util.stream.Collectors.toList()))) {
            apis.put(api.getId(), api);
        }
        for (ApiContextEntity context : contexts) {
            ApiAssignmentEntity api = apis.get(context.getApiId());
            if (null == api || null == context.getSqlText() || !context.getSqlText().contains(needle)) {
                // the database matched a collation variant the text does not hold: not a usage
                continue;
            }
            String[] lines = context.getSqlText().split("\r?\n", -1);
            int line = 0;
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains(needle)) {
                    line = i + 1;
                    break;
                }
            }
            String snippet = line > 0 ? lines[line - 1].trim() : "";
            if (snippet.length() > SNIPPET) {
                snippet = snippet.substring(0, SNIPPET);
            }
            usages.add(ScriptFunctionUsageResponse.builder()
                    .apiId(api.getId()).name(api.getName()).path(api.getPath())
                    .engine(null == api.getEngine() ? null : api.getEngine().name())
                    .line(line).snippet(snippet).build());
        }
        return usages;
    }

    /** The compiled state of a body as the editor would save it: the validate endpoint's answer. */
    public List<ScriptDiagnostic> validateScript(String script) {
        return ScriptCompiler.check(script);
    }

    // ------------------------------------------------------------------ the save path

    /** Refuses what the editor must not save; answers the trimmed name. */
    private String validate(ScriptFunctionSaveRequest request, ScriptFunctionEntity stored) {
        if (StringUtils.isBlank(request.getName())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.name.required");
        }
        String name = request.getName().trim();
        if (name.length() > NAME_MAX || !NAME.matcher(name).matches()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.name.invalid", name);
        }
        if (isModuleName(name) || GROOVY_KEYWORDS.contains(name)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.name.reserved", name);
        }
        if (null == request.getParameters()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.parameters.required");
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (FunctionParameter parameter : request.getParameters()) {
            if (null == parameter || StringUtils.isBlank(parameter.getName()) || !IDENTIFIER.matcher(parameter.getName().trim()).matches()) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.param.invalid");
            }
            if (!seen.add(parameter.getName().trim())) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.param.duplicate", parameter.getName());
            }
        }
        if (StringUtils.isBlank(request.getScript())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.script.required");
        }
        List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(request.getScript());
        if (!diagnostics.isEmpty()) {
            ScriptDiagnostic first = diagnostics.get(0);
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.function.script.invalid",
                    first.getLine(), first.getColumn(), first.getMessage());
        }
        return name;
    }

    private static void apply(ScriptFunctionEntity entity, ScriptFunctionSaveRequest request) {
        entity.setDescription(StringUtils.trimToNull(request.getDescription()));
        entity.setReturnType(StringUtils.trimToNull(request.getReturnType()));
        List<FunctionParameter> parameters = new ArrayList<>();
        for (FunctionParameter parameter : request.getParameters()) {
            FunctionParameter copy = FunctionParameter.builder()
                    .name(parameter.getName().trim())
                    .type(StringUtils.trimToNull(parameter.getType()))
                    .required(Boolean.TRUE.equals(parameter.getRequired()))
                    .defaultValue(StringUtils.trimToNull(parameter.getDefaultValue()))
                    .remark(StringUtils.trimToNull(parameter.getRemark()))
                    .build();
            parameters.add(copy);
        }
        entity.setParameters(JsonUtils.toJsonString(parameters));
        entity.setScript(request.getScript());
    }

    private void invalidate() {
        if (null != functionRegistry) {
            functionRegistry.invalidate();
        }
    }

    static ScriptFunctionResponse toResponse(ScriptFunctionEntity entity) {
        return ScriptFunctionResponse.builder()
                .id(entity.getId()).name(entity.getName()).description(entity.getDescription()).returnType(entity.getReturnType())
                .parameters(ScriptFunctionRegistry.parametersOf(entity)).script(entity.getScript()).enabled(entity.getEnabled())
                .createBy(entity.getCreateBy()).updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime()).updateTime(entity.getUpdateTime())
                .build();
    }

    private static boolean isModuleName(String name) {
        for (Class module : ScriptExecutorService.modules) {
            if (name.equals(ScriptExecutorService.getModuleVarName(module))) {
                return true;
            }
        }
        return false;
    }

    private static final java.util.Set<String> GROOVY_KEYWORDS = java.util.Collections.unmodifiableSet(new java.util.HashSet<>(
            java.util.Arrays.asList("as", "assert", "break", "case", "catch", "class", "const", "continue", "def", "default", "do",
                    "else", "enum", "extends", "false", "finally", "for", "goto", "if", "implements", "import", "in",
                    "instanceof", "interface", "new", "null", "package", "return", "super", "switch", "this", "throw",
                    "throws", "trait", "true", "try", "while", "var", "it")));

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    /** A literal LIKE: % and _ and ! taken as themselves (the escape the content search uses). */
    static String escapeLike(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
