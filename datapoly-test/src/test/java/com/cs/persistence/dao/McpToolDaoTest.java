// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.persistence.entity.McpToolEntity;
import com.cs.persistence.mapper.McpToolMapper;
import com.cs.testing.MapperRecorder;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.*;

public class McpToolDaoTest {

    private MapperRecorder recorder;
    private McpToolDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(McpToolEntity.class);
    }

    @Before
    public void setUp() {
        recorder = new MapperRecorder();
        dao = new McpToolDao();
        DataTaskTestSupport.setField(dao, "mcpToolMapper", recorder.create(McpToolMapper.class));
    }

    /**
     * create_time has whole-second precision on MySQL and tools created together share it: without a unique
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
