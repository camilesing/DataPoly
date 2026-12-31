// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.DataTaskEnumFetchRequest;
import com.cs.common.datatask.DataTaskEnumFetchResult;
import com.cs.common.datatask.DataTaskEnumValueProvider;
import com.cs.common.dto.ItemParam;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.DataTaskEnumRefreshRequest;
import com.cs.core.dto.DataTaskEnumRefreshResponse;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.dao.DataTaskDefDao;
import com.cs.persistence.dao.DataTaskParamEnumDao;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.entity.DataTaskDefEntity;
import com.cs.testing.fixtures.ItemParams;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.*;

public class DataTaskEnumServiceTest {

    private FakeEnumDao enumDao;
    private FakeDefDao defDao;
    private StubProvider provider;
    private DataTaskEnumService service;

    @Before
    public void setUp() {
        enumDao = new FakeEnumDao();
        defDao = new FakeDefDao();
        provider = new StubProvider();
        resetService();
    }

    /** A fresh facade: the manual-refresh throttle is per instance, like the manager singleton. */
    private void resetService() {
        service = new DataTaskEnumService();
        DataTaskTestSupport.setField(service, "dataSourceDao", new FakeDataSourceDao());
        DataTaskTestSupport.setField(service, "dataTaskDefDao", defDao);
        DataTaskTestSupport.setField(service, "dataTaskParamEnumDao", enumDao);
        DataTaskTestSupport.setField(service, "providerRegistry",
                new DataTaskEnumValueProviderRegistry(Collections.singletonList(provider)));
    }

    @Test
    public void refreshReturnsValuesAndPersistsOnlyWhenTheDefinitionExists() {
        DataTaskEnumRefreshRequest preview = request(null, "city");
        provider.values.put("city", Arrays.asList("上海", "北京"));

        DataTaskEnumRefreshResponse response = service.refresh(preview);
        Assert.assertEquals(Arrays.asList("上海", "北京"), response.getValues());
        Assert.assertEquals("stub-sql", response.getExecutedSql());
        Assert.assertTrue(enumDao.store.isEmpty());

        defDao.store.put(10L, DataTaskDefEntity.builder().id(10L).name("task").build());
        resetService();
        response = service.refresh(request(10L, "city"));
        Assert.assertEquals(Arrays.asList("上海", "北京"), response.getValues());
        Assert.assertEquals(Arrays.asList("上海", "北京"), enumDao.store.get(10L).get("city"));
    }

    @Test
    public void manualRefreshIsThrottledPerProviderSource() {
        provider.values.put("city", Collections.singletonList("上海"));

        service.refresh(request(null, "city"));
        try {
            service.refresh(request(null, "city"));
            Assert.fail("expected throttled refresh");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
            Assert.assertTrue(e.getMessage().contains("datatask.enum.refresh.too.often"));
        }
        Assert.assertEquals(1, provider.fetchCount);
    }

    @Test
    public void replaceValuesKeepsOnlyCurrentEnumParameters() {
        List<ItemParam> params = Arrays.asList(
                ItemParams.enumParam("city", ParamTypeEnum.STRING), ItemParams.bare("dt", ParamTypeEnum.STRING));
        Map<String, List<String>> values = new LinkedHashMap<>();
        values.put("city", Collections.singletonList("上海"));
        values.put("dt", Collections.singletonList("20261110"));

        service.replaceValues(11L, values, params);

        Assert.assertEquals(Collections.singleton("city"), enumDao.store.get(11L).keySet());
    }

    @Test
    public void validateDefinitionDelegatesToTheResolvedProvider() {
        List<ItemParam> params = Collections.singletonList(ItemParams.enumParam("city", ParamTypeEnum.STRING));
        service.validateDefinition(datasource(), "select * from t", params,
                "{\"distinct_sql_city\":\"SELECT DISTINCT city FROM t LIMIT 32\"}");

        Assert.assertEquals(1, provider.validated.size());
        Assert.assertEquals("city", provider.validated.get(0).getParamName());
        Assert.assertEquals("SELECT DISTINCT city FROM t LIMIT 32",
                provider.validated.get(0).getCustomSql());
    }

    @Test
    public void validateDefinitionRejectsSqlForParametersNotMarkedEnum() {
        try {
            service.validateDefinition(datasource(), "select * from t",
                    Collections.singletonList(ItemParams.bare("city", ParamTypeEnum.STRING)),
                    "{\"distinct_sql_city\":\"SELECT DISTINCT city FROM t LIMIT 32\"}");
            Assert.fail("expected invalid enum configuration");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage().contains("datatask.enum.param.not.declared"));
        }
    }

    @Test
    public void refreshDefinitionRefreshesEveryEnumParameterAndKeepsGoingAfterOneFailure() {
        DataTaskDefEntity def = DataTaskDefEntity.builder()
                .id(12L)
                .name("task")
                .datasourceId(1L)
                .sqlText("select * from t")
                .params(Arrays.asList(ItemParams.enumParam("good", ParamTypeEnum.STRING), ItemParams.enumParam("bad", ParamTypeEnum.STRING), ItemParams.bare("plain", ParamTypeEnum.STRING)))
                .build();
        defDao.store.put(12L, def);
        provider.values.put("good", Collections.singletonList("v"));
        provider.failParam = "bad";

        int refreshed = service.refreshDefinition(12L);

        Assert.assertEquals(1, refreshed);
        Assert.assertEquals(Collections.singletonList("v"), enumDao.store.get(12L).get("good"));
        Assert.assertFalse(enumDao.store.get(12L).containsKey("bad"));
    }

    @Test
    public void refreshOfAnUnknownDefinitionIsRefusedBeforeTheSourceIsRead() {
        provider.values.put("city", Collections.singletonList("上海"));

        try {
            service.refresh(request(99L, "city"));
            Assert.fail("expected the unknown definition to be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
            Assert.assertTrue(e.getMessage().contains("datatask.def.not.found"));
        }
        // no statement reached the source, and the caller's one-per-minute window is intact
        Assert.assertEquals(0, provider.fetchCount);

        defDao.store.put(99L, DataTaskDefEntity.builder().id(99L).name("task").build());
        DataTaskEnumRefreshResponse response = service.refresh(request(99L, "city"));
        Assert.assertEquals(Collections.singletonList("上海"), response.getValues());
        Assert.assertEquals(1, provider.fetchCount);
    }

    @Test
    public void blankValuesAreDroppedFromPreviewAndStorage() {
        defDao.store.put(13L, DataTaskDefEntity.builder().id(13L).name("task").build());
        // DISTINCT can answer with an empty string; the dictionary never stores one, so the
        // preview must not list it either
        provider.values.put("city", Arrays.asList("", " ", null, "上海", "上海"));

        DataTaskEnumRefreshResponse response = service.refresh(request(13L, "city"));

        Assert.assertEquals(Collections.singletonList("上海"), response.getValues());
        Assert.assertEquals(Collections.singletonList("上海"), enumDao.store.get(13L).get("city"));

        // values echoed back by the edit form on save take the same road
        Map<String, List<String>> echoed = new LinkedHashMap<>();
        echoed.put("city", Arrays.asList("北京", ""));
        service.replaceValues(14L, echoed, Collections.singletonList(ItemParams.enumParam("city", ParamTypeEnum.STRING)));
        Assert.assertEquals(Collections.singletonList("北京"), enumDao.store.get(14L).get("city"));
    }

    private DataTaskEnumRefreshRequest request(Long defId, String paramName) {
        DataTaskEnumRefreshRequest request = new DataTaskEnumRefreshRequest();
        request.setDefId(defId);
        request.setDatasourceId(1L);
        request.setSqlText("select * from t");
        request.setParams(Collections.singletonList(ItemParams.enumParam(paramName, ParamTypeEnum.STRING)));
        request.setParamName(paramName);
        return request;
    }

    private static DataSourceEntity datasource() {
        return DataSourceEntity.builder()
                .id(1L)
                .name("ds")
                .type(ProductTypeEnum.MYSQL)
                .build();
    }

    private static class FakeDataSourceDao extends DataSourceDao {
        @Override
        public DataSourceEntity getById(Long id) {
            return Long.valueOf(1L).equals(id) ? datasource() : null;
        }
    }

    private static class FakeDefDao extends DataTaskDefDao {
        final Map<Long, DataTaskDefEntity> store = new LinkedHashMap<>();

        @Override
        public DataTaskDefEntity getById(Long id) {
            return store.get(id);
        }
    }

    private static class FakeEnumDao extends DataTaskParamEnumDao {
        final Map<Long, Map<String, List<String>>> store = new LinkedHashMap<>();

        @Override
        public Map<String, List<String>> valuesByDefId(Long defId) {
            return store.getOrDefault(defId, Collections.emptyMap());
        }

        @Override
        public void replaceByDefId(Long defId, Map<String, List<String>> values) {
            if (null == values) {
                return;
            }
            store.put(defId, deepCopy(values));
        }

        @Override
        public void replaceByParam(Long defId, String paramName, List<String> values) {
            store.computeIfAbsent(defId, key -> new LinkedHashMap<>())
                    .put(paramName, new ArrayList<>(values));
        }

        @Override
        public void deleteByDefId(Long defId) {
            store.remove(defId);
        }

        private static Map<String, List<String>> deepCopy(Map<String, List<String>> values) {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : values.entrySet()) {
                copy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            return copy;
        }
    }

    private static class StubProvider implements DataTaskEnumValueProvider {
        final Map<String, List<String>> values = new LinkedHashMap<>();
        final List<DataTaskEnumFetchRequest> validated = new ArrayList<>();
        int fetchCount;
        String failParam;

        @Override
        public String type() {
            return "stub";
        }

        @Override
        public boolean supports(DataTaskEnumFetchRequest request) {
            return true;
        }

        @Override
        public void validate(DataTaskEnumFetchRequest request) {
            validated.add(request);
        }

        @Override
        public String sourceKey(DataTaskEnumFetchRequest request) {
            return "stub|" + request.getDatasourceId() + "|" + request.getParamName();
        }

        @Override
        public DataTaskEnumFetchResult fetch(DataTaskEnumFetchRequest request) {
            fetchCount++;
            if (null != failParam && failParam.equals(request.getParamName())) {
                throw new CommonException(ResponseErrorCode.ERROR_CANNOT_CONNECT_REMOTE,
                        "datatask.enum.fetch.failed", "boom");
            }
            return DataTaskEnumFetchResult.builder()
                    .values(values.getOrDefault(request.getParamName(), Collections.emptyList()))
                    .executedSql("stub-sql")
                    .build();
        }
    }
}