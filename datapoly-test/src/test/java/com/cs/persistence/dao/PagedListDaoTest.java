// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.persistence.mapper.ApiAssignmentMapper;
import com.cs.persistence.mapper.ApiGroupMapper;
import com.cs.persistence.mapper.ApiModuleMapper;
import com.cs.persistence.mapper.ApiOnlineMapper;
import com.cs.persistence.mapper.AppClientMapper;
import com.cs.persistence.mapper.DataSourceMapper;
import com.cs.persistence.mapper.McpClientMapper;
import com.cs.persistence.mapper.McpToolMapper;
import com.cs.testing.MapperRecorder;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/**
 * Paged admin list queries (PageUtils.getPage / PageHelper) must not carry their own
 * trailing LIMIT: PageHelper appends "LIMIT ?" without merging, so "LIMIT 10000 LIMIT ?"
 * fails to parse in MySQL. Only the unpaginated full scans keep ListGuard.LIMIT_SQL.
 */
public class PagedListDaoTest {

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(
                com.cs.persistence.entity.ApiGroupEntity.class,
                com.cs.persistence.entity.ApiModuleEntity.class,
                com.cs.persistence.entity.DataSourceEntity.class,
                com.cs.persistence.entity.AppClientEntity.class,
                com.cs.persistence.entity.McpClientEntity.class,
                com.cs.persistence.entity.McpToolEntity.class,
                com.cs.persistence.entity.ApiAssignmentEntity.class,
                com.cs.persistence.entity.ApiOnlineEntity.class);
    }

    private MapperRecorder groupRecorder;
    private MapperRecorder moduleRecorder;
    private MapperRecorder dataSourceRecorder;
    private MapperRecorder appClientRecorder;
    private MapperRecorder mcpClientRecorder;
    private MapperRecorder mcpToolRecorder;
    private MapperRecorder assignmentRecorder;
    private MapperRecorder onlineRecorder;

    @Before
    public void setUp() {
        groupRecorder = new MapperRecorder();
        moduleRecorder = new MapperRecorder();
        dataSourceRecorder = new MapperRecorder();
        appClientRecorder = new MapperRecorder();
        mcpClientRecorder = new MapperRecorder();
        mcpToolRecorder = new MapperRecorder();
        assignmentRecorder = new MapperRecorder();
        onlineRecorder = new MapperRecorder();
    }

    private String sqlSegmentOf(MapperRecorder recorder) {
        Object[] args = recorder.argsOf("selectList");
        assertEquals("single-arg selectList expected", 1, args.length);
        return ((Wrapper<?>) args[0]).getSqlSegment();
    }

    @Test
    public void testPagedListQueriesLeaveLimitToPageHelper() {
        ApiGroupDao apiGroupDao = new ApiGroupDao();
        DataTaskTestSupport.setField(apiGroupDao, "apiGroupMapper", groupRecorder.create(ApiGroupMapper.class));
        ApiModuleDao apiModuleDao = new ApiModuleDao();
        DataTaskTestSupport.setField(apiModuleDao, "apiModuleMapper", moduleRecorder.create(ApiModuleMapper.class));
        DataSourceDao dataSourceDao = new DataSourceDao();
        DataTaskTestSupport.setField(dataSourceDao, "dataSourceMapper", dataSourceRecorder.create(DataSourceMapper.class));
        AppClientDao appClientDao = new AppClientDao();
        DataTaskTestSupport.setField(appClientDao, "appClientMapper", appClientRecorder.create(AppClientMapper.class));
        McpClientDao mcpClientDao = new McpClientDao();
        DataTaskTestSupport.setField(mcpClientDao, "mcpClientMapper", mcpClientRecorder.create(McpClientMapper.class));
        McpToolDao mcpToolDao = new McpToolDao();
        DataTaskTestSupport.setField(mcpToolDao, "mcpToolMapper", mcpToolRecorder.create(McpToolMapper.class));

        groupRecorder.stub("selectList", Collections.emptyList(), Collections.emptyList());
        apiGroupDao.listAll(null);
        apiGroupDao.listAll("text");
        moduleRecorder.stub("selectList", Collections.emptyList(), Collections.emptyList());
        apiModuleDao.listAll(null);
        apiModuleDao.listAll("text");
        dataSourceRecorder.stub("selectList", Collections.emptyList(), Collections.emptyList());
        dataSourceDao.listAll(null);
        dataSourceDao.listAll("text");
        appClientRecorder.stub("selectList", Collections.emptyList(), Collections.emptyList());
        appClientDao.listAll(null);
        appClientDao.listAll("text");
        mcpClientRecorder.stub("selectList", Collections.emptyList());
        mcpClientDao.listAll(null);
        mcpToolRecorder.stub("selectList", Collections.emptyList());
        mcpToolDao.listAll(null);

        for (MapperRecorder recorder : Arrays.asList(groupRecorder, moduleRecorder, dataSourceRecorder,
                appClientRecorder, mcpClientRecorder, mcpToolRecorder)) {
            String segment = sqlSegmentOf(recorder);
            assertFalse("paged query must not carry its own LIMIT, got: " + segment,
                    segment.contains("LIMIT"));
        }
    }

    @Test
    public void testUnpaginatedRegistryScansKeepGuardLimit() {
        ApiAssignmentDao apiAssignmentDao = new ApiAssignmentDao();
        DataTaskTestSupport.setField(apiAssignmentDao, "apiAssignmentMapper",
                assignmentRecorder.create(ApiAssignmentMapper.class));
        ApiOnlineDao apiOnlineDao = new ApiOnlineDao();
        DataTaskTestSupport.setField(apiOnlineDao, "apiOnlineMapper",
                onlineRecorder.create(ApiOnlineMapper.class));

        assignmentRecorder.stub("selectList", Collections.emptyList());
        apiAssignmentDao.listAll();
        onlineRecorder.stub("selectList", Collections.emptyList());
        apiOnlineDao.listAll();

        assertTrue(sqlSegmentOf(assignmentRecorder).contains(ListGuard.LIMIT_SQL));
        assertTrue(sqlSegmentOf(onlineRecorder).contains(ListGuard.LIMIT_SQL));
    }
}
