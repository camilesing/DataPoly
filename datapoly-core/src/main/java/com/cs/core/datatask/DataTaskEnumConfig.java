// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.dto.ItemParam;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.scheduling.support.CronExpression;

import java.util.*;

/**
 * Parsed {@code DATAPOLY_DATA_TASK_DEF.enum_config}. The JSON object currently supports two
 * kinds of keys — {@code refresh_cron} and one {@code distinct_sql_<param>} per parameter —
 * and an unknown key is rejected rather than silently ignored, because a typo there would
 * otherwise show up as "the button does nothing" much later.
 *
 * <p>Provider-specific checks (whether a default SQL is derivable, whether a custom SQL is a
 * legal single SELECT) are delegated to {@link com.cs.common.datatask.DataTaskEnumValueProvider#validate};
 * this class only owns the shape shared by every provider.</p>
 */
public final class DataTaskEnumConfig {

    public static final String REFRESH_CRON_KEY = "refresh_cron";
    public static final String DISTINCT_SQL_PREFIX = "distinct_sql_";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final java.util.regex.Pattern PLAIN_MINUTE = java.util.regex.Pattern.compile("\\d{1,2}");

    private final Map<String, String> distinctSql;
    private final String refreshCron;
    private final CronExpression cronExpression;

    private DataTaskEnumConfig(Map<String, String> distinctSql, String refreshCron, CronExpression cronExpression) {
        this.distinctSql = distinctSql;
        this.refreshCron = refreshCron;
        this.cronExpression = cronExpression;
    }

    public static DataTaskEnumConfig empty() {
        return new DataTaskEnumConfig(Collections.emptyMap(), null, null);
    }

    /**
     * Parses and validates the JSON syntax/keys/cron. A blank document is the empty
     * configuration. {@code null} is treated as blank.
     */
    public static DataTaskEnumConfig parse(String json) {
        if (StringUtils.isBlank(json)) {
            return empty();
        }
        Map<String, Object> payload;
        try {
            payload = MAPPER.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "datatask.enum.config.invalid", StringUtils.defaultString(e.getMessage()));
        }
        if (null == payload) {
            return empty();
        }
        Map<String, String> distinctSql = new LinkedHashMap<>();
        String refreshCron = null;
        CronExpression cron = null;
        for (Map.Entry<String, Object> entry : payload.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (REFRESH_CRON_KEY.equals(key)) {
                if (null == value) {
                    continue;
                }
                if (!(value instanceof String)) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "datatask.enum.config.value.invalid", key);
                }
                refreshCron = StringUtils.trimToNull((String) value);
                if (null != refreshCron) {
                    cron = parseCron(refreshCron);
                }
            } else if (key.startsWith(DISTINCT_SQL_PREFIX)
                    && StringUtils.isNotBlank(key.substring(DISTINCT_SQL_PREFIX.length()))) {
                if (!(value instanceof String) || StringUtils.isBlank((String) value)) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "datatask.enum.config.value.invalid", key);
                }
                distinctSql.put(key.substring(DISTINCT_SQL_PREFIX.length()), ((String) value).trim());
            } else {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "datatask.enum.config.unknown.key", key);
            }
        }
        return new DataTaskEnumConfig(distinctSql, refreshCron, cron);
    }

    /**
     * Seconds and minutes must be exact values: {@code seconds == 0} and a single numeral in
     * the minute field, so the tightest allowed cadence is hourly. Macros such as
     * {@code @daily} bypass the field check (their cadence is already coarse).
     */
    private static CronExpression parseCron(String expression) {
        String trimmed = expression.trim();
        if (!trimmed.startsWith("@")) {
            String[] fields = trimmed.split("\\s+");
            if (fields.length != 6) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "datatask.enum.config.cron.invalid", expression);
            }
            if (!"0".equals(fields[0])) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "datatask.enum.config.cron.granularity", expression);
            }
            if (!PLAIN_MINUTE.matcher(fields[1]).matches()) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "datatask.enum.config.cron.granularity", expression);
            }
        }
        try {
            return CronExpression.parse(trimmed);
        } catch (IllegalArgumentException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "datatask.enum.config.cron.invalid", expression);
        }
    }

    /**
     * Cross-checks the config against the declared parameters: an enum flag cannot sit on an
     * OBJECT container, and every {@code distinct_sql_<param>} must name a parameter that is
     * actually marked enum (a typo would otherwise be a silently ignored override).
     */
    public void validateAgainst(List<ItemParam> params) {
        Map<String, ItemParam> byName = new LinkedHashMap<>();
        if (null != params) {
            for (ItemParam param : params) {
                if (null != param) {
                    byName.put(param.getName(), param);
                }
                if (null != param && Boolean.TRUE.equals(param.getIsEnum())
                        && ParamTypeEnum.OBJECT == param.getType()) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "datatask.enum.param.object", String.valueOf(param.getName()));
                }
            }
        }
        for (String paramName : distinctSql.keySet()) {
            ItemParam param = byName.get(paramName);
            if (null == param || !Boolean.TRUE.equals(param.getIsEnum())) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "datatask.enum.param.not.declared", paramName);
            }
        }
    }

    /**
     * Whether a definition carries enum content: a parameter marked {@code isEnum}, or a
     * configuration holding a {@code refresh_cron} or at least one {@code distinct_sql_<param>}.
     * Such a definition makes the manager read the business datasource (the refresh endpoint,
     * or its own schedule through {@code refresh_cron}), so this is what decides whether saving
     * it is an administrator-only act. A blank document carries nothing; a malformed one counts
     * as content, so a broken configuration never slips past that check (the administrator then
     * gets the parse error from the save validation).
     */
    public static boolean carriesEnumContent(List<ItemParam> params, String json) {
        if (StringUtils.isNotBlank(json)) {
            try {
                DataTaskEnumConfig config = parse(json);
                if (null != config.refreshCron || !config.distinctSql.isEmpty()) {
                    return true;
                }
            } catch (CommonException e) {
                return true;
            }
        }
        if (null != params) {
            for (ItemParam param : params) {
                if (null != param && Boolean.TRUE.equals(param.getIsEnum())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The configured override for one parameter, or null when the default SQL should be used. */
    public String customSql(String paramName) {
        return null == paramName ? null : distinctSql.get(paramName);
    }

    public Map<String, String> getDistinctSql() {
        return Collections.unmodifiableMap(distinctSql);
    }

    public String getRefreshCron() {
        return refreshCron;
    }

    public CronExpression getCronExpression() {
        return cronExpression;
    }
}