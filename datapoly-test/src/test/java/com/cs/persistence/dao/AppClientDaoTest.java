// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cs.common.dto.IdWithName;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.persistence.entity.AppClientEntity;
import com.cs.persistence.entity.ClientGroupEntity;
import com.cs.persistence.mapper.AppClientMapper;
import com.cs.persistence.mapper.ClientGroupMapper;
import com.cs.testing.MapperRecorder;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

public class AppClientDaoTest {

    private MapperRecorder appClientRecorder;
    private MapperRecorder clientGroupRecorder;
    private AppClientDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(com.cs.persistence.entity.AppClientEntity.class, com.cs.persistence.entity.ClientGroupEntity.class);
    }

    @Before
    public void setUp() {
        appClientRecorder = new MapperRecorder();
        clientGroupRecorder = new MapperRecorder();
        dao = new AppClientDao();
        DataTaskTestSupport.setField(dao, "appClientMapper", appClientRecorder.create(AppClientMapper.class));
        DataTaskTestSupport.setField(dao, "clientAuthMapper", clientGroupRecorder.create(ClientGroupMapper.class));
    }

    @Test
    public void testListAllVariants() {
        AppClientEntity entity = new AppClientEntity();
        appClientRecorder.stub("selectList", Collections.singletonList(entity), Collections.singletonList(entity));
        assertEquals(entity, dao.listAll().get(0));
        assertEquals(entity, dao.listAll("text").get(0));

        appClientRecorder.stub("searchAppClient", Collections.singletonList(entity));
        assertEquals(entity, dao.listAll("text", 5L).get(0));
        assertEquals("%text%", appClientRecorder.argsOf("searchAppClient")[0]);
        assertEquals(5L, appClientRecorder.argsOf("searchAppClient")[1]);

        appClientRecorder.stub("searchAppClient", Collections.singletonList(entity));
        assertEquals(entity, dao.listAll(null, 5L).get(0));
        assertNull(appClientRecorder.calls("searchAppClient").get(1)[0]);
    }

    @Test
    public void testLookups() {
        AppClientEntity entity = new AppClientEntity();
        entity.setId(9L);
        appClientRecorder.stub("selectById", entity);
        assertSame(entity, dao.getById(9L));

        appClientRecorder.stub("selectOne", entity, entity, (Object) null);
        assertSame(entity, dao.getByAppKey("key"));
        assertSame(entity, dao.getByAccessToken("token"));
        assertNull(dao.getByAccessToken("missing"));

        appClientRecorder.stub("selectList", Collections.singletonList(entity));
        assertEquals(entity, dao.getByName("name").get(0));
    }

    @Test
    public void testExistsAuthGroupsRequiresClient() {
        appClientRecorder.stub("selectOne", (Object) null);
        assertFalse(dao.existsAuthGroups("key", 5L));
        assertEquals("unknown app key must short-circuit", 0, clientGroupRecorder.count("selectCount"));

        AppClientEntity entity = new AppClientEntity();
        entity.setId(9L);
        appClientRecorder.stub("selectOne", entity);
        clientGroupRecorder.stub("selectCount", 1L, 0L);
        assertTrue(dao.existsAuthGroups("key", 5L));
        assertFalse(dao.existsAuthGroups("key", 6L));
    }

    @Test
    public void testTokenUpdateAndClear() {
        dao.updateTokenByAppKey("key", "new-token");
        Object[] update = appClientRecorder.argsOf("update");
        LambdaUpdateWrapper<?> wrapper = (LambdaUpdateWrapper<?>) update[1];
        String setClause = wrapper.getSqlSet();
        assertTrue(setClause.contains("access_token="));
        // the PostgreSQL schema never refreshes update_time on UPDATE and the ONLY_ONCE issuance
        // check reads it, so the token write has to touch it itself
        assertTrue(setClause.contains("update_time="));
        String where = wrapper.getSqlSegment();
        assertTrue(where, where.contains("app_key ="));
        Collection<Object> bound = wrapper.getParamNameValuePairs().values();
        assertTrue(bound.toString(), bound.contains("key"));
        assertTrue(bound.toString(), bound.contains("new-token"));

        dao.clearTokenByAppKey("key");
        assertNull(appClientRecorder.calls("update").get(1)[0]);
    }

    /** The one-shot consume is conditional on the token itself: the row is cleared only while it still carries it. */
    @Test
    public void testConsumeTokenClearsOnlyTheRowStillCarryingThatToken() {
        appClientRecorder.stub("update", 1);
        assertEquals(1, dao.consumeToken("key", "tok-1"));
        Object[] args = appClientRecorder.argsOf("update");
        assertNull(args[0]);
        AbstractWrapper<?, ?, ?> wrapper = (AbstractWrapper<?, ?, ?>) args[1];
        assertTrue(wrapper.getSqlSet(), wrapper.getSqlSet().contains("access_token="));
        String where = wrapper.getSqlSegment();
        assertTrue(where, where.contains("app_key =") && where.contains("access_token ="));
        assertTrue(wrapper.getParamNameValuePairs().containsValue("key"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue("tok-1"));
    }

    @Test
    public void testDeleteByIdRemovesAuthRows() {
        dao.deleteById(9L);
        assertEquals(1, appClientRecorder.count("deleteById"));
        assertEquals(1, clientGroupRecorder.count("delete"));
    }

    @Test
    public void testDeleteClientAuthByGroupId() {
        dao.deleteClientAuthByGroupId(5L);
        assertEquals(1, clientGroupRecorder.count("delete"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSaveAuthGroupDeduplicatesAndSetsClient() {
        dao.saveAuthGroup(5L, Arrays.asList(1L, 2L, 2L, 3L));
        assertEquals(1, clientGroupRecorder.count("delete"));
        List<ClientGroupEntity> inserted =
                (List<ClientGroupEntity>) clientGroupRecorder.argsOf("insertList")[0];
        assertEquals(3, inserted.size());
        for (ClientGroupEntity row : inserted) {
            assertEquals(Long.valueOf(5L), row.getClientId());
        }
        assertEquals(Long.valueOf(1L), inserted.get(0).getGroupId());
        assertEquals(Long.valueOf(2L), inserted.get(1).getGroupId());
        assertEquals(Long.valueOf(3L), inserted.get(2).getGroupId());
    }

    @Test
    public void testSaveAuthGroupWithoutGroupsOnlyDeletes() {
        dao.saveAuthGroup(5L, Collections.<Long>emptyList());
        dao.saveAuthGroup(5L, null);
        assertEquals(2, clientGroupRecorder.count("delete"));
        assertEquals(0, clientGroupRecorder.count("insertList"));
    }

    @Test
    public void testGetGroupAuthPassthrough() {
        IdWithName expected = new IdWithName();
        clientGroupRecorder.stub("getGroupAuth", Collections.singletonList(expected));
        assertSame(expected, dao.getGroupAuth(9L).get(0));
    }
    /**
     * create_time has whole-second precision on MySQL and rows created together share it: without a unique
     * tiebreaker a page window is free to repeat or skip one of them between two pages.
     */
    @Test
    public void listAllOrdersByCreateTimeThenId() {
        appClientRecorder.stub("selectList", java.util.Collections.emptyList());
        dao.listAll(null);
        com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> wrapper =
                (com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) appClientRecorder.argsOf("selectList")[0];
        String order = wrapper.getSqlSegment();
        assertTrue(order, order.contains("ORDER BY create_time DESC,id DESC"));
    }
}
