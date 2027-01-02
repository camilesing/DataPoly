// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.exceptions.ExceptionUtil;
import com.cs.common.consts.Constants;
import com.cs.common.dto.*;
import com.cs.common.dto.ParamValue.BaseParamValue;
import com.cs.common.enums.*;
import com.cs.common.exception.*;
import com.cs.common.service.DisplayRecord;
import com.cs.common.util.I18nUtils;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.dto.*;
import com.cs.core.exec.annotation.Comment;
import com.cs.core.exec.engine.ApiExecutorEngine;
import com.cs.core.exec.engine.ApiExecutorEngineFactory;
import com.cs.core.exec.engine.impl.ScriptCompiler;
import com.cs.core.exec.engine.impl.ScriptExecutorService;
import com.cs.core.exec.logger.DebugExecuteLogger;
import com.cs.core.extension.*;
import com.cs.core.serdes.DateTimeSerDesFactory;
import com.cs.core.util.*;
import com.cs.persistence.dao.*;
import com.cs.persistence.entity.*;
import com.cs.persistence.util.*;
import com.cs.template.GraphqlSdlException;
import com.cs.template.GraphqlSdlTemplate;
import com.cs.template.XmlSqlTemplate;
import com.google.common.base.Charsets;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.*;
import java.util.stream.*;

@Slf4j
@Service
public class ApiAssignmentService {

    /** Width of DATAPOLY_VERSION_COMMIT.description on both engines (MySQL and PostgreSQL DDL). */
    private static final int VERSION_DESCRIPTION_MAX_LENGTH = 256;

    @Resource
    private ApiAssignmentDao apiAssignmentDao;
    @Resource
    private com.cs.persistence.dao.ApiContextDao apiContextDao;
    @Resource
    private ApiOnlineDao apiOnlineDao;
    @Resource
    private VersionCommitDao versionCommitDao;
    @Resource
    private DataSourceDao dataSourceDao;
    @Resource
    private ApiGroupDao apiGroupDao;
    @Resource
    private ApiModuleDao apiModuleDao;
    @Resource
    private DriverLoadService driverLoadService;
    @Autowired(required = false)
    private ApiAssignmentPostProcessors postProcessors = ApiAssignmentPostProcessors.empty();
    /** The manager's registry of the shared script functions: the debug path executes {@code fn.*} through it, and the completion lists what it holds (D5). */
    @Autowired(required = false)
    private com.cs.core.exec.module.ScriptFunctionRegistry functionRegistry;

    /**
     * The script editor's completion catalog: the flat list it has always read (syntax snippets and
     * {@code module.method( )} templates), the modules as structured documents for a completion that knows
     * what follows a module's dot, and the snippets on their own. The flat entries are derived from the
     * structured ones, so the two never disagree.
     */
    public ScriptCompletionCatalog completions() {
        List<ScriptModuleDoc> modules = new ArrayList<>();
        for (Class clazz : ScriptExecutorService.modules) {
            modules.add(moduleDoc(ScriptExecutorService.getModuleVarName(clazz), clazz));
        }
        List<ScriptEditorCompletion> items = new ArrayList<>(ScriptExecutorService.syntax);
        for (ScriptModuleDoc module : modules) {
            for (ScriptMethodDoc method : module.getMethods()) {
                String params = method.getParams().stream()
                        .map(param -> param.getType() + " " + param.getName())
                        .collect(Collectors.joining(","));
                items.add(ScriptEditorCompletion.builder()
                        .meta(method.getDoc())
                        .caption(String.format("%s.%s(%s)", module.getName(), method.getName(), params))
                        .value(String.format("%s.%s( )", module.getName(), method.getName()))
                        .build());
            }
        }
        // the chain objects of db.table (C2): their methods are reached on the chain, not through a binding
        List<ScriptModuleDoc> chains = new ArrayList<>();
        chains.add(moduleDoc("DbWhere", com.cs.core.exec.module.DbWhere.class));
        chains.add(moduleDoc("DbTable", com.cs.core.exec.module.DbTable.class));
        // the shared functions (D5): what the registry holds, broken ones left out; empty without a registry
        List<ScriptFunctionDoc> functions = new ArrayList<>();
        if (null != functionRegistry) {
            for (com.cs.core.exec.module.ScriptFunctionRegistry.CompiledFunction function : functionRegistry.all().values()) {
                if (function.isBroken()) {
                    continue;
                }
                functions.add(ScriptFunctionDoc.builder()
                        .id(function.getEntity().getId())
                        .name(function.getName())
                        .description(function.getEntity().getDescription())
                        .returns(function.getEntity().getReturnType())
                        .parameters(function.getParameters())
                        .build());
            }
        }
        return ScriptCompletionCatalog.builder()
                .items(items)
                .modules(modules)
                .snippets(new ArrayList<>(ScriptExecutorService.syntax))
                .chains(chains)
                .functions(functions)
                .build();
    }

    /** A module's documented methods: the ones carrying {@link Comment}, with their parameters and return type. */
    private static ScriptModuleDoc moduleDoc(String varName, Class clazz) {
        List<ScriptMethodDoc> methods = new ArrayList<>();
        for (Method method : clazz.getMethods()) {
            if (!method.isAnnotationPresent(Comment.class)) {
                continue;
            }
            List<ScriptParamDoc> params = new ArrayList<>();
            for (java.lang.reflect.Parameter parameter : method.getParameters()) {
                params.add(ScriptParamDoc.builder()
                        .type(typeName(parameter.getParameterizedType(), varName))
                        .name(parameter.isAnnotationPresent(Comment.class)
                                ? I18nUtils.getMessage(parameter.getAnnotation(Comment.class).value())
                                : parameter.getName())
                        .doc(parameter.isAnnotationPresent(Comment.class)
                                ? I18nUtils.getMessage(parameter.getAnnotation(Comment.class).value())
                                : null)
                        .build());
            }
            methods.add(ScriptMethodDoc.builder()
                    .name(method.getName())
                    .doc(I18nUtils.getMessage(method.getAnnotation(Comment.class).value()))
                    .returns(typeName(method.getGenericReturnType(), varName))
                    .params(params)
                    .build());
        }
        return ScriptModuleDoc.builder().name(varName).methods(methods).build();
    }

    /**
     * A type as the editor shows it: the JDK's everyday packages dropped, and the self type of a chain
     * ({@code DbWhere<Self>.eq} answers {@code Self}, which is the chain the caller is on) as the owner's name.
     */
    private static String typeName(java.lang.reflect.Type type, String owner) {
        String name = type.getTypeName()
                .replace("java.lang.", "").replace("java.util.", "").replace("java.util.function.", "")
                .replace("java.math.", "").replace("java.sql.", "")
                .replace("com.cs.core.exec.module.", "");
        if (name.equals("T") || name.equals("Self")) {
            return owner;
        }
        return name;
    }

    public List<SqlParamParseResponse> parseSqlParams(String sqlOrXml) {
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        List<SqlParamParseResponse> results = new LinkedList<>();
        Map<String, Boolean> names = template.getParameterNames();
        // First handle plain parameters without dots
        names.forEach(
                (name, isArray) -> {
                    if (!name.contains(".")) {
                        results.add(new SqlParamParseResponse(name, isArray));
                    }
                }
        );
        // Then handle object parameters with dots
        names.forEach(
                (name, isArray) -> {
                    if (name.contains(".")) {
                        int idx = name.indexOf(".");
                        String objName = name.substring(0, idx);
                        String subName = name.substring(idx + 1);
                        Optional<SqlParamParseResponse> parentParam = results.stream()
                                .filter(it -> objName.equals(it.getName()))
                                .findFirst();
                        if (parentParam.isPresent()) {
                            parentParam.get().getChildren().add(new SqlParamParseResponse(subName, isArray));
                        }
                    }
                }
        );
        return results;
    }

    public void debugExecute(ApiDebugExecuteRequest request, HttpServletResponse response) throws IOException {
        debugExecute(request, response, null);
    }

    /**
     * Same, knowing who runs it: the debug session the request names is handed out to its own user only
     * ({@code username} null names a caller without one, who gets no session).
     */
    /** What the script engine answers when its debug session stopped the run. */
    static final String STOPPED_MESSAGE = "Script execute stopped";

    public void debugExecute(ApiDebugExecuteRequest request, HttpServletResponse response, String username)
            throws IOException {
        // Before anything is executed: a format that cannot be serialized must not run the SQL first
        validateFormatMap(request.getFormatMap());
        // the debug session of this run (B2): only the user who opened it may feed it; an unknown id, or one of
        // someone else's, is refused before anything runs
        com.cs.core.exec.debug.DebugSession session = null;
        if (null != request.getDebugSessionId() && !request.getDebugSessionId().isEmpty()) {
            session = com.cs.core.exec.debug.DebugSessionRegistry.getInstance().get(request.getDebugSessionId(), username);
            if (null == session) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.debug.session.not.found");
            }
            if (session.isTerminal() || session.lastSeq() > 1) {
                // one run per session: a second debug into the same session would interleave two traces, and a
                // finished one is a record of a run that is over
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.debug.session.used");
            }
        }
        DataSourceEntity dataSourceEntity = dataSourceDao.getById(request.getDataSourceId());
        if (null == dataSourceEntity) {
            String message = "datasource[id=" + request.getDataSourceId() + " not exist!";
            log.warn("Error for debug, information:{}", message);
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.datasource.not.found", request.getDataSourceId());
        }
        List<ApiContextEntity> scripts = request.getContextList().stream()
                .map(str -> ApiContextEntity.builder().sqlText(str).build())
                .collect(Collectors.toList());
        Map<String, Object> params = new HashMap<>();
        if (!CollectionUtils.isEmpty(request.getParamValues())) {
            List<ParamValue> invalidArgs = new ArrayList<>();
            for (ParamValue paramValue : request.getParamValues()) {
                // the caller's own input is wrong: an argument error (400), not an internal one (500)
                if (StringUtils.isBlank(paramValue.getName())) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "common.parameter.name.blank");
                }
                if (Objects.isNull(paramValue.getType())) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "common.parameter.type.null");
                }
                if (paramValue.getType().isObject()) {
                    if (null != paramValue.getChildren()) {
                        for (BaseParamValue subParamValue : paramValue.getChildren()) {
                            if (Boolean.TRUE.equals(subParamValue.getRequired())) {
                                if (Boolean.TRUE.equals(subParamValue.getIsArray())) {
                                    if (CollectionUtils.isEmpty(subParamValue.getArrayValues())) {
                                        paramValue.setName(String.format("%s->%s", paramValue.getName(), subParamValue.getName()));
                                        invalidArgs.add(paramValue);
                                    }
                                } else {
                                    if (StringUtils.isBlank(subParamValue.getValue())) {
                                        paramValue.setName(String.format("%s->%s", paramValue.getName(), subParamValue.getName()));
                                        invalidArgs.add(paramValue);
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (Boolean.TRUE.equals(paramValue.getRequired())) {
                        if (Boolean.TRUE.equals(paramValue.getIsArray())) {
                            if (CollectionUtils.isEmpty(paramValue.getArrayValues())) {
                                invalidArgs.add(paramValue);
                            }
                        } else {
                            if (StringUtils.isBlank(paramValue.getValue())) {
                                invalidArgs.add(paramValue);
                            }
                        }
                    }
                }
            }
            if (invalidArgs.size() > 0) {
                String msg = "必填参数为空," + invalidArgs.stream().map(
                        p -> (Boolean.TRUE.equals(p.getIsArray()) ? "数组" : "") + "参数'" + p.getName()
                ).collect(Collectors.joining(";"));
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.required.param.empty",
                        invalidArgs.stream().map(
                                p -> (Boolean.TRUE.equals(p.getIsArray()) ? "array " : "") + "param'" + p.getName()
                        ).collect(Collectors.joining(";")));
            }

            for (ParamValue param : request.getParamValues()) {
                String paramName = param.getName();
                ParamTypeEnum type = param.getType();
                try {
                    if (Boolean.TRUE.equals(param.getIsArray())) {
                        if (param.getType().isObject()) {
                            List<Map<String, Object>> collection = new ArrayList<>();
                            if (null != param.getChildren()) {
                                Map<String, Object> objectMap = new HashMap<>(param.getChildren().size());
                                for (BaseParamValue spv : param.getChildren()) {
                                    if (Boolean.TRUE.equals(spv.getIsArray())) {
                                        List<Object> ls = CollectionUtils.isEmpty(spv.getArrayValues())
                                                ? null
                                                : spv.getArrayValues().stream()
                                                .map(item -> spv.getType().getConverter().apply(item))
                                                .collect(Collectors.toList());
                                        objectMap.put(spv.getName(), ls);
                                    } else {
                                        String value = Boolean.TRUE.equals(spv.getRequired())
                                                ? spv.getValue()
                                                : (StringUtils.isNotBlank(spv.getValue()) ? spv.getValue() : spv.getDefaultValue());
                                        Object v = spv.getType().getConverter().apply(value);
                                        objectMap.put(spv.getName(), v);
                                    }
                                }
                                if (objectMap.size() > 0) {
                                    collection.add(objectMap);
                                }
                            }
                            if (collection.size() > 0) {
                                params.put(paramName, collection);
                            }
                        } else {
                            List<Object> ls = CollectionUtils.isEmpty(param.getArrayValues())
                                    ? null
                                    : param.getArrayValues().stream()
                                    .map(item -> type.getConverter().apply(item))
                                    .collect(Collectors.toList());
                            params.put(paramName, ls);
                        }
                    } else {
                        if (type.isObject()) {
                            if (null != param.getChildren()) {
                                Map<String, Object> objectMap = new HashMap<>(4);
                                for (BaseParamValue spv : param.getChildren()) {
                                    if (Boolean.TRUE.equals(spv.getIsArray())) {
                                        List<Object> ls = CollectionUtils.isEmpty(spv.getArrayValues())
                                                ? null
                                                : spv.getArrayValues().stream()
                                                .map(item -> spv.getType().getConverter().apply(item))
                                                .collect(Collectors.toList());
                                        objectMap.put(spv.getName(), ls);
                                    } else {
                                        String value = Boolean.TRUE.equals(spv.getRequired())
                                                ? spv.getValue()
                                                : (StringUtils.isNotBlank(spv.getValue()) ? spv.getValue() : spv.getDefaultValue());
                                        Object v = spv.getType().getConverter().apply(value);
                                        objectMap.put(spv.getName(), v);
                                    }
                                }
                                params.put(paramName, objectMap);
                            }
                        } else {
                            String value = Boolean.TRUE.equals(param.getRequired())
                                    ? param.getValue()
                                    : (StringUtils.isNotBlank(param.getValue()) ? param.getValue() : param.getDefaultValue());
                            params.put(paramName, type.getConverter().apply(value));
                        }
                    }
                } catch (Exception e) {
                    throw new RuntimeException(String.format("[%s] value type invalid, %s", paramName, e.getMessage()));
                }
            }

            List<ParamValue> emptyList = request.getParamValues()
                    .stream().filter(i -> !Boolean.TRUE.equals(i.getIsArray())).filter(i -> StringUtils.isBlank(i.getValue()))
                    .collect(Collectors.toList());
            for (ParamValue paramValue : emptyList) {
                ParamTypeEnum type = paramValue.getType();
                if (!params.containsKey(paramValue.getName())) {
                    if (!Boolean.TRUE.equals(paramValue.getRequired())) {
                        if (Boolean.TRUE.equals(paramValue.getIsArray())) {
                            params.put(paramValue.getName(), Collections.emptyList());
                        } else {
                            params.put(paramValue.getName(), type.getConverter().apply(paramValue.getDefaultValue()));
                        }
                    }
                }
            }
        }

        if (null == request.getNamingStrategy()) {
            request.setNamingStrategy(NamingStrategyEnum.CAMEL_CASE);
        }

        File driverPath = driverLoadService.getVersionDriverFile(dataSourceEntity.getType(), dataSourceEntity.getVersion());

        ResultEntity entity;
        boolean success = false;
        String errorMessage = null;
        Object answer = null;
        List<OutParam> types = null;
        String logs = null;
        Map<String, Object> responseSummary = null;
        // the script's line a run-time failure came from, for the editor's error mark; 0 = none
        int errorLine = 0;
        // the message of a failure, for the session's end: a stopped run reads differently from a failed one
        // the declared validations (round 3, B): a value the regex or the expression refuses is an argument error
        // before anything runs, the same one the gateway path answers
        if (!CollectionUtils.isEmpty(request.getParamValues())) {
            List<String> refused = new ArrayList<>();
            for (ParamValue paramValue : request.getParamValues()) {
                if (null != paramValue.getType() && !paramValue.getType().isObject()
                        && !com.cs.core.util.ParamValidator.isValid(paramValue, params.get(paramValue.getName()))) {
                    refused.add(paramValue.getName());
                }
            }
            if (!refused.isEmpty()) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.param.validation.failed",
                        String.join(";", refused));
            }
        }
        String lastMessage = null;
        long startedAt = System.currentTimeMillis();
        try {
            DebugExecuteLogger.init();
            if (null != session) {
                // the trace starts now: every record and log line the run writes reaches the session as well
                session.install();
            }
            HikariDataSource dataSource = DataSourceUtils.getHikariDataSource(dataSourceEntity, driverPath.getAbsolutePath());
            // printSqlLog is true here on purpose, whatever the executor's print-sql-log says: debugging is
            // troubleshooting, and the switch governs the executor's day-to-day service traffic. The SQL
            // record of the debug response (DebugExecuteLogger) is filled either way; the flag only decides
            // whether SqlJdbcUtils and DbVarModule also write every statement and parameter value to the
            // manager log at INFO. That log is therefore handled as sensitive data (AGENTS.md, section 5).
            ApiExecutorEngine engine = ApiExecutorEngineFactory
                    .getExecutor(request.getEngine(), dataSource, dataSourceEntity.getType(), true);
            engine.setScriptTimeoutSeconds(request.getScriptTimeoutSeconds());
            if (null != session) {
                // the debug compilation's step calls come back here, and the executor hands the future over
                engine.setDebugHook(session);
            }
            engine.setFunctionRegistry(functionRegistry);
            boolean dollarAllowed = SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, request.getDollarAllowed());
            List<Object> results = engine.execute(scripts, params, request.getNamingStrategy(), dollarAllowed);
            // what the script decided about the response through resp: the drawer's Response tab shows it
            com.cs.core.exec.module.ScriptResponseOverride override = engine.getResponseOverride();
            if (null != override && override.isExit()) {
                // the executor answers the script's entity; the debug panel shows it in the same shape
                answer = com.cs.common.dto.ResultEntity.of(override.getExitCode(), override.getExitMessage(),
                        override.getExitData());
            } else {
                answer = results.size() > 1 ? results : (1 == results.size()) ? results.get(0) : null;
                if (ProductTypeEnum.HTTP == dataSourceEntity.getType() && answer instanceof List) {
                    answer = ((List) answer).get(0);
                }
            }
            // the post script (F4) runs as it does online: after the engine's answer, the answer bound as result and
            // the body's resp decisions on top — the drawer shows the answer the gateway would give
            if (com.cs.core.exec.PostScriptRunner.applies(request.getEngine(), request.getPostScript())) {
                ApiExecutorEngine postEngine = ApiExecutorEngineFactory
                        .getExecutor(ExecuteEngineEnum.SCRIPT, dataSource, dataSourceEntity.getType(), true);
                postEngine.setScriptTimeoutSeconds(request.getScriptTimeoutSeconds());
                postEngine.setScriptApiRef("debug#post");
                postEngine.setScriptSource(com.cs.core.dto.ErrorRecord.SOURCE_POST);
                if (null != session) {
                    postEngine.setDebugHook(session);
                }
                postEngine.setFunctionRegistry(functionRegistry);
                com.cs.core.exec.PostScriptRunner.Outcome outcome = com.cs.core.exec.PostScriptRunner.run(postEngine,
                        request.getPostScript(), params, request.getNamingStrategy(), dollarAllowed, answer, override);
                answer = outcome.getOverride().isExit() ? outcome.getEntity() : outcome.getEntity().getData();
                override = outcome.getOverride();
            }
            if (null != override && (override.isExit() || override.isRaw()
                    || null != override.getStatus() || !override.getHeaders().isEmpty())) {
                responseSummary = override.summary();
            }
            types = JacksonUtils.parseFiledTypesAndFillNullAsString(Collections.singletonList(answer));
            logs = Optional.ofNullable(DebugExecuteLogger.get())
                    .orElseGet(ArrayList::new).stream().map(DisplayRecord::getDisplayText)
                    .collect(Collectors.toList()).stream().collect(Collectors.joining("\n\n"));
            Map<String, Object> respMap = new HashMap<>(4);
            respMap.put("answer", answer);
            respMap.put("logs", logs);
            respMap.put("types", types);
            if (null != responseSummary) {
                respMap.put("response", responseSummary);
            }
            entity = ResultEntity.success(respMap);
            success = true;
        } catch (Throwable e) {
            // Throwable, not Exception: the script engine rethrows an Error (a StackOverflowError of a runaway
            // recursion) as is. Catching it keeps every failed debug run in one shape — the failed answer below,
            // and the post-debug hook told about it — where the Error used to escape the method, skip the hook
            // and leave the editor without a ResultEntity
            log.warn("Failed to debug for error:{}", e.getMessage(), e);
            errorMessage = ExceptionUtil.getMessage(e);
            lastMessage = e.getMessage();
            // the failure the script engine placed at a line (a module's failure has none); and the records
            // written before it, so the panel shows what ran up to the failure
            ErrorRecord placed = DebugExecuteLogger.lastError();
            errorLine = null == placed ? 0 : placed.getLine();
            logs = Optional.ofNullable(DebugExecuteLogger.get()).orElseGet(ArrayList::new).stream()
                    .map(DisplayRecord::getDisplayText).collect(Collectors.joining("\n\n"));
            Map<String, Object> failedData = new HashMap<>(3);
            failedData.put("errorLine", errorLine);
            if (null != placed && null != placed.getSource()) {
                // which script failed at that line: the API's own (script) or its post script (post) — the drawer
                // marks the matching editor
                failedData.put("errorSource", placed.getSource());
            }
            failedData.put("logs", logs);
            entity = new ResultEntity<>(ResponseErrorCode.ERROR_INTERNAL_ERROR.getCode(), errorMessage, failedData);
        } finally {
            DebugExecuteLogger.clear();
            if (null != session) {
                // the run is over: the session's terminal state and event, then it stops listening
                boolean stopped = STOPPED_MESSAGE.equals(lastMessage);
                com.cs.core.exec.debug.DebugSessionRegistry.getInstance().end(session, stopped, !success && !stopped,
                        startedAt);
            }
        }

        postProcessors.postDebug(ApiDebugPostContext.builder()
                .request(request)
                .success(success)
                .answer(answer)
                .logs(logs)
                .types(types)
                .errorMessage(errorMessage)
                .elapsedMs(System.currentTimeMillis() - startedAt)
                .build());

        Map<DataTypeFormatEnum, String> formatMap = toFormatMap(request.getFormatMap());
        // Serialize before touching the writer: if a value cannot be serialized, the exception handler
        // still gets a clean response. Calling response.getWriter() first made the handler's
        // getOutputStream() fail ("getWriter() has already been called") and hid the real error.
        String json = JacksonUtils.toJsonStr(entity, formatMap);

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(Charsets.UTF_8.name());
        response.getWriter().append(json);
    }

    public Long createAssignment(ApiAssignmentSaveRequest request) {
        request.setPath(normalizePath(request.getPath()));
        if (StringUtils.isBlank(request.getPath()) || null == request.getMethod()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.path.or.method.required");
        }
        if (null != apiAssignmentDao.getByUk(request.getMethod(), request.getPath())) {
            String message = String.format("path=[%s]%s", request.getMethod().name(), request.getPath());
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, message);
        }
        if (!CollectionUtils.isEmpty(request.getParams())) {
            if (!request.getMethod().isHasBody()) {
                if (request.getParams().stream().anyMatch(i -> ParamLocationEnum.REQUEST_BODY == i.getLocation())) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "api.get.head.no.body");
                }
            }

            // GRAPHQL skips the generic checkValid: its params are the fixed query/variables pair,
            // where variables is an opaque JSON object (OBJECT without children) bound by the engine
            // itself; validateGraphqlAssignment replaces the submitted params with the canonical pair.
            if (ExecuteEngineEnum.GRAPHQL != request.getEngine()) {
                for (ItemParam itemParam : request.getParams()) {
                    itemParam.checkValid(request.getMethod());
                    // the declared validations must be usable: a regex that compiles, an expression that parses, a default that passes
                    com.cs.core.util.ParamValidator.checkDeclaration(itemParam);
                }
            }
        }
        if (!CollectionUtils.isEmpty(request.getOutputs())) {
            for (OutParam outParam : request.getOutputs()) {
                outParam.checkValid();
            }
        }
        if (null == request.getDatasourceId() || null == dataSourceDao.getById(request.getDatasourceId())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "api.invalid.datasourceId");
        }
        if (CollectionUtils.isEmpty(request.getContextList())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.context.list.required");
        }
        validateFormatMap(request.getFormatMap());
        if (ExecuteEngineEnum.GRAPHQL == request.getEngine()) {
            validateGraphqlAssignment(request);
        }
        if (null == request.getNamingStrategy()) {
            request.setNamingStrategy(NamingStrategyEnum.CAMEL_CASE);
        }
        if (null == request.getCacheKeyType()) {
            request.setCacheKeyType(CacheKeyTypeEnum.NONE);
        }
        if (request.getCacheKeyType().isUseCache()) {
            if (Optional.ofNullable(request.getCacheExpireSeconds()).orElse(0L) <= 0) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.invalid.cache.expire.seconds");
            }
            if (CacheKeyTypeEnum.SPEL == request.getCacheKeyType()) {
                if (StringUtils.isBlank(request.getCacheKeyExpr())) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.spel.cache.key.required");
                }
            }
            if (CacheKeyTypeEnum.AUTO == request.getCacheKeyType()) {
                request.setCacheKeyExpr(null);
            }
        } else {
            request.setCacheExpireSeconds(0L);
            request.setCacheKeyExpr(null);
        }

        validateDollarSubstitution("create", request.getName(), request.getOpen(), request.getEngine(),
                request.getDollarAllowed(), request.getContextList());
        validateScripts("create", request.getName(), request.getEngine(), request.getContextList());
        validateScriptTimeout(request.getScriptTimeoutSeconds());
        validatePostScript("create", request.getName(), request.getEngine(), request.getPostScript());
        List<ApiContextEntity> contextList = getContextListEntity(request.getContextList());

        ApiAssignmentEntity assignmentEntity = new ApiAssignmentEntity();
        assignmentEntity.setGroupId(request.getGroupId());
        assignmentEntity.setModuleId(request.getModuleId());
        assignmentEntity.setDatasourceId(request.getDatasourceId());
        assignmentEntity.setName(request.getName());
        assignmentEntity.setDescription(request.getDescription());
        assignmentEntity.setMethod(request.getMethod());
        assignmentEntity.setPath(request.getPath());
        assignmentEntity.setOpen(Optional.ofNullable(request.getOpen()).orElse(false));
        assignmentEntity.setAlarm(Optional.ofNullable(request.getAlarm()).orElse(false));
        assignmentEntity.setDollarAllowed(Optional.ofNullable(request.getDollarAllowed()).orElse(false));
        assignmentEntity.setScriptTimeoutSeconds(request.getScriptTimeoutSeconds());
        // blank clears: the whole row is replaced on update (updateStrategy ALWAYS)
        assignmentEntity.setPostScript(StringUtils.trimToNull(request.getPostScript()));
        assignmentEntity.setContentType(request.getContentType());
        assignmentEntity.setParams(request.getParams());
        assignmentEntity.setOutputs(request.getOutputs());
        assignmentEntity.setEngine(request.getEngine());
        assignmentEntity.setContextList(contextList);
        assignmentEntity.setResponseFormat(toFormatMap(request.getFormatMap()));
        assignmentEntity.setNamingStrategy(request.getNamingStrategy());
        assignmentEntity.setFlowStatus(Optional.ofNullable(request.getFlowStatus()).orElse(false));
        assignmentEntity.setFlowGrade(request.getFlowGrade());
        assignmentEntity.setFlowCount(request.getFlowCount());
        assignmentEntity.setCacheKeyType(request.getCacheKeyType());
        assignmentEntity.setCacheKeyExpr(request.getCacheKeyExpr());
        assignmentEntity.setCacheExpireSeconds(Optional.ofNullable(request.getCacheExpireSeconds()).orElse(0L));

        apiAssignmentDao.insert(assignmentEntity);
        return assignmentEntity.getId();
    }

    public void updateAssignment(ApiAssignmentSaveRequest request) {
        request.setPath(normalizePath(request.getPath()));
        if (StringUtils.isBlank(request.getPath()) || null == request.getMethod()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.path.or.method.required");
        }
        ApiAssignmentEntity exists = apiAssignmentDao.getById(request.getId(), false);
        if (null == exists) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", request.getId());
        }
        if (exists.getMethod() != request.getMethod()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.cannot.update.method");
        }
        // rows written before this normalization kept their leading slash: both sides are read without it
        if (!StringUtils.equals(normalizePath(exists.getPath()), request.getPath())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.cannot.update.path");
        }
        if (CollectionUtils.isEmpty(request.getContextList())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.sql.text.list.required");
        }
        if (!CollectionUtils.isEmpty(request.getParams())) {
            if (!request.getMethod().isHasBody()) {
                if (request.getParams().stream().anyMatch(i -> ParamLocationEnum.REQUEST_BODY == i.getLocation())) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "api.get.head.no.body");
                }
            }
            // Same GRAPHQL exemption as createAssignment: the fixed pair is canonical, variables is
            // an opaque object and gets replaced by validateGraphqlAssignment before persisting.
            if (ExecuteEngineEnum.GRAPHQL != request.getEngine()) {
                for (ItemParam itemParam : request.getParams()) {
                    itemParam.checkValid(exists.getMethod());
                    com.cs.core.util.ParamValidator.checkDeclaration(itemParam);
                }
            }
        }
        if (!CollectionUtils.isEmpty(request.getOutputs())) {
            for (OutParam outParam : request.getOutputs()) {
                outParam.checkValid();
            }
        }
        if (null == request.getDatasourceId() || null == dataSourceDao.getById(request.getDatasourceId())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "api.invalid.datasourceId");
        }
        if (null == request.getNamingStrategy()) {
            request.setNamingStrategy(NamingStrategyEnum.CAMEL_CASE);
        }
        if (null == request.getCacheKeyType()) {
            request.setCacheKeyType(CacheKeyTypeEnum.NONE);
        }

        if (request.getCacheKeyType().isUseCache()) {
            if (Optional.ofNullable(request.getCacheExpireSeconds()).orElse(0L) <= 0) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.invalid.cache.expire.seconds");
            }
            if (CacheKeyTypeEnum.SPEL == request.getCacheKeyType()) {
                if (StringUtils.isBlank(request.getCacheKeyExpr())) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.spel.cache.key.required");
                }
            }
            if (CacheKeyTypeEnum.AUTO == request.getCacheKeyType()) {
                request.setCacheKeyExpr(null);
            }
        } else {
            request.setCacheExpireSeconds(0L);
            request.setCacheKeyExpr(null);
        }

        if (ExecuteEngineEnum.GRAPHQL == request.getEngine()) {
            validateGraphqlAssignment(request);
        }
        validateFormatMap(request.getFormatMap());
        validateDollarSubstitution("update", request.getName(), request.getOpen(), request.getEngine(),
                request.getDollarAllowed(), request.getContextList());
        validateScripts("update", request.getName(), request.getEngine(), request.getContextList());
        validateScriptTimeout(request.getScriptTimeoutSeconds());
        validatePostScript("update", request.getName(), request.getEngine(), request.getPostScript());
        List<ApiContextEntity> contextList = getContextListEntity(request.getContextList());

        ApiAssignmentEntity assignmentEntity = new ApiAssignmentEntity();
        assignmentEntity.setId(request.getId());
        assignmentEntity.setGroupId(request.getGroupId());
        assignmentEntity.setModuleId(request.getModuleId());
        assignmentEntity.setDatasourceId(request.getDatasourceId());
        assignmentEntity.setName(request.getName());
        assignmentEntity.setDescription(request.getDescription());
        //assignmentEntity.setMethod(request.getMethod());
        //assignmentEntity.setPath(request.getPath());
        assignmentEntity.setOpen(Optional.ofNullable(request.getOpen()).orElse(false));
        assignmentEntity.setAlarm(Optional.ofNullable(request.getAlarm()).orElse(false));
        assignmentEntity.setDollarAllowed(Optional.ofNullable(request.getDollarAllowed()).orElse(false));
        assignmentEntity.setScriptTimeoutSeconds(request.getScriptTimeoutSeconds());
        // blank clears: the whole row is replaced on update (updateStrategy ALWAYS)
        assignmentEntity.setPostScript(StringUtils.trimToNull(request.getPostScript()));
        assignmentEntity.setContentType(request.getContentType());
        assignmentEntity.setParams(request.getParams());
        assignmentEntity.setOutputs(request.getOutputs());
        assignmentEntity.setEngine(request.getEngine());
        assignmentEntity.setContextList(contextList);
        assignmentEntity.setResponseFormat(toFormatMap(request.getFormatMap()));
        assignmentEntity.setNamingStrategy(request.getNamingStrategy());
        assignmentEntity.setFlowStatus(Optional.ofNullable(request.getFlowStatus()).orElse(false));
        assignmentEntity.setFlowGrade(request.getFlowGrade());
        assignmentEntity.setFlowCount(request.getFlowCount());
        assignmentEntity.setCacheKeyType(request.getCacheKeyType());
        assignmentEntity.setCacheKeyExpr(request.getCacheKeyExpr());
        assignmentEntity.setCacheExpireSeconds(Optional.ofNullable(request.getCacheExpireSeconds()).orElse(0L));

        apiAssignmentDao.update(assignmentEntity);

        postProcessors.postUpdate(ApiUpdatePostContext.builder()
                .request(request)
                .entity(assignmentEntity)
                .build());
    }

    /**
     * GRAPHQL engine save-time contract: exactly one SDL document, POST-only, and the fixed
     * query/variables request parameters replace whatever was submitted (the real arguments live
     * inside the GraphQL document and are declared by the SDL itself).
     */
    private static void validateGraphqlAssignment(ApiAssignmentSaveRequest request) {
        if (request.getContextList().size() != 1) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.graphql.context.single");
        }
        if (HttpMethodEnum.POST != request.getMethod()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.graphql.method.post");
        }
        try {
            new GraphqlSdlTemplate(request.getContextList().get(0)).validate();
        } catch (GraphqlSdlException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.graphql.sdl.invalid", e.getMessage());
        }
        request.setParams(graphqlFixedParams());
    }

    private static List<ItemParam> graphqlFixedParams() {
        ItemParam query = new ItemParam();
        query.setName(Constants.PARAM_GRAPHQL_QUERY);
        query.setType(ParamTypeEnum.STRING);
        query.setLocation(ParamLocationEnum.REQUEST_BODY);
        query.setRequired(true);
        query.setRemark("GraphQL query document");
        ItemParam variables = new ItemParam();
        variables.setName(Constants.PARAM_GRAPHQL_VARIABLES);
        variables.setType(ParamTypeEnum.OBJECT);
        variables.setLocation(ParamLocationEnum.REQUEST_BODY);
        variables.setRequired(false);
        variables.setRemark("GraphQL variables object");
        variables.setChildren(Collections.emptyList());
        return new ArrayList<>(Arrays.asList(query, variables));
    }

    /**
     * ${} policy at save/publish time (S3): SQL/GraphQL templates containing ${} are refused unless the API
     * explicitly opted in through {@code dollarAllowed=true}; open=true public APIs still get a runtime warning
     * because public APIs may additionally force-forbid ${} (open-dollar-forbidden).
     */
    private static void validateDollarSubstitution(String action, String apiName, Boolean open,
                                                   ExecuteEngineEnum engine, Boolean dollarAllowed,
                                                   List<String> contextList) {
        boolean sqlEngine = ExecuteEngineEnum.SQL == engine || ExecuteEngineEnum.GRAPHQL == engine;
        if (!sqlEngine || CollectionUtils.isEmpty(contextList)) {
            return;
        }
        boolean hasDollar = contextList.stream().anyMatch(XmlSqlTemplate::containsDollarToken);
        if (!hasDollar) {
            return;
        }
        if (!Boolean.TRUE.equals(dollarAllowed)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.sql.dollar.not.allowed");
        }
        if (Boolean.TRUE.equals(open)) {
            log.warn("API [{}] on {}: open API SQL uses dollar substitution which will be rejected at runtime, "
                    + "use hash parameterization instead", apiName, action);
        }
    }

    /** The upper bound of DATAPOLY_API_ASSIGNMENT.script_timeout_seconds (int): a day, which also catches milliseconds typed as seconds. */
    private static final long SCRIPT_TIMEOUT_MAX_SECONDS = 86400L;

    /** The per-API script timeout: null means the global one; anything else is 1 to a day. */
    private static void validateScriptTimeout(Long seconds) {
        if (null != seconds && (seconds <= 0 || seconds > SCRIPT_TIMEOUT_MAX_SECONDS)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.invalid.script.timeout.seconds");
        }
    }

    /**
     * SCRIPT engine contract at save and publish time: every script compiles under the sandbox, or the action is
     * refused with the position and the reason of the first error. Until now a syntax error and a sandbox refusal
     * alike surfaced only at the first debug or online call. Import goes through {@link #createAssignment}. An
     * update replaces the whole row, so an API whose stored script no longer compiles has to be fixed in the script
     * before anything else about it can be edited (CHANGELOG, upgrade note).
     */
    private static void validateScripts(String action, String apiName, ExecuteEngineEnum engine,
                                        List<String> contextList) {
        if (ExecuteEngineEnum.SCRIPT != engine || CollectionUtils.isEmpty(contextList)) {
            return;
        }
        for (String script : contextList) {
            List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(script);
            if (diagnostics.isEmpty()) {
                continue;
            }
            ScriptDiagnostic first = diagnostics.get(0);
            // the reason is left out of the log on purpose: it quotes the refused expression, i.e. script text
            log.warn("API [{}] on {}: script does not compile at line {}, column {}{}", apiName, action,
                    position(first.getLine()), position(first.getColumn()),
                    first.isSandbox() ? " (sandbox refusal)" : "");
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.script.invalid",
                    position(first.getLine()), position(first.getColumn()), first.getMessage());
        }
    }

    /**
     * The post script's contract at save and publish time (F4): on the SQL and GraphQL engines a non-blank post
     * script compiles under the sandbox — the same check as the SCRIPT engine's own script, with the same refusal
     * naming the first error's position and reason; the SCRIPT engine ignores the column (its script already
     * answers), so a post script there is neither validated nor run. An update replaces the whole row, so the
     * column goes back as the request gives it: blank clears it.
     */
    private static void validatePostScript(String action, String apiName, ExecuteEngineEnum engine, String postScript) {
        if (ExecuteEngineEnum.SCRIPT == engine || StringUtils.isBlank(postScript)) {
            return;
        }
        List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(postScript);
        if (diagnostics.isEmpty()) {
            return;
        }
        ScriptDiagnostic first = diagnostics.get(0);
        log.warn("API [{}] on {}: post script does not compile at line {}, column {}{}", apiName, action,
                position(first.getLine()), position(first.getColumn()),
                first.isSandbox() ? " (sandbox refusal)" : "");
        throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.script.invalid",
                position(first.getLine()), position(first.getColumn()), first.getMessage());
    }

    private static String position(int value) {
        return value > 0 ? String.valueOf(value) : "?";
    }

    private static List<String> sqlTexts(List<ApiContextEntity> contextList) {
        if (CollectionUtils.isEmpty(contextList)) {
            return Collections.emptyList();
        }
        return contextList.stream().map(ApiContextEntity::getSqlText)
                .filter(Objects::nonNull).collect(Collectors.toList());
    }

    /**
     * Compiles a script without running it, for the editor and the admin MCP tool: the check the save and publish
     * paths apply ({@link #validateScripts}), answered as diagnostics instead of a refusal.
     */
    public ScriptValidateResponse validateScript(String script) {
        List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(script);
        return ScriptValidateResponse.builder().ok(diagnostics.isEmpty()).diagnostics(diagnostics).build();
    }

    public ApiAssignmentDetailResponse detailAssignment(Long id) {
        ApiAssignmentEntity assignmentEntity = apiAssignmentDao.getById(id, true);
        if (null == assignmentEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "id=" + id);
        }
        return buildAssignmentDetail(assignmentEntity);
    }

    private ApiAssignmentDetailResponse buildAssignmentDetail(ApiAssignmentEntity assignmentEntity) {
        ApiAssignmentDetailResponse response = new ApiAssignmentDetailResponse();
        BeanUtil.copyProperties(assignmentEntity, response);
        ApiIdVersion ver = apiOnlineDao.filterOnline(assignmentEntity.getId());
        response.setStatus(null != ver);
        if (response.getStatus()) {
            response.setVersion(ver.getVersion());
            response.setCommitId(ver.getCommitId());
        }
        response.setSqlList(assignmentEntity.getContextList());
        List<DataTypeFormatMapValue> formatMap = new ArrayList<>();

        for (Map.Entry<DataTypeFormatEnum, String> entry : assignmentEntity.getResponseFormat().entrySet()) {
            formatMap.add(
                    DataTypeFormatMapValue.builder()
                            .key(entry.getKey())
                            .value(entry.getValue())
                            .remark(entry.getKey().getRemark())
                            .build());
        }
        response.setFormatMap(formatMap);
        return response;
    }

    public void deleteAssignment(Long id) {
        ApiAssignmentEntity assignmentEntity = apiAssignmentDao.getById(id, false);
        if (null != assignmentEntity) {
            if (null != apiOnlineDao.getByApiId(assignmentEntity.getId())) {
                throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_ALREADY_USED, "api assignment is online.");
            }
            apiAssignmentDao.deleteById(id);
        }
    }

    public void publish(AssignmentPublishRequest request) {
        ApiAssignmentEntity assignmentEntity = apiAssignmentDao.getById(request.getId(), true);
        if (null == assignmentEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "api assignment is not exists.");
        }
        String description = request.getDescription();
        // DATAPOLY_VERSION_COMMIT.description is varchar(256) on both engines: one character more and the
        // database answers "data too long" (a 500) rather than a parameter error. The admin MCP tool
        // dp_api_publish reaches this method without the Bean Validation the HTTP controller applies.
        if (null != description && description.length() > VERSION_DESCRIPTION_MAX_LENGTH) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "description must not exceed " + VERSION_DESCRIPTION_MAX_LENGTH + " characters");
        }
        validateDollarSubstitution("publish", assignmentEntity.getName(), assignmentEntity.getOpen(),
                assignmentEntity.getEngine(), assignmentEntity.getDollarAllowed(),
                sqlTexts(assignmentEntity.getContextList()));
        validateScripts("publish", assignmentEntity.getName(), assignmentEntity.getEngine(),
                sqlTexts(assignmentEntity.getContextList()));
        // the post script beside it (F4): a row written before the check, or by hand, is compiled before it is frozen into a version
        validatePostScript("publish", assignmentEntity.getName(), assignmentEntity.getEngine(),
                assignmentEntity.getPostScript());
        String content = JsonUtils.toJsonString(assignmentEntity);
        versionCommitDao.createVersion(assignmentEntity.getId(), description, content);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deployAssignment(Long id, Long commitId) {
        ApiAssignmentEntity assignmentEntity = apiAssignmentDao.getById(id, false);
        if (null == assignmentEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "api assignment is not exists.");
        }
        VersionCommitEntity commitEntity =
                (Optional.ofNullable(commitId).orElse(0L) > 0)
                        ? versionCommitDao.getByCommitId(commitId)
                        : versionCommitDao.getLatestVersion(assignmentEntity.getId());
        requireOwnedCommit(assignmentEntity.getId(), commitId, commitEntity);
        String content = commitEntity.getContent();
        ApiAssignmentEntity onlineAssignment = JsonUtils.toBeanObject(content, ApiAssignmentEntity.class);
        validateDollarSubstitution("deploy", onlineAssignment.getName(), onlineAssignment.getOpen(),
                onlineAssignment.getEngine(), onlineAssignment.getDollarAllowed(),
                sqlTexts(onlineAssignment.getContextList()));
        ApiOnlineEntity onlineEntity = ApiOnlineEntity.builder()
                .name(onlineAssignment.getName())
                .method(onlineAssignment.getMethod())
                .path(onlineAssignment.getPath())
                .apiId(assignmentEntity.getId())
                .groupId(onlineAssignment.getGroupId())
                .moduleId(onlineAssignment.getModuleId())
                .datasourceId(onlineAssignment.getDatasourceId())
                .open(onlineAssignment.getOpen())
                .alarm(onlineAssignment.getAlarm())
                .flowStatus(onlineAssignment.getFlowStatus())
                .commitId(commitEntity.getId())
                .version(commitEntity.getVersion())
                .content(commitEntity.getContent())
                .build();
        apiOnlineDao.upsert(onlineEntity);
    }

    public void retireAssignment(Long id) {
        ApiAssignmentEntity assignmentEntity = apiAssignmentDao.getById(id, false);
        if (null != assignmentEntity) {
            apiOnlineDao.deleteByApiId(id);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateGroup(Long groupId, List<Long> ids) {
        if (null == groupId || null == apiGroupDao.getById(groupId)) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", groupId);
        }
        apiAssignmentDao.resetGroupByGroupId(groupId);
        apiOnlineDao.resetGroupByGroupId(groupId);
        apiAssignmentDao.updateGroup(groupId, ids);
        apiOnlineDao.updateGroup(groupId, ids);
    }

    public PageResult<ApiAssignmentBaseResponse> listAll(AssignmentSearchRequest request) {
        Map<Long, String> moduleIdNameMap = apiModuleDao.listAll().stream()
                .collect(Collectors.toMap(ApiModuleEntity::getId, ApiModuleEntity::getName));
        Map<Long, String> groupIdNameMap = apiGroupDao.listAll().stream()
                .collect(Collectors.toMap(ApiGroupEntity::getId, ApiGroupEntity::getName));
        Supplier<List<ApiAssignmentEntity>> method = () -> searchAll(request);
        PageResult pageResult = PageUtils.getPage(method, request.getPage(), request.getSize());
        if (!CollectionUtils.isEmpty(pageResult.getData())) {
            List<ApiAssignmentEntity> assignmentEntities = pageResult.getData();
            List<ApiAssignmentBaseResponse> responseList = new ArrayList<>();
            List<Long> apiIds = assignmentEntities.stream().map(ApiAssignmentEntity::getId).collect(Collectors.toList());
            Map<Long, ApiIdVersion> onlineVerMap = apiOnlineDao.filterOnline(apiIds).stream()
                    .collect(Collectors.toMap(ApiIdVersion::getApiId, Function.identity(), (a, b) -> a));
            for (ApiAssignmentEntity assignmentEntity : assignmentEntities) {
                ApiAssignmentBaseResponse response = new ApiAssignmentBaseResponse();
                BeanUtil.copyProperties(assignmentEntity, response);
                response.setModuleName(moduleIdNameMap.get(assignmentEntity.getModuleId()));
                response.setGroupName(groupIdNameMap.get(assignmentEntity.getGroupId()));
                response.setPath(ApiPathUtils.getFullPath(response.getPath()));
                response.setStatus(onlineVerMap.containsKey(assignmentEntity.getId()));
                if (response.getStatus()) {
                    response.setCommitId(onlineVerMap.get(assignmentEntity.getId()).getCommitId());
                    response.setVersion(onlineVerMap.get(assignmentEntity.getId()).getVersion());
                }

                responseList.add(response);
            }
            pageResult.setData(responseList);
        }
        return pageResult;
    }

    /** The LIKE escape character of ApiContextMapper.searchByContent; the pattern built here names nothing else. */
    static final char LIKE_ESCAPE = '!';

    /**
     * The keyword's LIKE pattern: % on both sides, and the keyword's own %, _ and the escape character taken
     * literally — a search for "100%" finds the text 100%, not every text starting with 100. The escape is
     * ! (see the mapper), not the backslash MySQL and PostgreSQL read differently.
     */
    static String likePattern(String keyword) {
        StringBuilder pattern = new StringBuilder(keyword.length() + 8);
        for (int i = 0; i < keyword.length(); i++) {
            char c = keyword.charAt(i);
            if (c == '%' || c == '_' || c == LIKE_ESCAPE) {
                pattern.append(LIKE_ESCAPE);
            }
            pattern.append(c);
        }
        return "%" + pattern + "%";
    }

    /**
     * Content search: every SCRIPT / SQL / GraphQL text (DATAPOLY_API_CONTEXT.sql_text) that contains the
     * keyword literally, by engine when one is given. The database does the matching with LIKE; the matching
     * line and its snippet are cut here — the first line holding the keyword, its first 80 characters. A text
     * is one hit whatever the number of its matches; an API appears once per matching context.
     */
    public List<ApiContentSearchResponse> searchContent(ApiContentSearchRequest request) {
        String keyword = null == request.getKeyword() ? "" : request.getKeyword().trim();
        if (keyword.isEmpty() || keyword.length() > ApiContentSearchRequest.MAX_KEYWORD_LENGTH) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.content.search.keyword");
        }
        String engine = null == request.getEngine() ? null : request.getEngine().name();
        List<ApiContextEntity> contexts = apiContextDao.searchByContent(likePattern(keyword), engine);
        if (contexts.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> apiIds = contexts.stream().map(ApiContextEntity::getApiId).distinct().collect(Collectors.toList());
        Map<Long, ApiAssignmentEntity> assignments = apiAssignmentDao.getByIds(apiIds).stream()
                .collect(Collectors.toMap(ApiAssignmentEntity::getId, Function.identity(), (a, b) -> a));
        Map<Long, ApiIdVersion> online = apiOnlineDao.filterOnline(apiIds).stream()
                .collect(Collectors.toMap(ApiIdVersion::getApiId, Function.identity(), (a, b) -> a));
        List<ApiContentSearchResponse> hits = new ArrayList<>();
        for (ApiContextEntity context : contexts) {
            ApiAssignmentEntity assignment = assignments.get(context.getApiId());
            if (null == assignment) {
                // a context without its assignment: a row on its way out, not a hit
                continue;
            }
            int[] lineOf = {0};
            String snippet = snippet(context.getSqlText(), keyword, lineOf);
            ApiIdVersion version = online.get(assignment.getId());
            hits.add(ApiContentSearchResponse.builder()
                    .apiId(assignment.getId())
                    .name(assignment.getName())
                    .path(ApiPathUtils.getFullPath(assignment.getPath()))
                    .engine(assignment.getEngine())
                    .online(null != version)
                    .commitId(null == version ? null : version.getCommitId())
                    .line(lineOf[0])
                    .snippet(snippet)
                    .build());
        }
        return hits;
    }

    /**
     * The first line holding the keyword (its number lands in {@code lineOf}, 1-based; the first non-empty line
     * stands in when the database's LIKE matched where {@code String.contains} does not — a case-insensitive
     * collation, say) and its first 80 characters.
     */
    static String snippet(String text, String keyword, int[] lineOf) {
        lineOf[0] = 0;
        String[] lines = null == text ? new String[0] : text.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(keyword)) {
                return cut(lines[i], i + 1, lineOf);
            }
        }
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].trim().isEmpty()) {
                return cut(lines[i], i + 1, lineOf);
            }
        }
        return "";
    }

    private static String cut(String line, int number, int[] lineOf) {
        lineOf[0] = number;
        String trimmed = line.trim();
        return trimmed.length() > ApiContentSearchRequest.SNIPPET_LENGTH
                ? trimmed.substring(0, ApiContentSearchRequest.SNIPPET_LENGTH) : trimmed;
    }

    public PageResult<ApiAssignmentBaseResponse> search(ApiOnlineSearchRequest request) {
        Map<Long, String> moduleIdNameMap = apiModuleDao.listAll().stream()
                .collect(Collectors.toMap(ApiModuleEntity::getId, ApiModuleEntity::getName));
        Map<Long, String> groupIdNameMap = apiGroupDao.listAll().stream()
                .collect(Collectors.toMap(ApiGroupEntity::getId, ApiGroupEntity::getName));
        Supplier<List<ApiAssignmentEntity>> method = () ->
                apiOnlineDao.searchAll(null, request.getModuleIds(),
                        null, request.getSearchText());
        PageResult pageResult = PageUtils.getPage(method, request.getPage(), request.getSize());
        if (!CollectionUtils.isEmpty(pageResult.getData())) {
            List<ApiAssignmentEntity> assignmentEntities = pageResult.getData();
            List<ApiAssignmentBaseResponse> responseList = new ArrayList<>();
            List<Long> apiIds = assignmentEntities.stream().map(ApiAssignmentEntity::getId).collect(Collectors.toList());
            Map<Long, ApiIdVersion> onlineVerMap = apiOnlineDao.filterOnline(apiIds).stream()
                    .collect(Collectors.toMap(ApiIdVersion::getApiId, Function.identity(), (a, b) -> a));
            for (ApiAssignmentEntity assignmentEntity : assignmentEntities) {
                ApiAssignmentBaseResponse response = new ApiAssignmentBaseResponse();
                BeanUtil.copyProperties(assignmentEntity, response);
                response.setModuleName(moduleIdNameMap.get(assignmentEntity.getModuleId()));
                response.setGroupName(groupIdNameMap.get(assignmentEntity.getGroupId()));
                response.setPath(ApiPathUtils.getFullPath(response.getPath()));
                response.setStatus(onlineVerMap.containsKey(assignmentEntity.getId()));
                if (response.getStatus()) {
                    response.setCommitId(onlineVerMap.get(assignmentEntity.getId()).getCommitId());
                    response.setVersion(onlineVerMap.get(assignmentEntity.getId()).getVersion());
                }

                responseList.add(response);
            }
            pageResult.setData(responseList);
        }
        return pageResult;
    }

    /**
     * A draft and an online interface are two views of one DATAPOLY_API_ASSIGNMENT row: "online" is the existence
     * of that api's record in DATAPOLY_API_ONLINE (its api_id is a cascade FK and deleting an online api is
     * rejected), so all three states of the flag (null, true, false) are served by the assignment table alone.
     */
    private List<ApiAssignmentEntity> searchAll(AssignmentSearchRequest request) {
        return apiAssignmentDao.searchAll(request.getGroupId(), request.getModuleId(),
                request.getOpen(), request.getDollarAllowed(), request.getSearchText(), request.getOnline());
    }

    private List<ApiContextEntity> getContextListEntity(List<String> contextList) {
        List<ApiContextEntity> sqlList = contextList.stream()
                .filter(StringUtils::isNotBlank)
                .map(s -> new ApiContextEntity(s))
                .collect(Collectors.toList());
        return sqlList;
    }

    private VersionCommitResponse buildVersionCommitResponse(VersionCommitEntity commitEntity, Long currCommitId) {
        VersionCommitResponse response = new VersionCommitResponse();
        response.setCommitId(commitEntity.getId());
        response.setVersion(commitEntity.getVersion());
        response.setDescription(commitEntity.getDescription());
        response.setApiId(commitEntity.getBizId());
        response.setOnline(Objects.equals(commitEntity.getId(), currCommitId));
        response.setCreateTime(commitEntity.getCreateTime());
        return response;
    }

    /**
     * The one spelling of a stored path: no leading slash. Applied first thing on create and on update, so
     * the duplicate lookup, the insert and the "path unchanged" comparison all read the same value — the
     * lookup used to see the raw "/orders" while the row held "orders", the lookup passed and the insert
     * then hit the unique key as a 500.
     */
    private static String normalizePath(String path) {
        String value = StringUtils.defaultString(path);
        int start = 0;
        while (start < value.length() && '/' == value.charAt(start)) {
            start++;
        }
        return value.substring(start);
    }

    public List<VersionCommitResponse> listVersions(Long bizId) {
        ApiAssignmentEntity assignmentEntity = apiAssignmentDao.getById(bizId, false);
        if (null == assignmentEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", bizId);
        }
        Long commitId = apiOnlineDao.getCommitIdByUk(assignmentEntity.getMethod(), assignmentEntity.getPath());
        return versionCommitDao.getVersionList(bizId, false)
                .stream().map(one -> buildVersionCommitResponse(one, commitId))
                .collect(Collectors.toList());
    }

    public VersionDetailResponse showVersion(Long commitId) {
        VersionCommitEntity commitEntity = versionCommitDao.getByCommitId(commitId);
        if (null == commitEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "api.version.commit.not.found", commitId);
        }
        String content = commitEntity.getContent();
        ApiAssignmentEntity assignmentEntity = JsonUtils.toBeanObject(content, ApiAssignmentEntity.class);
        // online is a property of the version — the commit the API is serving right now, the same judge
        // listVersions applies. Reading the API's "deployed at all" flag instead marked every historical
        // version of a deployed API as online.
        Long onlineCommitId = apiOnlineDao.getCommitIdByUk(assignmentEntity.getMethod(), assignmentEntity.getPath());
        VersionDetailResponse response = new VersionDetailResponse();
        BeanUtil.copyProperties(buildVersionCommitResponse(commitEntity, onlineCommitId), response);
        response.setDetail(buildAssignmentDetail(assignmentEntity));
        return response;
    }

    public void revertVersion(Long bizId, Long commitId) {
        VersionCommitEntity commitEntity = requireOwnedCommit(bizId, commitId, versionCommitDao.getByCommitId(commitId));
        ApiAssignmentEntity assignmentEntity = JsonUtils.toBeanObject(commitEntity.getContent(), ApiAssignmentEntity.class);
        assignmentEntity.setId(bizId);
        if (null == assignmentEntity.getDollarAllowed()) {
            assignmentEntity.setDollarAllowed(Boolean.FALSE);
        }
        validateDollarSubstitution("revert", assignmentEntity.getName(), assignmentEntity.getOpen(),
                assignmentEntity.getEngine(), assignmentEntity.getDollarAllowed(),
                sqlTexts(assignmentEntity.getContextList()));
        apiAssignmentDao.update(assignmentEntity);
    }

    /**
     * The submitted format list as the map the entity carries. A missing list means "no format
     * configured": it used to be dereferenced straight away, an NPE on save and — on the debug path —
     * an NPE after the SQL had already run. An entry whose key is set but whose value is null is kept
     * as the empty string: every serializer reads a blank as "no format" and falls back to its default,
     * the same as an input the editor panel left empty, whereas the collecting map refused the null value
     * itself — an NPE, i.e. a 500, on save.
     */
    private static Map<DataTypeFormatEnum, String> toFormatMap(List<DataTypeFormatMapValue> formatMap) {
        if (CollectionUtils.isEmpty(formatMap)) {
            return new HashMap<>();
        }
        return formatMap.stream()
                .filter(v -> null != v.getKey())
                .collect(Collectors.toMap(DataTypeFormatMapValue::getKey,
                        v -> null == v.getValue() ? "" : v.getValue(), (a, b) -> a));
    }

    /**
     * Largest scale magnitude accepted for BIG_DECIMAL. {@code BigDecimal.setScale} materializes a number
     * that carries exactly that many digits (a positive scale) or a power of ten of that size (a negative one)
     * on every response the API writes: a scale of a hundred million ran for 19 seconds and then died with an
     * OutOfMemoryError in a 96 MB heap, and the int extremes fail on the spot with an ArithmeticException.
     * 1000 digits is far beyond any display need and harmless at run time.
     */
    static final int MAX_ABS_DECIMAL_SCALE = 1000;

    /**
     * Rejects formats that cannot work at run time. The serializers compile a pattern only while a
     * response is being written, so an illegal date/time pattern was saved happily and then failed
     * every single call of the API. The trial below mirrors the run-time construction exactly (see
     * {@code DateTimeSerDesFactory} and the serializers it creates — a new serializer needs its case
     * here): none of them compiles anything in its constructor, the java.sql flavors compile a
     * {@code SimpleDateFormat} in {@code serialize()} and the java.time flavors call
     * {@code DateTimeFormatter.ofPattern} there, so exactly those calls are repeated here, with the
     * same blank-to-default fallback. Nothing stricter: no format that works today is refused. The one
     * addition is the magnitude bound on the BIG_DECIMAL scale ({@link #MAX_ABS_DECIMAL_SCALE}), which
     * is not a format that works but one that hangs.
     */
    static void validateFormatMap(List<DataTypeFormatMapValue> formatMap) {
        if (null == formatMap) {
            return;
        }
        for (DataTypeFormatMapValue item : formatMap) {
            if (null == item || null == item.getKey()) {
                continue;
            }
            DataTypeFormatEnum key = item.getKey();
            String value = item.getValue();
            try {
                String pattern = StringUtils.defaultIfBlank(value, key.getDefaultPattern());
                switch (key) {
                    case DATE, TIME, TIMESTAMP:
                        new SimpleDateFormat(pattern);
                        break;
                    case LOCAL_DATE, LOCAL_DATE_TIME, INSTANT:
                        DateTimeFormatter.ofPattern(pattern);
                        break;
                    case BIG_DECIMAL:
                        // NumberValueSerializer hands the parsed integer to BigDecimal.setScale: text that does
                        // not parse applies no scale at all (the database precision is kept) and a negative
                        // scale is legal there (it rounds away digits), so neither is refused — only a scale
                        // that would run away
                        int scale = NumberUtils.toInt(value, 0);
                        if (Math.abs((long) scale) > MAX_ABS_DECIMAL_SCALE) {
                            throw new NumberFormatException("scale out of range: " + scale);
                        }
                        break;
                    default:
                        // USE_SYSTEM_RESPONSE_FORMAT is a switch, not a pattern: "false" means data only
                        // and anything else means the system envelope, so no value of it can fail at run time
                        break;
                }
            } catch (RuntimeException e) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "api.response.format.invalid", key, value);
            }
        }
    }

    /**
     * Verify the version record exists and belongs to the target API (A3): prevents deploying/rolling back another API's version content onto this API,
     * and removes the NPE when commitId is invalid or was never published.
     */
    static VersionCommitEntity requireOwnedCommit(Long assignmentId, Long commitId, VersionCommitEntity commitEntity) {
        if (null == commitEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "api.version.commit.not.found", commitId);
        }
        if (!Objects.equals(commitEntity.getBizId(), assignmentId)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "api.version.commit.not.belong", commitId, assignmentId);
        }
        return commitEntity;
    }
}
