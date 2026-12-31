// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.mapper.DataSourceMapper;
import com.cs.testing.MapperRecorder;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/**
 * Each dao method is a one-line mapper delegation (plus lambda-wrapper construction, which
 * needs {@link PersistenceTestSupport#initTableInfo} to resolve column names without a mapper parse).
 */
public class DataSourceDaoTest {

    private MapperRecorder recorder;
    private DataSourceDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(DataSourceEntity.class);
    }

    @Before
    public void setUp() {
        recorder = new MapperRecorder();
        dao = new DataSourceDao();
        DataTaskTestSupport.setField(dao, "dataSourceMapper", recorder.create(DataSourceMapper.class));
    }

    @Test
    public void insertPassesEntityThrough() {
        DataSourceEntity entity = DataSourceEntity.builder().name("mysql-prod").build();
        dao.insert(entity);
        assertSame(entity, recorder.argsOf("insert")[0]);
    }

    @Test
    public void getByIdReturnsMapperRow() {
        DataSourceEntity entity = new DataSourceEntity();
        recorder.stub("selectById", entity);
        assertSame(entity, dao.getById(5L));
        assertEquals(Long.valueOf(5L), recorder.argsOf("selectById")[0]);

        recorder.stub("selectById", (Object) null);
        assertNull(dao.getById(6L));
    }

    @Test
    public void getByNameQueriesByNameColumn() {
        DataSourceEntity entity = new DataSourceEntity();
        recorder.stub("selectOne", entity);
        assertSame(entity, dao.getByName("mysql-prod"));

        // looked up by an equality on the name column, with exactly that name bound
        AbstractWrapper<?, ?, ?> lookup = wrapperOf("selectOne", 0);
        assertTrue(lookup.getSqlSegment(), lookup.getSqlSegment().contains("name ="));
        assertEquals(Collections.singletonList("mysql-prod"),
                new ArrayList<>(lookup.getParamNameValuePairs().values()));
    }

    @Test
    public void listAllWithSearchTextBuildsLikeFilter() {
        DataSourceEntity entity = new DataSourceEntity();
        recorder.stub("selectList", Collections.singletonList(entity), Collections.singletonList(entity));
        assertEquals(entity, dao.listAll("prod").get(0));
        // no-arg and blank text both mean "no filter" — same mapper call shape
        assertEquals(entity, dao.listAll().get(0));
        recorder.calls("selectList").forEach(call -> assertNotNull(call[0]));

        // with text: a like on the name column carrying the wrapped text; without: no filter at all
        AbstractWrapper<?, ?, ?> filtered = wrapperOf("selectList", 0);
        assertTrue(filtered.getSqlSegment(), filtered.getSqlSegment().contains("name LIKE"));
        assertEquals(Collections.singletonList("%prod%"),
                new ArrayList<>(filtered.getParamNameValuePairs().values()));
        AbstractWrapper<?, ?, ?> unfiltered = wrapperOf("selectList", 1);
        assertFalse(unfiltered.getSqlSegment(), unfiltered.getSqlSegment().contains("LIKE"));
        assertTrue(unfiltered.getParamNameValuePairs().values().isEmpty());
    }

    /**
     * The wrapper of call number {@code round} of mapper method {@code method}; rendering it is
     * also what binds its parameters.
     */
    private AbstractWrapper<?, ?, ?> wrapperOf(String method, int round) {
        AbstractWrapper<?, ?, ?> wrapper =
                (AbstractWrapper<?, ?, ?>) recorder.calls(method).get(round)[0];
        wrapper.getSqlSegment();
        return wrapper;
    }

    @Test
    public void getAllIdListCollectsIdsIntoASet() {
        DataSourceEntity first = DataSourceEntity.builder().id(1L).build();
        DataSourceEntity second = DataSourceEntity.builder().id(2L).build();
        DataSourceEntity duplicate = DataSourceEntity.builder().id(1L).build();
        recorder.stub("selectList", Arrays.asList(first, second, duplicate));
        assertEquals(new HashSet<>(Arrays.asList(1L, 2L)), dao.getAllIdList());
    }

    @Test
    public void updateAndDeleteDelegateById() {
        DataSourceEntity entity = DataSourceEntity.builder().id(3L).name("renamed").build();
        dao.updateById(entity);
        assertSame(entity, recorder.argsOf("updateById")[0]);

        dao.deleteById(3L);
        assertEquals(Long.valueOf(3L), recorder.argsOf("deleteById")[0]);
    }

    @Test
    public void totalCountNarrowsMapperLong() {
        recorder.stub("selectCount", 7L);
        assertEquals(7, dao.getTotalCount());
        assertNull(recorder.argsOf("selectCount")[0]);
    }
    /**
     * create_time has whole-second precision on MySQL and rows created together share it: without a unique
     * tiebreaker a page window is free to repeat or skip one of them between two pages.
     */
    @Test
    public void listAllOrdersByCreateTimeThenId() {
        recorder.stub("selectList", java.util.Collections.emptyList());
        dao.listAll(null);
        com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> wrapper =
                (com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) recorder.argsOf("selectList")[0];
        String order = wrapper.getSqlSegment();
        assertTrue(order, order.contains("ORDER BY create_time DESC,id DESC"));
    }
}
