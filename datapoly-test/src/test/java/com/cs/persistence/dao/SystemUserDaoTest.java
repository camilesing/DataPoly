// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.persistence.entity.SystemUserEntity;
import com.cs.persistence.mapper.SystemUserMapper;
import com.cs.testing.MapperRecorder;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.*;

public class SystemUserDaoTest {

    private MapperRecorder recorder;
    private SystemUserDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(SystemUserEntity.class);
    }

    @Before
    public void setUp() {
        recorder = new MapperRecorder();
        dao = new SystemUserDao();
        DataTaskTestSupport.setField(dao, "systemUserMapper", recorder.create(SystemUserMapper.class));
    }

    /**
     * The password rotation is one conditional UPDATE. It must not read the row and write it back whole:
     * the row read a moment earlier would undo a lock or a demotion the admin console applied in between,
     * so neither a lookup nor an updateById may happen, and the SET names the password column only.
     */
    @Test
    public void testUpdateUserPasswordIsOneConditionalUpdate() {
        dao.updateUserPassword("alice", "new-hash");

        assertEquals(0, recorder.count("selectOne"));
        assertEquals(0, recorder.count("updateById"));
        Object[] args = recorder.argsOf("update");
        assertNull(args[0]);
        AbstractWrapper<?, ?, ?> wrapper = (AbstractWrapper<?, ?, ?>) args[1];
        assertTrue(wrapper.getSqlSet(), wrapper.getSqlSet().contains("password"));
        assertFalse(wrapper.getSqlSet(), wrapper.getSqlSet().contains("locked"));
        assertFalse(wrapper.getSqlSet(), wrapper.getSqlSet().contains("role"));
        assertTrue(wrapper.getSqlSegment(), wrapper.getSqlSegment().contains("username"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue("alice"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue("new-hash"));
    }

    @Test
    public void testCountUnlockedAdminsAsksForUnlockedAdminRows() {
        recorder.stub("selectCount", 2L);
        assertEquals(2L, dao.countUnlockedAdmins());

        AbstractWrapper<?, ?, ?> wrapper = (AbstractWrapper<?, ?, ?>) recorder.argsOf("selectCount")[0];
        String where = wrapper.getSqlSegment();
        assertTrue(where, where.contains("role"));
        assertTrue(where, where.contains("locked"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue("ADMIN"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(false));
    }
}
