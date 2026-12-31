// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import com.cs.common.dto.PageResult;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.EntitySearchRequest;
import com.cs.persistence.dao.ApiAssignmentDao;
import com.cs.persistence.dao.ApiGroupDao;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.dao.AppClientDao;
import com.cs.persistence.entity.ApiGroupEntity;
import com.cs.persistence.mapper.ApiGroupMapper;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.testing.MapperRecorder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.*;

import static org.junit.Assert.*;

public class ApiGroupServiceTest {

    private MapperRecorder groupRecorder;
    private MapperRecorder assignmentRecorder;
    private MapperRecorder onlineRecorder;
    private MapperRecorder clientRecorder;
    private ApiGroupService service;

    @org.junit.BeforeClass
    public static void initEntityMetadata() {
        com.cs.persistence.PersistenceTestSupport.initTableInfo(com.cs.persistence.entity.ApiGroupEntity.class);
    }

    @Before
    public void setUp() throws Exception {
        groupRecorder = new MapperRecorder();
        assignmentRecorder = new MapperRecorder();
        onlineRecorder = new MapperRecorder();
        clientRecorder = new MapperRecorder();

        ApiAssignmentDao assignmentDao = new ApiAssignmentDao();
        DataTaskTestSupport.setField(assignmentDao, "apiAssignmentMapper", assignmentRecorder.create(
                com.cs.persistence.mapper.ApiAssignmentMapper.class));
        ApiOnlineDao onlineDao = new ApiOnlineDao();
        DataTaskTestSupport.setField(onlineDao, "apiOnlineMapper",
                onlineRecorder.create(com.cs.persistence.mapper.ApiOnlineMapper.class));
        AppClientDao appClientDao = new AppClientDao();
        DataTaskTestSupport.setField(appClientDao, "appClientMapper",
                clientRecorder.create(com.cs.persistence.mapper.AppClientMapper.class));
        DataTaskTestSupport.setField(appClientDao, "clientAuthMapper",
                clientRecorder.create(com.cs.persistence.mapper.ClientGroupMapper.class));

        service = new ApiGroupService();
        ApiGroupDao groupDao = new ApiGroupDao();
        DataTaskTestSupport.setField(groupDao, "apiGroupMapper", groupRecorder.create(ApiGroupMapper.class));
        DataTaskTestSupport.setField(service, "apiGroupDao", groupDao);
        DataTaskTestSupport.setField(service, "apiAssignmentDao", assignmentDao);
        DataTaskTestSupport.setField(service, "appClientDao", appClientDao);

        installOnlineDao(onlineDao);
        com.github.pagehelper.PageHelper.clearPage();
    }

    /** What {@link #installOnlineDao(ApiOnlineDao)} registered; closed after every test so the registry holds what it held before. */
    private Registration spring;

    @After
    public void tearDown() {
        com.github.pagehelper.PageHelper.clearPage();
        spring.close();
    }

    private void installOnlineDao(final ApiOnlineDao onlineDao) {
        spring = HutoolSpringStub.install(onlineDao);
    }

    @Test
    public void testCreateGroupTranslatesDuplicateKey() {
        service.createGroup("g");
        assertEquals(1, groupRecorder.count("insert"));

        groupRecorder.stub("insert", new DuplicateKeyException("dup"));
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS,
                () -> service.createGroup("g"));
    }

    @Test
    public void testUpdateGroupRequiresExistingRow() {
        groupRecorder.stub("selectById", (Object) null);
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                () -> service.updateGroup(5L, "new-name"));

        ApiGroupEntity entity = ApiGroupEntity.builder().id(5L).name("old").build();
        groupRecorder.stub("selectById", entity);
        service.updateGroup(5L, "new-name");
        assertEquals("new-name", entity.getName());
        assertEquals(1, groupRecorder.count("updateById"));
    }

    @Test
    public void testDeleteGroupGuards() {
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_INVALID_ARGUMENT, () -> service.deleteGroup(1L));
        assertEquals("the default group is refused before any usage lookup: a bad request, not an in-use one",
                0, assignmentRecorder.count("selectCount") + onlineRecorder.count("selectCount"));

        assignmentRecorder.stub("selectCount", 1L);
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_RESOURCE_ALREADY_USED,
                () -> service.deleteGroup(5L));
        assertEquals(0, groupRecorder.count("deleteById"));
        assertEquals("refused because of its assignments: the online APIs were not even asked",
                0, onlineRecorder.count("selectCount"));

        assignmentRecorder.stub("selectCount", 0L);
        onlineRecorder.stub("selectCount", 2L);
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_RESOURCE_ALREADY_USED,
                () -> service.deleteGroup(5L));
        assertEquals(0, groupRecorder.count("deleteById"));
        assertEquals("this refusal came from the online APIs: that lookup did happen",
                1, onlineRecorder.count("selectCount"));
    }

    @Test
    public void testDeleteGroupHappyPathCascadesClientAuth() {
        assignmentRecorder.stub("selectCount", 0L);
        onlineRecorder.stub("selectCount", 0L);
        service.deleteGroup(5L);
        assertEquals(1, groupRecorder.count("deleteById"));
        assertEquals(1, clientRecorder.count("delete"));
    }

    @Test
    public void testListAllWrapsPageHelperPagination() {
        groupRecorder.stub("selectList", Arrays.asList(ApiGroupEntity.builder().id(1L).build()));
        EntitySearchRequest request = new EntitySearchRequest();
        request.setPage(1);
        request.setSize(10);
        PageResult<ApiGroupEntity> result = service.listAll(request);
        assertEquals(1, result.getData().size());
        assertEquals(1, result.getPagination().getPage());
        assertEquals(10, result.getPagination().getSize());
    }
}
