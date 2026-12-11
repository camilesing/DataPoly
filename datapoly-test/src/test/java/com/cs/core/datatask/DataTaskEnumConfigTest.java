// Use of this source code is governed by a BSD-style license
package com.cs.core.datatask;

import com.cs.common.dto.ItemParam;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.junit.Assert;
import org.junit.Test;

import java.util.Collections;

public class DataTaskEnumConfigTest {

    @Test
    public void blankDocumentIsTheEmptyConfiguration() {
        Assert.assertNull(DataTaskEnumConfig.parse(null).getRefreshCron());
        Assert.assertNull(DataTaskEnumConfig.parse("  ").getRefreshCron());
        Assert.assertTrue(DataTaskEnumConfig.parse("{}").getDistinctSql().isEmpty());
    }

    @Test
    public void parsesBothSupportedKeyShapes() {
        DataTaskEnumConfig config = DataTaskEnumConfig.parse(
                "{\"distinct_sql_dt\":\" SELECT DISTINCT dt FROM t LIMIT 32 \","
                        + "\"refresh_cron\":\"0 0 3 * * ?\"}");

        Assert.assertEquals("SELECT DISTINCT dt FROM t LIMIT 32", config.customSql("dt"));
        Assert.assertEquals("0 0 3 * * ?", config.getRefreshCron());
        Assert.assertNotNull(config.getCronExpression());
    }

    @Test
    public void acceptsCoarseCronMacros() {
        Assert.assertNotNull(DataTaskEnumConfig.parse(
                "{\"refresh_cron\":\"@daily\"}").getCronExpression());
    }

    @Test
    public void rejectsUnknownKeysAndNonStringValues() {
        expectInvalid("{\"distinct\":\"select 1\"}", "datatask.enum.config.unknown.key");
        expectInvalid("{\"distinct_sql_dt\":123}", "datatask.enum.config.value.invalid");
        expectInvalid("{\"refresh_cron\":[\"0 0 3 * * ?\"]}", "datatask.enum.config.value.invalid");
        expectInvalid("{not json", "datatask.enum.config.invalid");
    }

    @Test
    public void rejectsSecondAndMinuteGranularity() {
        expectInvalid("{\"refresh_cron\":\"30 0 3 * * ?\"}", "datatask.enum.config.cron.granularity");
        expectInvalid("{\"refresh_cron\":\"0 */5 * * * ?\"}", "datatask.enum.config.cron.granularity");
        expectInvalid("{\"refresh_cron\":\"0 0/5 * * * ?\"}", "datatask.enum.config.cron.granularity");
        expectInvalid("{\"refresh_cron\":\"0 0,30 * * * ?\"}", "datatask.enum.config.cron.granularity");
        expectInvalid("{\"refresh_cron\":\"0 0 3 * *\"}", "datatask.enum.config.cron.invalid");
        // a fixed minute at an hourly offset is a coarse cadence, not minute granularity
        DataTaskEnumConfig hourlyAtHalf = DataTaskEnumConfig.parse(
                "{\"refresh_cron\":\"0 30 * * * ?\"}");
        Assert.assertNotNull(hourlyAtHalf.getCronExpression());
    }

    @Test
    public void customSqlKeysMustTargetDeclaredEnumParameters() {
        DataTaskEnumConfig config = DataTaskEnumConfig.parse(
                "{\"distinct_sql_city\":\"SELECT DISTINCT city FROM t LIMIT 32\"}");
        config.validateAgainst(Collections.singletonList(
                param("city", ParamTypeEnum.STRING, true)));

        expectInvalid(new Runnable() {
            @Override
            public void run() {
                config.validateAgainst(Collections.singletonList(
                        param("city", ParamTypeEnum.STRING, false)));
            }
        }, "datatask.enum.param.not.declared");
    }

    @Test
    public void objectParametersCannotBeEnum() {
        expectInvalid(new Runnable() {
            @Override
            public void run() {
                DataTaskEnumConfig.parse("{}").validateAgainst(Collections.singletonList(
                        param("payload", ParamTypeEnum.OBJECT, true)));
            }
        }, "datatask.enum.param.object");
    }

    @Test
    public void carriesEnumContentFlagsWhatMakesTheManagerReadASource() {
        // nothing that would read a datasource: no flag, a blank or an empty configuration
        Assert.assertFalse(DataTaskEnumConfig.carriesEnumContent(null, null));
        Assert.assertFalse(DataTaskEnumConfig.carriesEnumContent(Collections.emptyList(), "  "));
        ItemParam plain = param("city", ParamTypeEnum.STRING, false);
        // an edit form may echo an empty object for a definition without enums
        Assert.assertFalse(DataTaskEnumConfig.carriesEnumContent(
                Collections.singletonList(plain), "{}"));
        Assert.assertFalse(DataTaskEnumConfig.carriesEnumContent(Collections.singletonList(plain),
                "{\"refresh_cron\":null}"));

        // a flagged parameter, a schedule or an override each make the manager read the source
        Assert.assertTrue(DataTaskEnumConfig.carriesEnumContent(
                Collections.singletonList(param("city", ParamTypeEnum.STRING, true)), null));
        Assert.assertTrue(DataTaskEnumConfig.carriesEnumContent(null, "{\"refresh_cron\":\"@daily\"}"));
        Assert.assertTrue(DataTaskEnumConfig.carriesEnumContent(null,
                "{\"distinct_sql_city\":\"SELECT DISTINCT city FROM t\"}"));
        // a malformed document counts as content, so it is no way around the admin check
        Assert.assertTrue(DataTaskEnumConfig.carriesEnumContent(null, "{\"refresh_cron\":"));
    }

    private static ItemParam param(String name, ParamTypeEnum type, boolean isEnum) {
        ItemParam param = new ItemParam();
        param.setName(name);
        param.setType(type);
        param.setIsEnum(isEnum);
        return param;
    }

    private static void expectInvalid(String json, String messageKey) {
        expectInvalid(new Runnable() {
            @Override
            public void run() {
                DataTaskEnumConfig.parse(json);
            }
        }, messageKey);
    }

    private static void expectInvalid(Runnable runnable, String messageKey) {
        try {
            runnable.run();
            Assert.fail("expected invalid enum configuration");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue("message should carry the i18n key, was: " + e.getMessage(),
                    e.getMessage().contains(messageKey));
        }
    }

    }