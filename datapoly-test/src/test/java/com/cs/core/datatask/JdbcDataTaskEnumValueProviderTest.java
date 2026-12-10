// Use of this source code is governed by a BSD-style license
package com.cs.core.datatask;

import com.cs.common.datatask.DataTaskEnumFetchRequest;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.junit.Assert;
import org.junit.Test;

public class JdbcDataTaskEnumValueProviderTest {

    private final JdbcDataTaskEnumValueProvider provider =
            new JdbcDataTaskEnumValueProvider(null, null);

    @Test
    public void extractsTheFirstFromTable() {
        Assert.assertEquals("ads_risk_event_result",
                JdbcDataTaskEnumValueProvider.extractTable(
                        "SELECT *\nFROM ads_risk_event_result\nWHERE dt = '20261110'"));
        Assert.assertEquals("db.schema.t",
                JdbcDataTaskEnumValueProvider.extractTable("select * from db.schema.t where x = 1"));
        Assert.assertEquals("`db`.`t`",
                JdbcDataTaskEnumValueProvider.extractTable("select * from `db`.`t`"));
        Assert.assertEquals("[db].[t]",
                JdbcDataTaskEnumValueProvider.extractTable("select * from [db].[t]"));
    }

    @Test
    public void refusesDerivedAndDynamicTables() {
        Assert.assertNull(JdbcDataTaskEnumValueProvider.extractTable(
                "select * from (select * from inner_t) x"));
        Assert.assertNull(JdbcDataTaskEnumValueProvider.extractTable(
                "select * from ${dynamic_table}"));
        Assert.assertNull(JdbcDataTaskEnumValueProvider.extractTable("select 1"));
    }

    @Test
    public void rendersTheDefaultDistinctStatement() {
        DataTaskEnumFetchRequest request = request("city",
                "select city, dt from ads_risk_event_result where dt = #{dt}");

        Assert.assertEquals("SELECT DISTINCT city FROM ads_risk_event_result LIMIT 32",
                provider.defaultSql(request, false));
        Assert.assertEquals("SELECT DISTINCT city FROM ads_risk_event_result"
                        + " WHERE dt = (SELECT MAX(dt) FROM ads_risk_event_result) LIMIT 32",
                provider.defaultSql(request, true));
    }

    @Test
    public void customSqlWinsOverTheDefault() {
        DataTaskEnumFetchRequest request = request("city", "select 1 from t");
        request.setCustomSql("SELECT DISTINCT city FROM other_t LIMIT 32");

        // validate/fetch use the override; the default renderer is only the fallback
        provider.validate(request);
        Assert.assertEquals("1|other_t", provider.sourceKey(request));
    }

    @Test
    public void sourceKeyIsDatasourcePlusSchemaQualifiedTable() {
        DataTaskEnumFetchRequest request = request("dt",
                "select * from `DB`.`T` where 1 = 1");
        Assert.assertEquals("1|db.t", provider.sourceKey(request));
    }

    @Test
    public void rejectsUnsafeOrUnresolvableCustomSql() {
        DataTaskEnumFetchRequest nonSelect = request("city", "select 1 from t");
        nonSelect.setCustomSql("delete from t");
        expectInvalid(nonSelect, "datatask.enum.config.sql.invalid");

        DataTaskEnumFetchRequest multi = request("city", "select 1 from t");
        multi.setCustomSql("select 1 from t; select 2 from t");
        expectInvalid(multi, "datatask.enum.config.sql.invalid");

        DataTaskEnumFetchRequest placeholder = request("city", "select 1 from t");
        placeholder.setCustomSql("select distinct city from t where dt = #{dt}");
        expectInvalid(placeholder, "datatask.enum.config.sql.invalid");

        DataTaskEnumFetchRequest unresolved = request("city", "select 1 from (select 1) x");
        expectInvalid(unresolved, "datatask.enum.sql.unresolved");
    }

    private static DataTaskEnumFetchRequest request(String paramName, String definitionSql) {
        return DataTaskEnumFetchRequest.builder()
                .datasourceId(1L)
                .paramName(paramName)
                .definitionSql(definitionSql)
                .maxValues(32)
                .timeoutSeconds(120)
                .build();
    }

    private void expectInvalid(DataTaskEnumFetchRequest request, String messageKey) {
        try {
            provider.validate(request);
            Assert.fail("expected invalid enum fetch request");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue("message should carry the i18n key, was: " + e.getMessage(),
                    e.getMessage().contains(messageKey));
        }
    }
}