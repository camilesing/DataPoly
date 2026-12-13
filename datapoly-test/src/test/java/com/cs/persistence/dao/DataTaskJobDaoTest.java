// Use of this source code is governed by a BSD-style license
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cs.common.enums.DataTaskStatus;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.persistence.entity.DataTaskJobEntity;
import com.cs.persistence.mapper.DataTaskJobMapper;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.sql.Timestamp;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

public class DataTaskJobDaoTest {

    /**
     * The columns of the job list view, in the order DataTaskJobDao.search selects them: anything missing
     * here is a column the list silently stops showing, anything extra is data dragged out of the database
     * for nothing (snapshot and params_json above all).
     */
    private static final List<String> JOB_VIEW_COLUMNS = Arrays.asList(
            "id", "def_id", "def_name", "status", "cancel_requested", "total_rows",
            "artifact_uri", "artifact_info", "error_message", "worker_addr", "submitted_by",
            "start_time", "finish_time", "create_time");

    private static Map.Entry<String, Object> condition(String column, Object boundValue) {
        return new AbstractMap.SimpleEntry<>(column, boundValue);
    }

    private static final Pattern CONDITION = Pattern.compile(
            "(\\w+)\\s*=\\s*#\\{ew\\.paramNameValuePairs\\.(\\w+)[^}]*}");

    /**
     * (column, bound value) of every {@code column = #{ew.paramNameValuePairs.x...}} condition, in order
     * (the placeholder may carry attributes such as a typeHandler). Comparing bound values alone says
     * nothing about which column they filter.
     */
    private static List<Map.Entry<String, Object>> conditions(QueryWrapper<?> wrapper) {
        List<Map.Entry<String, Object>> conditions = new ArrayList<>();
        Matcher matcher = CONDITION.matcher(wrapper.getSqlSegment());
        while (matcher.find()) {
            conditions.add(condition(matcher.group(1), wrapper.getParamNameValuePairs().get(matcher.group(2))));
        }
        return conditions;
    }

    private static class Recorder {
        final Map<String, List<Object[]>> calls = new LinkedHashMap<>();
        private final Map<String, Queue<Object>> stubs = new HashMap<>();

        @SuppressWarnings("unchecked")
        <M> M create(Class<M> type) {
            return (M) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (p, m, a) -> {
                        calls.computeIfAbsent(m.getName(), k -> new ArrayList<>()).add(a);
                        Class<?> rt = m.getReturnType();
                        Queue<Object> queue = stubs.get(m.getName());
                        if (queue != null && !queue.isEmpty()) {
                            Object result = queue.poll();
                            if (result instanceof RuntimeException) {
                                throw (RuntimeException) result;
                            }
                            if (result == null && rt.isPrimitive()) {
                                return defaultValue(rt);
                            }
                            return result;
                        }
                        if (rt == boolean.class) {
                            return false;
                        }
                        if (rt == int.class) {
                            return 0;
                        }
                        if (rt == long.class) {
                            return 0L;
                        }
                        return null;
                    });
        }

        void stub(String method, Object... results) {
            Queue<Object> queue = stubs.computeIfAbsent(method, k -> new LinkedList<>());
            for (Object result : results) {
                queue.add(result);
            }
        }


        private static Object defaultValue(Class<?> rt) {
            if (rt == boolean.class) {
                return false;
            }
            if (rt == int.class) {
                return 0;
            }
            if (rt == long.class) {
                return 0L;
            }
            return null;
        }

        int count(String method) {
            return calls.getOrDefault(method, Collections.emptyList()).size();
        }

        Object[] argsOf(String method) {
            return calls.get(method).get(0);
        }
    }

    private Recorder recorder;
    private DataTaskJobDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(com.cs.persistence.entity.DataTaskJobEntity.class);
    }

    @Before
    public void setUp() {
        recorder = new Recorder();
        dao = new DataTaskJobDao();
        DataTaskTestSupport.setField(dao, "dataTaskJobMapper", recorder.create(DataTaskJobMapper.class));
    }

    @Test
    public void testGetByIdAndInsert() {
        DataTaskJobEntity entity = DataTaskJobEntity.builder().id(5L).build();
        recorder.stub("selectById", entity);
        assertSame(entity, dao.getById(5L));

        DataTaskJobEntity fresh = DataTaskJobEntity.builder().build();
        dao.insert(fresh);
        assertEquals(1, recorder.count("insert"));
        assertSame(fresh, recorder.argsOf("insert")[0]);
    }

    @Test
    public void testClaimPendingWithNoCandidates() {
        recorder.stub("selectClaimableIds", Collections.<Long>emptyList());
        assertTrue(dao.claimPending(3, "worker", new Timestamp(0), new Timestamp(1)).isEmpty());
        assertEquals(0, recorder.count("update"));
    }

    @Test
    public void testClaimPendingOnlyKeepsActuallyFlippedIds() {
        recorder.stub("selectClaimableIds", Arrays.asList(1L, 2L, 3L));
        recorder.stub("update", 1, 0, 1);
        List<Long> claimed = dao.claimPending(3, "worker-1", new Timestamp(0), new Timestamp(9));
        assertEquals(Arrays.asList(1L, 3L), claimed);

        DataTaskJobEntity patch = (DataTaskJobEntity) recorder.argsOf("update")[0];
        assertEquals(DataTaskStatus.RUNNING, patch.getStatus());
        assertEquals("worker-1", patch.getWorkerAddr());
        assertEquals(0L, patch.getStartTime().getTime());
        assertEquals(9L, patch.getLeaseExpireAt().getTime());
    }

    @Test
    public void testHeartbeatRefreshesProgressAndLease() {
        recorder.stub("update", 1, 0);
        assertTrue(dao.heartbeat(7L, 12345L, new Timestamp(42)));
        DataTaskJobEntity patch = (DataTaskJobEntity) recorder.argsOf("update")[0];
        assertEquals(Long.valueOf(12345L), patch.getTotalRows());
        assertEquals(42L, patch.getLeaseExpireAt().getTime());
        assertFalse(dao.heartbeat(7L, 1L, new Timestamp(1)));
    }

    @Test
    public void testFinishSuccessClearsLeaseAndStoresArtifact() {
        recorder.stub("update", 1);
        assertTrue(dao.finishSuccess(7L, 10L, "file://out.csv", "{\"rows\":10}", new Timestamp(5)));
        DataTaskJobEntity patch = (DataTaskJobEntity) recorder.argsOf("update")[0];
        assertEquals(DataTaskStatus.SUCCESS, patch.getStatus());
        assertEquals(Long.valueOf(10L), patch.getTotalRows());
        assertEquals("file://out.csv", patch.getArtifactUri());
        assertEquals("{\"rows\":10}", patch.getArtifactInfo());
        assertEquals(5L, patch.getFinishTime().getTime());
        assertNull(patch.getLeaseExpireAt());
    }

    @Test
    public void testFinishFailureRecordsError() {
        recorder.stub("update", 1);
        assertTrue(dao.finishFailure(7L, "boom", 5L, new Timestamp(5)));
        DataTaskJobEntity patch = (DataTaskJobEntity) recorder.argsOf("update")[0];
        assertEquals(DataTaskStatus.FAILED, patch.getStatus());
        assertEquals("boom", patch.getErrorMessage());
        assertEquals(Long.valueOf(5L), patch.getTotalRows());
    }

    @Test
    public void testCancelFlags() {
        recorder.stub("update", 1, 1);
        assertTrue(dao.markCancelRequested(7L));
        assertEquals(Boolean.TRUE, ((DataTaskJobEntity) recorder.argsOf("update")[0]).getCancelRequested());

        assertTrue(dao.cancelIfPending(7L));
        DataTaskJobEntity patch = (DataTaskJobEntity) recorder.calls.get("update").get(1)[0];
        assertEquals(DataTaskStatus.CANCELED, patch.getStatus());
        assertNotNull(patch.getFinishTime());
        assertEquals(Boolean.FALSE, patch.getCancelRequested());
    }

    @Test
    public void testReapExpiredAndActiveChecks() {
        recorder.stub("failExpiredLeases", 5);
        assertEquals(5, dao.reapExpired("expired"));

        recorder.stub("selectCount", 2L, 0L);
        assertTrue(dao.hasActiveByDef(1L));
        assertFalse(dao.hasActiveByDef(2L));
    }

    /**
     * The reaper has to know WHICH jobs it reaped to announce them: only the jobs whose guarded flip
     * succeeded come back, each as the row the event is built from. A job whose lease was renewed between
     * the scan and the flip answers 0 and is neither read back nor announced.
     */
    @Test
    public void testReapExpiredReturningKeepsOnlyTheJobsItFlipped() {
        recorder.stub("selectExpiredLeaseIds", Arrays.asList(1L, 2L, 3L));
        recorder.stub("failExpiredLease", 1, 0, 1);
        recorder.stub("selectById",
                DataTaskJobEntity.builder().id(1L).build(),
                DataTaskJobEntity.builder().id(3L).build());

        List<DataTaskJobEntity> reaped = dao.reapExpiredReturning("lease lost");

        assertEquals(2, reaped.size());
        assertEquals(Long.valueOf(1L), reaped.get(0).getId());
        assertEquals(Long.valueOf(3L), reaped.get(1).getId());
        assertEquals(3, recorder.count("failExpiredLease"));
        Object[] firstFlip = recorder.argsOf("failExpiredLease");
        assertEquals(Long.valueOf(1L), firstFlip[0]);
        assertEquals("lease lost", firstFlip[1]);
        assertEquals("the job that slipped away is not read back", 2, recorder.count("selectById"));
    }

    @Test
    public void testSearchPushesThePageWindowDownAndReadsOnlyViewColumns() {
        DataTaskJobEntity entity = DataTaskJobEntity.builder().id(1L).build();
        recorder.stub("selectList", Collections.singletonList(entity));
        assertEquals(entity, dao.search(5L, DataTaskStatus.RUNNING, 40L, 20).get(0));
        assertEquals(1, recorder.count("selectList"));

        QueryWrapper<?> wrapper = (QueryWrapper<?>) recorder.argsOf("selectList")[0];
        String sql = wrapper.getSqlSegment();
        // each filter is bound to its own column. status carries EnumTypeHandler, so the wrapper must bind
        // the enum itself, never status.name() (MyBatis-Plus would route a String through the handler
        // and fail); and the def_id value must not end up on the status column or the other way round
        assertEquals(Arrays.asList(condition("def_id", 5L), condition("status", DataTaskStatus.RUNNING)),
                conditions(wrapper));
        // ... and the enum is bound through its handler: the status placeholder declares it
        assertTrue(sql, Pattern.compile("status = #\\{ew\\.paramNameValuePairs\\.\\w+,typeHandler=org\\.apache\\.ibatis\\.type\\.EnumTypeHandler}")
                .matcher(sql).find());
        assertTrue(sql, sql.contains("ORDER BY id DESC"));
        assertTrue(sql, sql.contains("LIMIT 20 OFFSET 40"));
        // exactly the fourteen view columns in order: nothing extra (the large snapshot / params_json
        // columns stay in the database), nothing missing (error_message, def_name, ... used to be
        // unpinned: dropping one of them from the select broke the list with this test staying green)
        assertEquals(JOB_VIEW_COLUMNS, Arrays.asList(wrapper.getSqlSelect().split("\\s*,\\s*")));
    }

    @Test
    public void testSearchWithoutFiltersPagesTheWholeTableNewestFirst() {
        recorder.stub("selectList", Collections.<DataTaskJobEntity>emptyList());
        assertTrue(dao.search(null, null, 0L, 1000).isEmpty());
        QueryWrapper<?> wrapper = (QueryWrapper<?>) recorder.argsOf("selectList")[0];
        String sql = wrapper.getSqlSegment();
        assertTrue(sql, sql.contains("ORDER BY id DESC LIMIT 1000 OFFSET 0"));
        assertEquals("no filter condition without a filter", Collections.emptyList(), conditions(wrapper));
        assertTrue(wrapper.getParamNameValuePairs().isEmpty());
        assertEquals("the unfiltered page reads the same view columns", JOB_VIEW_COLUMNS,
                Arrays.asList(wrapper.getSqlSelect().split("\\s*,\\s*")));
    }

    @Test
    public void testCountMatchesTheSearchFiltersWithoutOrderingOrPaging() {
        recorder.stub("selectCount", 57L);
        assertEquals(57L, dao.count(5L, DataTaskStatus.FAILED));
        assertEquals(1, recorder.count("selectCount"));
        QueryWrapper<?> wrapper = (QueryWrapper<?>) recorder.argsOf("selectCount")[0];
        String sql = wrapper.getSqlSegment();
        assertEquals("the count is filtered by the same columns as the search",
                Arrays.asList(condition("def_id", 5L), condition("status", DataTaskStatus.FAILED)),
                conditions(wrapper));
        assertFalse(sql, sql.toUpperCase().contains("LIMIT"));
        assertFalse(sql, sql.contains("ORDER BY"));
        assertEquals("a count is never answered by the list query", 0, recorder.count("selectList"));

        recorder.stub("selectCount", 0L);
        assertEquals(0L, dao.count(null, null));
    }

    @Test
    public void testMissingCountReadsAsZero() {
        // the mapper returned no row/number: the page must not fail on an unboxed null
        assertEquals(0L, dao.count(null, DataTaskStatus.PENDING));
    }
}
