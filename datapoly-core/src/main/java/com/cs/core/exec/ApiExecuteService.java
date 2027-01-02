// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec;

import com.fasterxml.jackson.core.JsonProcessingException;
import cn.hutool.crypto.digest.DigestUtil;
import com.cs.cache.*;
import com.cs.common.consts.Constants;
import com.cs.common.dto.*;
import com.cs.common.enums.*;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.common.exception.*;
import com.cs.common.util.I18nUtils;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.exec.engine.ApiExecutorEngine;
import com.cs.core.exec.engine.ApiExecutorEngineFactory;
import com.cs.core.exec.extractor.HttpRequestBodyExtractor;
import com.cs.core.exec.logger.RequestParamLogger;
import com.cs.core.util.*;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.*;
import com.cs.persistence.util.JsonUtils;
import com.google.common.collect.Lists;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.*;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ApiExecuteService {

    @Resource
    private CacheFactory cacheFactory;
    @Resource
    private DataSourceDao dataSourceDao;
    @Resource
    private ExecutorMetadataCache executorMetadataCache;
    @Resource
    private DriverLoadService driverLoadService;
    @Resource
    private List<HttpRequestBodyExtractor> requestBodyExtractors;
    /** The shared script functions ({@code fn}); optional so a context without the bean still executes SQL and GraphQL. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.cs.core.exec.module.ScriptFunctionRegistry functionRegistry;
    /** Default of {@code datapoly.script.req.max-file-bytes}: the files of one request, altogether, a script may read into memory. */
    static final long DEFAULT_MAX_FILE_BYTES = 10L * 1024 * 1024;
    /**
     * The uploaded files of one request altogether, in bytes (F3); the initializer is the default, Spring
     * overwrites it from {@code datapoly.script.req.max-file-bytes} (0 or less: no limit of the script's own).
     */
    @org.springframework.beans.factory.annotation.Value("${datapoly.script.req.max-file-bytes:10485760}")
    private long maxFileBytes = DEFAULT_MAX_FILE_BYTES;

    private DistributedCache getDistributedCache() {
        return cacheFactory.getDistributedCache(Constants.CACHE_NAME_API_RESPONSE);
    }

    private String getCacheKeyValue(ApiAssignmentEntity config, Map<String, Object> paramValues) {
        String key = allParamsKey(paramValues);
        if (CacheKeyTypeEnum.SPEL == config.getCacheKeyType()) {
            String evaluated = SpelUtils.getExpressionValue(config.getCacheKeyExpr(), paramValues);
            // An expression that cannot be evaluated comes back as its own text — one key for every
            // such request whatever its parameters, i.e. one request answered from another's response.
            // Fall back to the key that covers all parameters instead.
            key = config.getCacheKeyExpr().equals(evaluated) ? key : evaluated;
        }
        return buildCacheKey(Constants.getResourceName(config.getMethod().name(), config.getPath()),
                config.getCommitId(), key);
    }

    private static String allParamsKey(Map<String, Object> paramValues) {
        return DigestUtil.sha256Hex(JsonUtils.toJsonString(new TreeMap<>(paramValues)));
    }

    /**
     * Response cache key is versioned with the online commitId (A5): after deploying a new version, old cache keys become unreachable immediately,
     * and stale entries are reclaimed naturally by the existing per-entry TTL (cacheExpireSeconds).
     */
    static String buildCacheKey(String resourceName, Long commitId, String rawKey) {
        return resourceName + ":" + Optional.ofNullable(commitId).orElse(0L) + ":" + rawKey;
    }

    public ResultEntity<Object> execute(ApiAssignmentEntity config, HttpServletRequest request, boolean printSqlLog) {
        return executeWithResponse(config, request, printSqlLog).getEntity();
    }

    public ResultEntity<Object> execute(ApiAssignmentEntity config, Map<String, Object> paramValues,
                                        boolean printSqlLog) {
        return execute(config, paramValues, printSqlLog, null, null);
    }

    /** An execution's answer and what the script decided about the response around it. */
    public static final class ExecutedResponse {
        private final ResultEntity<Object> entity;
        private final com.cs.core.exec.module.ScriptResponseOverride override;

        ExecutedResponse(ResultEntity<Object> entity, com.cs.core.exec.module.ScriptResponseOverride override) {
            this.entity = entity;
            this.override = override;
        }

        /** The pair as a caller would hold it; the servlet's tests build one without an execution. */
        public static ExecutedResponse of(ResultEntity<Object> entity,
                                         com.cs.core.exec.module.ScriptResponseOverride override) {
            return new ExecutedResponse(entity, override);
        }

        public ResultEntity<Object> getEntity() {
            return entity;
        }

        /** Never null: an override that decided nothing when the engine is not the script engine. */
        public com.cs.core.exec.module.ScriptResponseOverride getOverride() {
            return override;
        }
    }

    /**
     * The servlet's entry: the answer plus the script's response override, for the caller to write the raw body,
     * the redirect or the status and headers. {@link #execute} is this with the override dropped — the MCP tool
     * and every other caller that serializes a ResultEntity.
     */
    public ExecutedResponse executeWithResponse(ApiAssignmentEntity config, HttpServletRequest request, boolean printSqlLog) {
        String resourceName = Constants.getResourceName(config.getMethod().name(), config.getPath());
        try {
            List<ItemParam> invalidArgs = new ArrayList<>();
            // a multipart/form-data body (F3): its form fields join the parameters the way a form body's do, its
            // files go to the request view for req.getFile / getFiles and never into the parameters — read here,
            // once: the stream cannot be read twice, and a file over the limit is refused before anything runs
            com.cs.core.exec.extractor.MultipartRequestBody multipart =
                    com.cs.core.exec.extractor.MultipartRequestBody.isMultipart(request)
                            ? com.cs.core.exec.extractor.MultipartRequestBody.read(request, maxFileBytes) : null;
            Map<String, Object> bodyMap = null == multipart ? getRequestBodyMap(request) : multipart.getFields();
            Map<String, Object> paramValues = mergeParameters(request, config.getParams(), invalidArgs, bodyMap);
            RequestParamLogger.set(paramValues);
            if (invalidArgs.size() > 0) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, convertInvalidArgs(invalidArgs));
            }
            return executeWithResponse(config, paramValues, printSqlLog,
                    null == multipart ? com.cs.core.exec.module.RequestView.of(request)
                            : com.cs.core.exec.module.RequestView.of(request, multipart.getFiles()), bodyMap);
        } catch (IOException e) {
            log.warn("Failed read input body parameters for {}, error:{}", resourceName, e.getMessage());
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, e);
        } catch (RuntimeException e) {
            if (e.getCause() instanceof JsonProcessingException) {
                log.warn("Malformed JSON body for {}", resourceName);
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.body.json.invalid");
            }
            throw e;
        }
    }

    public ExecutedResponse executeWithResponse(ApiAssignmentEntity config, Map<String, Object> paramValues,
                                                boolean printSqlLog,
                                                com.cs.core.exec.module.RequestView requestView, Object rawBody) {
        if (!config.getCacheKeyType().isUseCache()) {
            return doExecuteWithOverride(config, paramValues, printSqlLog, requestView, rawBody);
        }
        // the cache is asked first, so a hit runs no script at all: a cached answer is served as it was stored
        // (the script's status and headers of that run are not stored with it, a hit carries none)
        String key = getCacheKeyValue(config, paramValues);
        DistributedCache cache = getDistributedCache();
        ResultEntity cached = cache.get(key, ResultEntity.class);
        if (null != cached) {
            String resourceName = Constants.getResourceName(config.getMethod().name(), config.getPath());
            log.info("Execute for {} find cache response by cacheKey={}", resourceName, key);
            return new ExecutedResponse(cached, new com.cs.core.exec.module.ScriptResponseOverride());
        }
        ExecutedResponse answer = doExecuteWithOverride(config, paramValues, printSqlLog, requestView, rawBody);
        // a raw body or a redirect is not a ResultEntity and never enters the response cache, whose values are;
        // the next request for the same key runs the script again
        if (!answer.getOverride().isRaw()) {
            cache.put(key, answer.getEntity(), config.getCacheExpireSeconds(), TimeUnit.SECONDS);
        }
        return answer;
    }

    private ExecutedResponse doExecuteWithOverride(ApiAssignmentEntity config, Map<String, Object> paramValues,
                                                  boolean printSqlLog,
                                                  com.cs.core.exec.module.RequestView requestView, Object rawBody) {
        return doExecute(getDataSourceEntity(config), config, paramValues, printSqlLog, requestView, rawBody);
    }

    /**
     * Same, with the request context for the script's {@code req} module: the view of the request (null for none)
     * and the body its extractor parsed. The response cache wraps the whole execution as before; what the script
     * decided about the response is dropped here — {@link #executeWithResponse} is the entry that keeps it.
     */
    public ResultEntity<Object> execute(ApiAssignmentEntity config, Map<String, Object> paramValues,
                                        boolean printSqlLog, com.cs.core.exec.module.RequestView requestView,
                                        Object rawBody) {
        return executeWithResponse(config, paramValues, printSqlLog, requestView, rawBody).getEntity();
    }

    private DataSourceEntity getDataSourceEntity(ApiAssignmentEntity config) {
        // Local short-TTL metadata cache (A2): datasource config changes take effect within one TTL at most; negative results are also cached as NOT_EXISTS
        DataSourceEntity dsEntity = executorMetadataCache.getDataSource(config.getDatasourceId(),
                () -> dataSourceDao.getById(config.getDatasourceId()));
        if (null == dsEntity) {
            String message = I18nUtils.getMessage("common.datasource.not.found", config.getDatasourceId());
            log.warn("Error for handle api[id={}],information:{}", config.getId(), message);
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, message);
        }
        return dsEntity;
    }

    private ExecutedResponse doExecute(DataSourceEntity dsEntity, ApiAssignmentEntity config,
                                       Map<String, Object> paramValues, boolean printSqlLog,
                                       com.cs.core.exec.module.RequestView requestView, Object rawBody) {
        File driverPath = driverLoadService.getVersionDriverFile(dsEntity.getType(), dsEntity.getVersion());
        HikariDataSource dataSource = DataSourceUtils.getHikariDataSource(dsEntity, driverPath.getAbsolutePath());
        // per-API opt-in (default off) + open=true public APIs forcibly forbid ${} literal substitution (S3);
        // the global switch can tighten this to all APIs
        boolean dollarSubstitutionAllowed = SqlTemplateGuard.isDollarSubstitutionAllowed(
                config.getOpen(), config.getDollarAllowed());
        ApiExecutorEngine engine = ApiExecutorEngineFactory
                .getExecutor(config.getEngine(), dataSource, dsEntity.getType(), printSqlLog);
        engine.setScriptTimeoutSeconds(config.getScriptTimeoutSeconds());
        engine.setScriptApiRef(config.getId() + "/" + config.getName());
        engine.setRequestContext(requestView, rawBody);
        engine.setFunctionRegistry(functionRegistry);
        List<Object> results = engine
                .execute(config.getContextList(), paramValues, config.getNamingStrategy(), dollarSubstitutionAllowed);
        com.cs.core.exec.module.ScriptResponseOverride override = engine.getResponseOverride();
        if (null == override) {
            override = new com.cs.core.exec.module.ScriptResponseOverride();
        }
        if (override.isExit()) {
            // the script's own answer: its code, its message, its data — not an exception, so no ERROR stack and
            // no failure alarm (the HTTP status is 200 unless the script set one)
            return new ExecutedResponse(ResultEntity.of(override.getExitCode(), override.getExitMessage(),
                    override.getExitData()), override);
        }
        // The single result as it is, null included: a script whose last statement has no value really
        // answers [null], and Stream.findAny() throws a NullPointerException on a null element — which
        // used to turn an empty answer into a 500
        Object answer = results.size() > 1 ? results : (results.isEmpty() ? null : results.get(0));
        if (ProductTypeEnum.HTTP == dsEntity.getType() && answer instanceof List) {
            List<?> rows = (List<?>) answer;
            // one row is the answer and several keep the first (pinned behaviour); a response without any
            // row is an empty answer, not an IndexOutOfBoundsException
            answer = rows.isEmpty() ? new ArrayList<>() : rows.get(0);
        }
        // the post script (F4): on the SQL and GraphQL engines, after the engine answered and before the cache is
        // written, a Groovy body sees the answer as `result` with every module at hand; its non-null answer replaces
        // the answer, null keeps it — forgetting the return never turns the result into null
        if (PostScriptRunner.applies(config.getEngine(), config.getPostScript())) {
            return runPostScript(dsEntity, config, paramValues, printSqlLog, requestView, rawBody, answer, override);
        }
        return new ExecutedResponse(ResultEntity.success(answer), override);
    }

    /**
     * The post script's run (F4), online: the same script path an API's own script takes — the script engine, the
     * pool, the API's timeout, the request's req/resp context, the API ref with a {@code #post} suffix in its log
     * lines. What the body answers is {@link PostScriptRunner}'s, the one place; a raw body or a redirect in the
     * outcome's override keeps the answer out of the response cache, which the caller reads off that override.
     */
    private ExecutedResponse runPostScript(DataSourceEntity dsEntity, ApiAssignmentEntity config,
                                           Map<String, Object> paramValues, boolean printSqlLog,
                                           com.cs.core.exec.module.RequestView requestView, Object rawBody,
                                           Object answer, com.cs.core.exec.module.ScriptResponseOverride override) {
        File driverPath = driverLoadService.getVersionDriverFile(dsEntity.getType(), dsEntity.getVersion());
        HikariDataSource dataSource = DataSourceUtils.getHikariDataSource(dsEntity, driverPath.getAbsolutePath());
        boolean dollarSubstitutionAllowed = SqlTemplateGuard.isDollarSubstitutionAllowed(
                config.getOpen(), config.getDollarAllowed());
        ApiExecutorEngine engine = ApiExecutorEngineFactory
                .getExecutor(ExecuteEngineEnum.SCRIPT, dataSource, dsEntity.getType(), printSqlLog);
        engine.setScriptTimeoutSeconds(config.getScriptTimeoutSeconds());
        engine.setScriptApiRef(config.getId() + "/" + config.getName() + "#post");
        engine.setRequestContext(requestView, rawBody);
        engine.setFunctionRegistry(functionRegistry);
        // a failure of the body is recorded as the post script's, so the debug editor marks the right one
        engine.setScriptSource(com.cs.core.dto.ErrorRecord.SOURCE_POST);
        PostScriptRunner.Outcome outcome = PostScriptRunner.run(engine, config.getPostScript(), paramValues,
                config.getNamingStrategy(), dollarSubstitutionAllowed, answer, override);
        return ExecutedResponse.of(outcome.getEntity(), outcome.getOverride());
    }

    private String convertInvalidArgs(List<ItemParam> invalidArgs) {
        return I18nUtils.getMessage("api.invalid.param")
                + ","
                + invalidArgs.stream()
                .map(
                        p ->
                                (Boolean.TRUE.equals(p.getIsArray()) ? I18nUtils.getMessage("api.param.array") : "")
                                        + I18nUtils.getMessage("api.param.name", new Object[]{p.getName()})
                                        + p.getLocation().getIn())
                .collect(Collectors.joining(";"));
    }

    // package-private for the centralized same-package tests
    Map<String, Object> mergeParameters(HttpServletRequest request, List<ItemParam> params,
                                        List<ItemParam> invalidArgs) throws IOException {
        return mergeParameters(request, params, invalidArgs, getRequestBodyMap(request));
    }

    /** Same, with the body map the caller parsed already: the request stream can be read once. */
    Map<String, Object> mergeParameters(HttpServletRequest request, List<ItemParam> params,
                                        List<ItemParam> invalidArgs, Map<String, Object> bodyMap) throws IOException {
        if (CollectionUtils.isEmpty(params)) {
            return Collections.emptyMap();
        }

        // the values the declared validations refuse (round 3, B): the same 400 as a type failure, named by reason
        List<ItemParam> refusedByValidation = new ArrayList<>();
        Map<String, Object> map = new HashMap<>(params.size());
        for (ItemParam param : params) {
            String name = param.getName();
            ParamTypeEnum type = param.getType();
            ParamLocationEnum location = param.getLocation();
            // null-safe: treat a missing flag as false instead of an unboxing NPE
            boolean isArray = Boolean.TRUE.equals(param.getIsArray());
            boolean required = Boolean.TRUE.equals(param.getRequired());
            String defaultValue = param.getDefaultValue();
            if (location == ParamLocationEnum.REQUEST_HEADER) {
                List<String> headerValues = Collections.list(request.getHeaders(name));
                List<Object> hv = new ArrayList<>(headerValues.size());
                boolean accepted = true;
                for (String headerValue : headerValues) {
                    // short-circuit: one rejected value is enough, the request is answered 400 anyway
                    accepted = accepted && convert(param, headerValue, hv, invalidArgs, refusedByValidation);
                }
                if (isArray) {
                    if (headerValues.isEmpty()) {
                        if (required) {
                            invalidArgs.add(param);
                        }
                    } else if (accepted) {
                        map.put(name, hv);
                    }
                } else {
                    if (headerValues.isEmpty()) {
                        if (required) {
                            invalidArgs.add(param);
                        } else {
                            putConverted(map, name, param, defaultValue, invalidArgs, refusedByValidation);
                        }
                    } else if (accepted) {
                        map.put(name, hv.get(0));
                    }
                }
            } else if (location == ParamLocationEnum.REQUEST_BODY) {
                Object paramValue = bodyMap.get(name);
                if (!isArray && !type.isObject() && paramValue instanceof List) {
                    // a scalar may arrive as a one-element array ({"id": [9]}); an empty one, or one
                    // whose first element is null, carries no value at all
                    List<?> values = (List<?>) paramValue;
                    paramValue = values.isEmpty() ? null : values.get(0);
                }
                if (null == paramValue) {
                    if (required) {
                        invalidArgs.add(param);
                    } else {
                        if (!isArray) {
                            putConverted(map, name, param, defaultValue, invalidArgs, refusedByValidation);
                        }
                    }
                } else {
                    if (isArray) {
                        List<Object> values = (paramValue instanceof List)
                                ? (List) paramValue
                                : Lists.newArrayList(paramValue);
                        if (type.isObject()) {
                            map.put(name, values);
                        } else {
                            List<Object> hv = new ArrayList<>(values.size());
                            boolean accepted = true;
                            for (Object v : values) {
                                // a null element ([null]) reads as the empty string a form submits
                                accepted = accepted && convert(param, null == v ? "" : v.toString(), hv, invalidArgs, refusedByValidation);
                            }
                            if (accepted) {
                                map.put(name, hv);
                            }
                        }
                    } else {
                        if (type.isObject()) {
                            Map<String, Object> objectMap = (paramValue instanceof Map)
                                    ? (Map<String, Object>) paramValue
                                    : new HashMap<>();
                            map.put(name, objectMap);
                        } else {
                            putConverted(map, name, param, paramValue.toString(), invalidArgs, refusedByValidation);
                        }
                    }
                }
            } else {
                if (isArray) {
                    String[] values = request.getParameterValues(name);
                    if (ArrayUtils.isNotEmpty(values)) {
                        List<Object> list = new ArrayList<>(values.length);
                        boolean accepted = true;
                        for (String value : values) {
                            accepted = accepted && convert(param, value, list, invalidArgs, refusedByValidation);
                        }
                        if (accepted) {
                            map.put(name, list);
                        }
                    } else {
                        if (required) {
                            invalidArgs.add(param);
                        }
                    }
                } else {
                    String value = request.getParameter(name);
                    if (StringUtils.isEmpty(value)) {
                        if (required) {
                            invalidArgs.add(param);
                        } else {
                            putConverted(map, name, param, defaultValue, invalidArgs, refusedByValidation);
                        }
                    } else {
                        putConverted(map, name, param, value, invalidArgs, refusedByValidation);
                    }
                }
            }
        }
        if (!refusedByValidation.isEmpty() && invalidArgs.isEmpty()) {
            // a type failure (invalidArgs) is the caller's to report first; the validation one names the parameters
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.param.validation.failed",
                    refusedByValidation.stream().map(ItemParam::getName).collect(Collectors.joining(";")));
        }
        return map;
    }

    /**
     * Runs the declared converter on one raw value and appends the result. A value the type cannot
     * hold ("abc" for LONG, unparsable JSON for OBJECT) is reported as an invalid argument, so the
     * request is answered 400 — the raw converter exception used to end in a 500 plus a failure alarm.
     * A value the type holds but the declared validation refuses (regex, expression; round 3, B) goes
     * to the validation list instead, so the answer can name the reason. The converter itself is
     * resolved outside the try: a declaration without a type stays an internal error rather than
     * being blamed on the caller. Callers feed at most one rejected value per parameter in (they stop
     * at the first false), so a parameter is listed once.
     */
    private boolean convert(ItemParam param, String raw, List<Object> converted, List<ItemParam> invalidArgs,
                            List<ItemParam> refusedByValidation) {
        Function<String, Object> converter = param.getType().getConverter();
        try {
            Object value = converter.apply(raw);
            if (null != refusedByValidation && !ParamValidator.isValid(param, value)) {
                refusedByValidation.add(param);
                return false;
            }
            converted.add(value);
            return true;
        } catch (RuntimeException e) {
            // no contains() here: ItemParam.equals only compares its own fields, two different
            // parameters without children/isEnum compare equal
            invalidArgs.add(param);
            return false;
        }
    }

    private boolean convert(ItemParam param, String raw, List<Object> converted, List<ItemParam> invalidArgs) {
        return convert(param, raw, converted, invalidArgs, null);
    }

    /** Converts a single value and binds it, unless it was reported invalid. */
    private void putConverted(Map<String, Object> map, String name, ItemParam param, String raw,
                              List<ItemParam> invalidArgs) {
        putConverted(map, name, param, raw, invalidArgs, null);
    }

    private void putConverted(Map<String, Object> map, String name, ItemParam param, String raw,
                              List<ItemParam> invalidArgs, List<ItemParam> refusedByValidation) {
        List<Object> converted = new ArrayList<>(1);
        if (convert(param, raw, converted, invalidArgs, refusedByValidation)) {
            map.put(name, converted.get(0));
        }
    }

    public Map<String, Object> getRequestBodyMap(HttpServletRequest request) throws IOException {
        HttpMethodEnum methodEnum = HttpMethodEnum.valueOf(request.getMethod());
        if (methodEnum.isHasBody() && null != request.getContentType()) {
            MediaType contentType;
            try {
                contentType = MediaType.parseMediaType(request.getContentType());
            } catch (IllegalArgumentException e) {
                // A content type the container cannot parse is the caller's mistake, like a body that is not
                // the JSON it claims to be: an argument error, not an anonymous 500 that gets recorded and
                // alarmed as a server failure. The parser's message quotes the header, so it stays out of the
                // answer.
                log.warn("Malformed Content-Type on a {} request", request.getMethod());
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.body.content-type.invalid");
            }
            Charset charset = (contentType != null && contentType.getCharset() != null ?
                    contentType.getCharset() : StandardCharsets.UTF_8);
            for (HttpRequestBodyExtractor bodyExtractor : requestBodyExtractors) {
                if (bodyExtractor.support(contentType)) {
                    return bodyExtractor.read(charset, request.getInputStream());
                }
            }
        }
        return Collections.emptyMap();
    }
}
