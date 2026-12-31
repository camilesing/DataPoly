// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.DataTaskEnumFetchRequest;
import com.cs.common.datatask.DataTaskEnumFetchResult;
import com.cs.common.datatask.DataTaskEnumValueProvider;
import com.cs.common.dto.ItemParam;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.DataTaskEnumRefreshRequest;
import com.cs.core.dto.DataTaskEnumRefreshResponse;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.dao.DataTaskDefDao;
import com.cs.persistence.dao.DataTaskParamEnumDao;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.entity.DataTaskDefEntity;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Host-side facade around stored export-parameter enum values. It owns everything that is
 * independent of where values come from — configuration cross-checks, the manual button's
 * one-call-per-minute-per-source throttle, persistence, and the scheduled refresh — and
 * delegates acquisition to {@link DataTaskEnumValueProvider}s. New sources (a remote metadata
 * service, a different protocol) plug in through that SPI without touching this class.
 */
@Slf4j
@Service
public class DataTaskEnumService {

    public static final int MAX_VALUES = 32;
    public static final int REFRESH_TIMEOUT_SECONDS = 120;

    /** Manual refresh window per {@link DataTaskEnumValueProvider#sourceKey source}. */
    static final long THROTTLE_MILLIS = 60_000L;

    @Resource
    private DataSourceDao dataSourceDao;
    @Resource
    private DataTaskDefDao dataTaskDefDao;
    @Resource
    private DataTaskParamEnumDao dataTaskParamEnumDao;
    @Resource
    private DataTaskEnumValueProviderRegistry providerRegistry;

    private final ConcurrentHashMap<String, Long> lastRefreshAt = new ConcurrentHashMap<>();

    /**
     * Save-time check of the definition content: JSON shape/cron, enum flags, and whatever the
     * resolved provider needs to render a statement. Opens no connection.
     */
    public void validateDefinition(DataSourceEntity datasource, String sqlText,
                                   List<ItemParam> params, String enumConfig) {
        DataTaskEnumConfig config = DataTaskEnumConfig.parse(enumConfig);
        config.validateAgainst(params);
        if (null == datasource || null == params) {
            return;
        }
        for (ItemParam param : params) {
            if (isEnumParam(param)) {
                DataTaskEnumFetchRequest request = buildRequest(datasource, sqlText, param, config);
                providerRegistry.resolve(request).validate(request);
            }
        }
    }

    public Map<String, List<String>> values(Long defId) {
        return dataTaskParamEnumDao.valuesByDefId(defId);
    }

    /**
     * Whole-definition replacement on save. A null map means "leave stored values alone" (an
     * older caller unaware of enums); an empty map clears them. Keys that are no longer
     * enum-typed parameters are dropped instead of being stored under a ghost name.
     */
    public void replaceValues(Long defId, Map<String, List<String>> values, List<ItemParam> params) {
        if (null == values) {
            return;
        }
        Set<String> enumNames = enumParamNames(params);
        Map<String, List<String>> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : values.entrySet()) {
            if (enumNames.contains(entry.getKey())) {
                filtered.put(entry.getKey(), limit(entry.getValue()));
            }
        }
        dataTaskParamEnumDao.replaceByDefId(defId, filtered);
    }

    public void deleteValues(Long defId) {
        dataTaskParamEnumDao.deleteByDefId(defId);
    }

    /**
     * Manual refresh from the edit page. The request carries the unsaved definition content, so
     * the create page works without an id; when {@code defId} is present the fetched values are
     * stored immediately (the form also echoes them back on save).
     */
    public DataTaskEnumRefreshResponse refresh(DataTaskEnumRefreshRequest request) {
        DataSourceEntity datasource = requireDatasource(request.getDatasourceId());
        ItemParam param = requireEnumParam(request.getParams(), request.getParamName());
        DataTaskEnumConfig config = DataTaskEnumConfig.parse(request.getEnumConfig());
        config.validateAgainst(request.getParams());
        // refused before anything reaches the source: an unknown definition must not cost a
        // source query, nor hold the caller's one-per-minute window
        if (null != request.getDefId() && null == dataTaskDefDao.getById(request.getDefId())) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "datatask.def.not.found", request.getDefId());
        }
        DataTaskEnumFetchRequest fetchRequest = buildRequest(
                datasource, request.getSqlText(), param, config);
        DataTaskEnumValueProvider provider = providerRegistry.resolve(fetchRequest);
        provider.validate(fetchRequest);
        acquireThrottle(provider.sourceKey(fetchRequest));
        DataTaskEnumFetchResult result = provider.fetch(fetchRequest);
        List<String> values = limit(result.getValues());
        if (null != request.getDefId()) {
            dataTaskParamEnumDao.replaceByParam(request.getDefId(), param.getName(), values);
        }
        return DataTaskEnumRefreshResponse.builder()
                .paramName(param.getName())
                .values(values)
                .executedSql(result.getExecutedSql())
                .build();
    }

    /**
     * Refreshes every enum parameter of one definition, sequentially, used by the scheduler.
     * A failing parameter is logged and skipped so it keeps its previous values; the method
     * itself never throws for content/connectivity problems. Returns the number of parameters
     * refreshed.
     */
    public int refreshDefinition(Long defId) {
        DataTaskDefEntity def = dataTaskDefDao.getById(defId);
        if (null == def) {
            return 0;
        }
        DataTaskEnumConfig config;
        try {
            config = DataTaskEnumConfig.parse(def.getEnumConfig());
            config.validateAgainst(def.getParams());
        } catch (CommonException e) {
            log.warn("Skip enum refresh of definition [{}]: {}", defId, e.getMessage());
            return 0;
        }
        DataSourceEntity datasource = dataSourceDao.getById(def.getDatasourceId());
        if (null == datasource) {
            log.warn("Skip enum refresh of definition [{}]: datasource {} not found",
                    defId, def.getDatasourceId());
            return 0;
        }
        int refreshed = 0;
        if (null == def.getParams()) {
            return 0;
        }
        for (ItemParam param : def.getParams()) {
            if (!isEnumParam(param)) {
                continue;
            }
            try {
                DataTaskEnumFetchRequest request = buildRequest(
                        datasource, def.getSqlText(), param, config);
                DataTaskEnumValueProvider provider = providerRegistry.resolve(request);
                provider.validate(request);
                DataTaskEnumFetchResult result = provider.fetch(request);
                dataTaskParamEnumDao.replaceByParam(defId, param.getName(), limit(result.getValues()));
                refreshed++;
            } catch (Exception e) {
                log.warn("Enum refresh failed for definition [{}] param [{}]: {}",
                        defId, param.getName(), e.getMessage());
            }
        }
        return refreshed;
    }

    private DataSourceEntity requireDatasource(Long datasourceId) {
        DataSourceEntity datasource = null == datasourceId ? null : dataSourceDao.getById(datasourceId);
        if (null == datasource) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "common.datasource.not.found", datasourceId);
        }
        return datasource;
    }

    private static ItemParam requireEnumParam(List<ItemParam> params, String paramName) {
        if (null != params && StringUtils.isNotBlank(paramName)) {
            for (ItemParam param : params) {
                if (null != param && paramName.equals(param.getName()) && isEnumParam(param)) {
                    return param;
                }
            }
        }
        throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                "datatask.enum.param.not.declared", StringUtils.defaultString(paramName));
    }

    private static boolean isEnumParam(ItemParam param) {
        return null != param && Boolean.TRUE.equals(param.getIsEnum());
    }

    private static Set<String> enumParamNames(List<ItemParam> params) {
        Set<String> names = new LinkedHashSet<>();
        if (null != params) {
            for (ItemParam param : params) {
                if (isEnumParam(param) && StringUtils.isNotBlank(param.getName())) {
                    names.add(param.getName());
                }
            }
        }
        return names;
    }

    private static DataTaskEnumFetchRequest buildRequest(DataSourceEntity datasource, String sqlText,
                                                         ItemParam param, DataTaskEnumConfig config) {
        return DataTaskEnumFetchRequest.builder()
                .datasourceId(datasource.getId())
                .datasourceName(datasource.getName())
                .datasourceType(null == datasource.getType() ? null : datasource.getType().name())
                .definitionSql(sqlText)
                .paramName(param.getName())
                .paramType(null == param.getType() ? null : param.getType().name())
                .customSql(config.customSql(param.getName()))
                .maxValues(MAX_VALUES)
                .timeoutSeconds(REFRESH_TIMEOUT_SECONDS)
                .build();
    }

    /**
     * One call per source per minute, atomically. The timestamp is written before the fetch, so
     * a failing attempt also holds the window (the point is source load, not success).
     */
    private void acquireThrottle(String sourceKey) {
        long now = System.currentTimeMillis();
        long[] waitMillis = {0L};
        lastRefreshAt.compute(sourceKey, (key, previous) -> {
            if (null != previous) {
                long elapsed = now - previous;
                if (elapsed >= 0 && elapsed < THROTTLE_MILLIS) {
                    waitMillis[0] = THROTTLE_MILLIS - elapsed;
                    return previous;
                }
            }
            return now;
        });
        if (waitMillis[0] > 0) {
            throw new CommonException(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS,
                    "datatask.enum.refresh.too.often", (waitMillis[0] + 999) / 1000);
        }
    }

    private static List<String> limit(List<String> values) {
        if (null == values) {
            return Collections.emptyList();
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String value : values) {
            // blanks are dropped the way the DAO drops them, so a preview never lists a value
            // the stored dictionary would not contain
            if (StringUtils.isNotBlank(value) && distinct.size() < MAX_VALUES) {
                distinct.add(value);
            }
        }
        return new ArrayList<>(distinct);
    }

    }