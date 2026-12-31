// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cs.common.enums.HttpMethodEnum;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.ModuleAssignmentEntity;
import com.cs.persistence.mapper.ApiAssignmentMapper;
import com.cs.persistence.mapper.ApiContextMapper;
import com.cs.testing.MapperRecorder;
import com.cs.testing.fixtures.ApiAssignments;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

public class ApiAssignmentDaoTest {

    private MapperRecorder assignmentRecorder;
    private MapperRecorder contextRecorder;
    private ApiAssignmentDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(com.cs.persistence.entity.ApiAssignmentEntity.class, com.cs.persistence.entity.ApiContextEntity.class);
    }

    @Before
    public void setUp() {
        assignmentRecorder = new MapperRecorder();
        contextRecorder = new MapperRecorder();
        ApiContextDao apiContextDao = new ApiContextDao();
        DataTaskTestSupport.setField(apiContextDao, "apiContextMapper",
                contextRecorder.create(ApiContextMapper.class));
        dao = new ApiAssignmentDao();
        DataTaskTestSupport.setField(dao, "apiAssignmentMapper",
                assignmentRecorder.create(ApiAssignmentMapper.class));
        DataTaskTestSupport.setField(dao, "apiContextDao", apiContextDao);
    }

    private ApiContextEntity context(Long id, Long apiId) {
        return ApiContextEntity.builder().id(id).apiId(apiId).build();
    }

    @Test
    public void testInsertRewiresContextRows() {
        ApiAssignmentEntity entity = ApiAssignments.stored(77L);
        entity.setContextList(new ArrayList<>(Collections.singletonList(context(1L, 999L))));
        dao.insert(entity);
        assertEquals(1, assignmentRecorder.count("insert"));
        ApiContextEntity inserted = (ApiContextEntity) contextRecorder.argsOf("insert")[0];
        assertNull("context ids must be reset for reinsert", inserted.getId());
        assertEquals(Long.valueOf(77L), inserted.getApiId());
    }

    @Test
    public void testInsertWithoutContextsSkipsBatch() {
        ApiAssignmentEntity entity = ApiAssignments.stored(1L);
        dao.insert(entity);
        assertEquals(0, contextRecorder.count("insert"));
    }

    @Test
    public void testUpdateReplacesContexts() {
        ApiAssignmentEntity entity = ApiAssignments.stored(77L);
        entity.setContextList(new ArrayList<>(Collections.singletonList(context(1L, 999L))));
        dao.update(entity);
        assertEquals(1, assignmentRecorder.count("updateById"));
        assertEquals(1, contextRecorder.count("delete"));
        ApiContextEntity inserted = (ApiContextEntity) contextRecorder.argsOf("insert")[0];
        assertNull(inserted.getId());
        assertEquals(Long.valueOf(77L), inserted.getApiId());
    }

    @Test
    public void testGetByIdWithAndWithoutSql() {
        ApiAssignmentEntity entity = ApiAssignments.stored(3L);
        assignmentRecorder.stub("selectById", entity, entity);
        contextRecorder.stub("selectList",
                Collections.singletonList(context(1L, 3L)), Collections.<ApiContextEntity>emptyList());

        ApiAssignmentEntity withSql = dao.getById(3L, true);
        assertEquals(1, withSql.getContextList().size());

        dao.getById(3L, false);
        assertEquals("second lookup must not query contexts again", 1, contextRecorder.count("selectList"));
    }

    @Test
    public void testGetByIdsAndModuleAssignments() {
        ApiAssignmentEntity entity = ApiAssignments.stored(1L);
        assignmentRecorder.stub("selectBatchIds", Collections.singletonList(entity));
        assertEquals(entity, dao.getByIds(Collections.singletonList(1L)).get(0));

        ModuleAssignmentEntity moduleAssignment = new ModuleAssignmentEntity();
        assignmentRecorder.stub("getModuleAssignments", Collections.singletonList(moduleAssignment));
        assertSame(moduleAssignment, dao.getModuleAssignments().get(0));
    }

    @Test
    public void testGetByUkLoadsContexts() {
        ApiAssignmentEntity entity = ApiAssignments.stored(3L);
        assignmentRecorder.stub("selectOne", entity, (Object) null);
        contextRecorder.stub("selectList", Collections.singletonList(context(1L, 3L)));

        assertEquals(1, dao.getByUk(HttpMethodEnum.GET, "/p").getContextList().size());
        assertNull(dao.getByUk(HttpMethodEnum.POST, "/missing"));
        // method column carries EnumTypeHandler, so the wrapper must bind the enum itself,
        // never method.name(): MyBatis-Plus would route a String through EnumTypeHandler and fail
        QueryWrapper<?> wrapper = (QueryWrapper<?>) assignmentRecorder.argsOf("selectOne")[0];
        wrapper.getSqlSegment();
        assertTrue(wrapper.getParamNameValuePairs().containsValue(HttpMethodEnum.GET));
    }

    @Test
    public void testSearchAllWrapsSearchText() {
        assignmentRecorder.stub("searchAll", Collections.<ApiAssignmentEntity>emptyList());
        dao.searchAll(1L, 2L, Boolean.TRUE, Boolean.TRUE, "text", Boolean.FALSE);
        Object[] args = assignmentRecorder.argsOf("searchAll");
        assertEquals(1L, args[0]);
        assertEquals(2L, args[1]);
        assertEquals(Boolean.TRUE, args[2]);
        assertEquals(Boolean.TRUE, args[3]);
        assertEquals("%text%", args[4]);
        assertEquals(Boolean.FALSE, args[5]);

        dao.searchAll(null, null, null, null, "", null);
        assertEquals("blank search text is passed through unchanged", "", assignmentRecorder.calls("searchAll").get(1)[4]);
    }

    @Test
    public void testListAllAndExistChecks() {
        assignmentRecorder.stub("selectList", Collections.<ApiAssignmentEntity>emptyList());
        assertTrue(dao.listAll().isEmpty());

        assignmentRecorder.stub("selectCount", 2L, 0L, 2L, 0L, 2L, 0L);
        assertTrue(dao.existsDataSourceById(1L));
        assertFalse(dao.existsDataSourceById(2L));
        assertTrue(dao.existsGroupById(1L));
        assertFalse(dao.existsGroupById(2L));
        assertTrue(dao.existsModuleById(1L));
        assertFalse(dao.existsModuleById(2L));

        // each existence check asks for rows of its own foreign key: the count alone would not
        // notice one of them counting by the wrong column
        assertCountsRowsOf(assignmentRecorder, 0, "datasource_id", 1L);
        assertCountsRowsOf(assignmentRecorder, 2, "group_id", 1L);
        assertCountsRowsOf(assignmentRecorder, 4, "module_id", 1L);
    }

    /**
     * The count probe of the mapper call number {@code round} asks for rows with {@code id} in
     * {@code column} — and binds nothing else.
     */
    private static void assertCountsRowsOf(MapperRecorder recorder, int round, String column, Long id) {
        QueryWrapper<?> probe = (QueryWrapper<?>) recorder.calls("selectCount").get(round)[0];
        // rendering the segment is also what binds the parameters the probe reads back
        assertTrue(probe.getSqlSegment(), probe.getSqlSegment().contains(column + " ="));
        assertEquals("exactly the foreign key is bound", Collections.singletonList(id),
                new ArrayList<>(probe.getParamNameValuePairs().values()));
    }

    @Test
    public void testDeleteByIdAndGroupResets() {
        dao.deleteById(5L);
        assertEquals(1, contextRecorder.count("delete"));
        assertEquals(1, assignmentRecorder.count("deleteById"));

        dao.resetGroupByGroupId(5L);
        assertEquals(1, assignmentRecorder.count("resetGroup"));

        dao.updateGroup(5L, Arrays.asList(1L, 2L));
        assertEquals(1, assignmentRecorder.count("updateGroup"));
        dao.updateGroup(5L, Collections.<Long>emptyList());
        dao.updateGroup(5L, null);
        assertEquals(1, assignmentRecorder.count("updateGroup"));
    }

    @Test
    public void testUpgradeAssignmentDelegation() {
        assignmentRecorder.stub("getUpgradeOnlineAssignments", Collections.singletonList(9L));
        assertEquals(Long.valueOf(9L), dao.getUpgradeOnlineAssignments().get(0));

        dao.resetUpgradeOnlineAssignments(Collections.singletonList(9L));
        assertEquals(1, assignmentRecorder.count("resetUpgradeOnlineAssignments"));
        dao.resetUpgradeOnlineAssignments(Collections.<Long>emptyList());
        dao.resetUpgradeOnlineAssignments(null);
        assertEquals(1, assignmentRecorder.count("resetUpgradeOnlineAssignments"));
    }
}
