// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.cs.common.exception.CommonException;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.PersistenceTestSupport;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.persistence.entity.VersionCommitEntity;
import com.cs.persistence.mapper.VersionCommitMapper;
import com.cs.testing.MapperRecorder;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.*;

import static org.junit.Assert.*;

public class VersionCommitDaoTest {

    private MapperRecorder recorder;
    private VersionCommitDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        PersistenceTestSupport.initTableInfo(com.cs.persistence.entity.VersionCommitEntity.class);
    }

    /** What {@link #setUp()} registered; closed after every test so the registry holds what it held before. */
    private Registration spring;

    @Before
    public void setUp() throws Exception {
        recorder = new MapperRecorder();
        dao = new VersionCommitDao();
        DataTaskTestSupport.setField(dao, "versionCommitMapper", recorder.create(VersionCommitMapper.class));
        // createVersion resolves itself through SpringUtil: the container serves this dao
        spring = HutoolSpringStub.install(dao);
    }

    @After
    public void tearDown() {
        spring.close();
    }

    @Test
    public void testDoCreateVersionStartsAtOne() {
        recorder.stub("getMaxVersion", (Object) null);
        VersionCommitEntity created = dao.doCreateVersion(5L, "desc", "content");
        assertEquals(Long.valueOf(5L), created.getBizId());
        assertEquals(Integer.valueOf(1), created.getVersion());
        assertEquals("desc", created.getDescription());
        assertEquals("content", created.getContent());
    }

    @Test
    public void testDoCreateVersionIncrementsMax() {
        recorder.stub("getMaxVersion", 7);
        assertEquals(Integer.valueOf(8), dao.doCreateVersion(5L, null, null).getVersion());
    }

    @Test
    public void testCreateVersionRetriesOnDuplicateKeyThenSucceeds() {
        recorder.stub("getMaxVersion", null, null, null);
        recorder.stub("insert",
                new DuplicateKeyException("dup"), new DuplicateKeyException("dup"), (Object) null);
        VersionCommitEntity created = dao.createVersion(5L, "desc", "content");
        assertEquals(Integer.valueOf(1), created.getVersion());
        assertEquals(3, recorder.count("insert"));
    }

    @Test
    public void testCreateVersionGivesUpAfterMaxAttempts() {
        recorder.stub("getMaxVersion", null, null, null);
        recorder.stub("insert",
                new DuplicateKeyException("dup"), new DuplicateKeyException("dup"), new DuplicateKeyException("dup"));
        try {
            dao.createVersion(5L, "desc", "content");
            fail("persistent conflicts must surface as CommonException");
        } catch (CommonException expected) {
            assertEquals(3, recorder.count("insert"));
        }
    }

    @Test
    public void testLookups() {
        VersionCommitEntity entity = VersionCommitEntity.builder().id(1L).build();
        recorder.stub("getLatestVersion", entity);
        assertSame(entity, dao.getLatestVersion(5L));

        recorder.stub("selectById", entity);
        assertSame(entity, dao.getByCommitId(1L));

        recorder.stub("selectList", Collections.singletonList(entity), Collections.singletonList(entity));
        assertEquals(entity, dao.getVersionList(5L, true).get(0));
        assertEquals(entity, dao.getVersionList(5L, false).get(0));
    }
}
