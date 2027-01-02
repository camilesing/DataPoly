// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence;

import com.cs.common.dto.PageResult;
import com.cs.common.enums.AliveTimeEnum;
import com.cs.common.enums.DataTaskStatus;
import com.cs.common.enums.DurationTimeEnum;
import com.cs.common.enums.HttpMethodEnum;
import com.cs.common.enums.OnOffEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.enums.WhiteBlackEnum;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.manager.service.AccessLogCleanService;
import com.cs.persistence.dao.ApiAssignmentDao;
import com.cs.persistence.dao.ApiGroupDao;
import com.cs.persistence.dao.ApiModuleDao;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.dao.AppClientDao;
import com.cs.persistence.dao.DataTaskDefDao;
import com.cs.persistence.dao.DataTaskJobDao;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.dao.FirewallRulesDao;
import com.cs.persistence.dao.ScriptFunctionDao;
import com.cs.persistence.dao.ScriptTemplateDao;
import com.cs.persistence.entity.ScriptTemplateEntity;
import com.cs.persistence.dao.VersionCommitDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiGroupEntity;
import com.cs.persistence.entity.ApiModuleEntity;
import com.cs.persistence.entity.ApiOnlineEntity;
import com.cs.persistence.entity.AppClientEntity;
import com.cs.persistence.entity.ClientGroupEntity;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.entity.DataTaskDefEntity;
import com.cs.persistence.entity.DataTaskJobEntity;
import com.cs.persistence.entity.FirewallRulesEntity;
import com.cs.persistence.entity.ScriptFunctionEntity;
import com.cs.persistence.entity.VersionCommitEntity;
import com.cs.persistence.mapper.AccessRecordMapper;
import com.cs.persistence.util.PageUtils;
import org.apache.ibatis.annotations.Param;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.core.NestedRuntimeException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The meta-store contract, run on the real engines: the Liquibase changelogs of MySQL and PostgreSQL,
 * the MyBatis-Plus mapping, every hand-written mapper statement, and the semantics the two engines
 * are meant to share (update_time, full-replacement updates, bounded sweeps, the version-create retry).
 * The DAO unit tests drive fakes; a typo inside an annotation statement, a wrong dialect branch or a
 * column the mapping forgot could only ever surface here.
 *
 * <p>Skipped as a whole when no Docker daemon answers (see {@link MetaStoreDatabase}).</p>
 */
public abstract class MetaStoreContractTest {

    private static final long DAY_MILLIS = 24L * 60 * 60 * 1000;
    private static final Set<String> SQL_MARKS =
            new HashSet<>(Arrays.asList("Select", "Insert", "Update", "Delete"));

    /** Ids of the business rows {@link #seedBusinessRows()} writes on a freshly migrated store. */
    private static final class Seeded {
        long dataSourceId;
        long groupId;
        long moduleId;
        long assignmentId;
        long commitId;
        long clientId;
        long defId;
    }

    protected abstract MetaStore.Dialect dialect();

    private MetaStore store;
    private JdbcTemplate jdbc;
    private Seeded seeded;

    @BeforeClass
    public static void requireDocker() {
        Assume.assumeTrue("Docker is not available on this machine: the real meta-store contract is skipped",
                MetaStoreDatabase.dockerAvailable());
    }

    @Before
    public void openStore() throws Exception {
        store = MetaStore.migrate(dialect(), "it_" + getClass().getSimpleName().toLowerCase(Locale.ROOT));
        jdbc = new JdbcTemplate(store.dataSource);
    }

    @After
    public void closeStore() throws Exception {
        if (null != store) {
            store.close();
        }
    }

    // ------------------------------------------------------------------ migrations and seeds

    @Test
    public void migrationsApplyCleanlyAndASecondStartHasNothingToDo() throws Exception {
        assertEquals(store.changeSets, count("SELECT COUNT(*) FROM DATAPOLY_DB_CHANGE_LOG_RECORD"));
        assertEquals("every recorded changeset ran (MARK_RAN included: the MySQL token index is guarded by a precondition)",
                store.changeSets,
                count("SELECT COUNT(*) FROM DATAPOLY_DB_CHANGE_LOG_RECORD WHERE EXECTYPE IN ('EXECUTED', 'MARK_RAN')"));
        assertEquals("an up-to-date database has nothing left to run on the next manager start",
                0, store.pendingChangeSets());
        for (String table : new String[]{"DATAPOLY_SYSTEM_USER", "DATAPOLY_DATASOURCE", "DATAPOLY_API_GROUP",
                "DATAPOLY_API_MODULE", "DATAPOLY_API_ASSIGNMENT", "DATAPOLY_API_CONTEXT", "DATAPOLY_API_ONLINE",
                "DATAPOLY_APP_CLIENT", "DATAPOLY_CLIENT_GROUP", "DATAPOLY_FIREWALL_RULES", "DATAPOLY_UNIFY_ALARM",
                "DATAPOLY_MCP_CLIENT", "DATAPOLY_MCP_TOOL", "DATAPOLY_VERSION_COMMIT", "DATAPOLY_SYSTEM_PARAM",
                "DATAPOLY_DATA_TASK_DEF", "DATAPOLY_DATA_TASK_JOB", "DATAPOLY_DATA_TASK_PARAM_ENUM",
                "DATAPOLY_LOGIN_TOKEN", "DATAPOLY_USER_PERMISSION", "DATAPOLY_SCRIPT_FUNCTION", "DATAPOLY_SCRIPT_TEMPLATE"}) {
            assertTrue("table " + table, tableExists(table));
        }
    }

    /**
     * The shared script functions (V1_14_0) on both engines: a row goes in through the DAO with its nullable
     * columns, comes back by id and by name, is listed among the enabled only while enabled, is replaced whole
     * on update (a nullable column the request left out comes back null), and its update_time follows a real
     * change — the PostgreSQL trigger of V1_14_0 doing what MySQL's ON UPDATE does. The name is unique on both.
     */
    @Test
    public void scriptFunctionRowsRoundTripOnBothEngines() throws Exception {
        ScriptFunctionDao dao = store.dao(ScriptFunctionDao.class);
        ScriptFunctionEntity function = new ScriptFunctionEntity();
        function.setName("double_it");
        function.setDescription("doubles its argument");
        function.setReturnType("Integer");
        function.setParameters("[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true}]");
        function.setScript("return n * 2");
        function.setEnabled(true);
        function.setCreateBy("alice");
        function.setUpdateBy("alice");
        dao.insert(function);
        assertNotNull(function.getId());

        ScriptFunctionEntity byId = dao.getById(function.getId());
        assertEquals("double_it", byId.getName());
        assertEquals("return n * 2", byId.getScript());
        assertEquals(Boolean.TRUE, byId.getEnabled());
        assertEquals("alice", byId.getCreateBy());
        assertNotNull(byId.getCreateTime());
        assertNotNull(byId.getUpdateTime());
        assertEquals("by name too", "double_it", dao.getByName("double_it").getName());
        assertTrue(dao.existsByName("double_it"));
        assertFalse(dao.existsByName("triple_it"));
        assertEquals("listed among the enabled", 1, dao.listEnabled().size());

        // a second row with the same name: the unique key refuses it on both engines
        ScriptFunctionEntity clash = new ScriptFunctionEntity();
        clash.setName("double_it");
        clash.setParameters("[]");
        clash.setScript("return 1");
        clash.setEnabled(true);
        try {
            dao.insert(clash);
            org.junit.Assert.fail("the name is unique");
        } catch (org.springframework.dao.DataIntegrityViolationException expected) {
            // the translated failure of either engine
        }

        // whole-row replacement: the description left out comes back null
        Thread.sleep(1100); // second precision on both engines
        Timestamp inserted = byId.getUpdateTime();
        ScriptFunctionEntity replaced = new ScriptFunctionEntity();
        replaced.setId(function.getId());
        replaced.setName("double_it");
        replaced.setParameters("[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true}]");
        replaced.setScript("return n * 2 + 1");
        replaced.setEnabled(false);
        replaced.setUpdateBy("bob");
        dao.updateById(replaced);
        ScriptFunctionEntity after = dao.getById(function.getId());
        assertEquals("return n * 2 + 1", after.getScript());
        assertNull("a nullable column the replacement left out is cleared, not kept", after.getDescription());
        assertNull("create_by is not touched by an update that does not name it", after.getCreateBy());
        assertEquals("bob", after.getUpdateBy());
        assertEquals(Boolean.FALSE, after.getEnabled());
        assertEquals("a disabled function leaves the enabled list", 0, dao.listEnabled().size());
        assertEquals("but stays in the management list", 1, dao.listAll(null).size());
        assertTrue("a real change refreshes update_time", after.getUpdateTime().after(inserted));

        dao.deleteById(function.getId());
        assertNull(dao.getById(function.getId()));
        assertFalse(dao.existsByName("double_it"));
    }

    /**
     * The script templates (V1_16_0) on both engines: a row goes in through the DAO with its nullable columns, the
     * name is unique, a whole-row replacement clears what it leaves out, the update_time follows a real change.
     */
    @Test
    public void scriptTemplateRowsRoundTripOnBothEngines() throws Exception {
        ScriptTemplateDao dao = store.dao(ScriptTemplateDao.class);
        ScriptTemplateEntity template = new ScriptTemplateEntity();
        template.setName("paged-query");
        template.setDescription("a paged query");
        template.setEngine("SQL");
        template.setScript("select 1");
        template.setParams("[{\"name\":\"id\",\"type\":\"LONG\"}]");
        template.setPostScript("return result");
        template.setBuiltin(true);
        template.setEnabled(true);
        template.setCreateBy("system");
        template.setUpdateBy("system");
        dao.insert(template);
        assertNotNull(template.getId());
        ScriptTemplateEntity byId = dao.getById(template.getId());
        assertEquals("paged-query", byId.getName());
        assertEquals("SQL", byId.getEngine());
        assertEquals(Boolean.TRUE, byId.getBuiltin());
        assertEquals("return result", byId.getPostScript());
        assertNotNull(byId.getCreateTime());
        assertEquals("by name too", "paged-query", dao.getByName("paged-query").getName());
        assertEquals("listed among the enabled of its engine", 1, dao.listEnabled("sql").size());
        assertEquals("not of another engine", 0, dao.listEnabled("SCRIPT").size());
        assertEquals("the management list, by name and engine", 1, dao.listAll("paged", "SQL").size());

        ScriptTemplateEntity clash = new ScriptTemplateEntity();
        clash.setName("paged-query");
        clash.setEngine("SQL");
        clash.setScript("select 2");
        clash.setBuiltin(false);
        clash.setEnabled(true);
        try {
            dao.insert(clash);
            org.junit.Assert.fail("the name is unique");
        } catch (org.springframework.dao.DataIntegrityViolationException expected) {
            // the translated failure of either engine
        }

        Thread.sleep(1100); // second precision on both engines
        Timestamp inserted = byId.getUpdateTime();
        ScriptTemplateEntity replaced = new ScriptTemplateEntity();
        replaced.setId(template.getId());
        replaced.setName("paged-query");
        replaced.setEngine("SQL");
        replaced.setScript("select 3");
        replaced.setBuiltin(false);
        replaced.setEnabled(false);
        replaced.setUpdateBy("bob");
        dao.updateById(replaced);
        ScriptTemplateEntity after = dao.getById(template.getId());
        assertEquals("select 3", after.getScript());
        assertNull("the post script left out is cleared", after.getPostScript());
        assertNull("the params left out are cleared", after.getParams());
        assertEquals("bob", after.getUpdateBy());
        assertEquals(Boolean.FALSE, after.getEnabled());
        assertEquals("a disabled template leaves the enabled list", 0, dao.listEnabled(null).size());
        assertTrue("a real change refreshes update_time", after.getUpdateTime().after(inserted));
        dao.deleteById(template.getId());
        assertNull(dao.getById(template.getId()));
    }
    /**
     * The V1_0_0 seeds give the demo client its DefaultGroup grant by literal ids (1, 1), assuming the
     * sequences start at 1 — a baseline changeset that cannot be edited any more. On a fresh install the
     * grant must really bind the two seeded rows, and the sequences of the tables seeded with an explicit
     * id must have moved past it.
     */
    @Test
    public void seedRowsReferenceRowsThatReallyExist() {
        assertEquals(1, count("SELECT COUNT(*) FROM DATAPOLY_CLIENT_GROUP cg"
                + " JOIN DATAPOLY_APP_CLIENT c ON c.id = cg.client_id"
                + " JOIN DATAPOLY_API_GROUP g ON g.id = cg.group_id"
                + " WHERE c.app_key = 'test' AND g.name = 'DefaultGroup'"));
        assertEquals(1, count("SELECT COUNT(*) FROM DATAPOLY_SYSTEM_USER WHERE username = 'admin'"));
        assertEquals(1, count("SELECT COUNT(*) FROM DATAPOLY_FIREWALL_RULES"));
        assertEquals(1, count("SELECT COUNT(*) FROM DATAPOLY_UNIFY_ALARM"));
        assertEquals("apiDocOpen is seeded switched off", "false", jdbc.queryForObject(
                "SELECT param_value FROM DATAPOLY_SYSTEM_PARAM WHERE param_key = 'apiDocOpen'", String.class));

        ApiGroupEntity group = new ApiGroupEntity();
        group.setName("second");
        store.dao(ApiGroupDao.class).insert(group);
        assertTrue("the next group must not collide with the seeded DefaultGroup", group.getId() > 1);

        FirewallRulesDao firewallRulesDao = store.dao(FirewallRulesDao.class);
        firewallRulesDao.update(OnOffEnum.ON, WhiteBlackEnum.WHITE, "10.0.0.0/8");
        FirewallRulesEntity firewall = firewallRulesDao.getFirewallRules();
        assertEquals(OnOffEnum.ON, firewall.getStatus());
        assertEquals(WhiteBlackEnum.WHITE, firewall.getMode());
        firewallRulesDao.turnOff();
        assertEquals(OnOffEnum.OFF, firewallRulesDao.getFirewallRules().getStatus());
    }

    // ------------------------------------------------------------------ behavior shared by both engines

    /**
     * MySQL refreshes update_time through ON UPDATE CURRENT_TIMESTAMP, PostgreSQL since V1_11_0 through a
     * trigger. Both must agree: a change refreshes the column, a no-op UPDATE does not, an explicit
     * assignment wins.
     */
    @Test
    public void updateTimeAdvancesOnlyWhenTheRowReallyChanges() throws Exception {
        if (MetaStore.Dialect.POSTGRES == dialect()) {
            assertEquals("one trigger per table that has an update path",
                    15, count("SELECT COUNT(*) FROM information_schema.triggers"
                            + " WHERE trigger_name LIKE '%touch_update_time_trg'"));
        }

        ApiGroupDao groupDao = store.dao(ApiGroupDao.class);
        ApiGroupEntity group = new ApiGroupEntity();
        group.setName("reporting");
        groupDao.insert(group);
        Timestamp inserted = updateTimeOf(group.getId());
        assertNotNull(inserted);

        Thread.sleep(1100); // the column has second precision on both engines
        ApiGroupEntity sameValues = new ApiGroupEntity();
        sameValues.setId(group.getId());
        sameValues.setName("reporting");
        groupDao.updateById(sameValues);
        assertEquals("an UPDATE that changes nothing leaves update_time alone", inserted,
                updateTimeOf(group.getId()));

        ApiGroupEntity renamed = new ApiGroupEntity();
        renamed.setId(group.getId());
        renamed.setName("reporting-v2");
        groupDao.updateById(renamed);
        assertTrue("a real change refreshes it", updateTimeOf(group.getId()).after(inserted));

        // the client token write assigns the column itself, from the application clock
        store.dao(AppClientDao.class).updateTokenByAppKey("test", "rotated-token");
        Timestamp tokenWrite = jdbc.queryForObject(
                "SELECT update_time FROM DATAPOLY_APP_CLIENT WHERE app_key = 'test'", Timestamp.class);
        assertTrue(null != tokenWrite && tokenWrite.after(inserted));

        Timestamp explicit = Timestamp.valueOf("2001-01-01 00:00:00");
        jdbc.update("UPDATE DATAPOLY_APP_CLIENT SET access_token = 'explicit', update_time = ? WHERE app_key = 'test'",
                explicit);
        assertEquals("an explicit assignment wins over the automatic refresh", explicit, jdbc.queryForObject(
                "SELECT update_time FROM DATAPOLY_APP_CLIENT WHERE app_key = 'test'", Timestamp.class));
    }

    /**
     * The update of an interface / data-task definition is a full replacement: a nullable column the
     * request leaves null is cleared (description, sink_config — written on every update), while every
     * other column keeps the NOT_NULL strategy.
     */
    @Test
    public void updateClearsTheNullableColumnsTheRequestLeavesNull() {
        seedBusinessRows();
        ApiAssignmentDao assignmentDao = store.dao(ApiAssignmentDao.class);
        assertEquals("order book", assignmentDao.getById(seeded.assignmentId, false).getDescription());
        ApiAssignmentEntity scripted = new ApiAssignmentEntity();
        scripted.setId(seeded.assignmentId);
        scripted.setPostScript("return result");
        assignmentDao.update(scripted);
        assertEquals("the post script round-trips on this engine", "return result",
                assignmentDao.getById(seeded.assignmentId, false).getPostScript());

        ApiAssignmentEntity emptied = new ApiAssignmentEntity();
        emptied.setId(seeded.assignmentId);
        assignmentDao.update(emptied);

        ApiAssignmentEntity stored = assignmentDao.getById(seeded.assignmentId, false);
        assertNull("the description the request left null is cleared", stored.getDescription());
        assertNull("the post script the request left null is cleared", stored.getPostScript());
        assertNull(stored.getCacheKeyExpr());
        assertEquals("a NOT_NULL column is untouched by the update", "/orders", stored.getPath());

        DataTaskDefDao taskDao = store.dao(DataTaskDefDao.class);
        DataTaskDefEntity configured = taskDao.getById(seeded.defId);
        configured.setSinkConfig("bucket=exports");
        taskDao.update(configured);
        assertEquals("bucket=exports", taskDao.getById(seeded.defId).getSinkConfig());

        DataTaskDefEntity cleared = new DataTaskDefEntity();
        cleared.setId(seeded.defId);
        cleared.setSinkConfig(null);
        taskDao.update(cleared);
        assertNull("the sink configuration the request left null is cleared",
                taskDao.getById(seeded.defId).getSinkConfig());
    }

    /** The daily sweep in bounded batches: only the expired rows go, whatever the batch size. */
    @Test
    public void accessRecordSweepRemovesExpiredRowsInBoundedBatches() {
        seedBusinessRows();
        Timestamp expired = new Timestamp(System.currentTimeMillis() - 45 * DAY_MILLIS);
        // whole second: the MySQL column has no fractional seconds, and the comparison below must survive that
        Timestamp fresh = new Timestamp(System.currentTimeMillis() / 1000 * 1000);
        for (int i = 0; i < 23; i++) {
            insertAccessRecord("/orders", expired);
        }
        for (int i = 0; i < 4; i++) {
            insertAccessRecord("/orders", fresh);
        }
        assertEquals(27, count("SELECT COUNT(*) FROM DATAPOLY_ACCESS_RECORD"));

        AccessLogCleanService sweep = new AccessLogCleanService();
        DataTaskTestSupport.setField(sweep, "cleanJobLogDays", 30);
        DataTaskTestSupport.setField(sweep, "cleanBatchSize", 7);
        DataTaskTestSupport.setField(sweep, "accessRecordMapper", store.mapper(AccessRecordMapper.class));
        sweep.cleanSchedule();

        assertEquals("23 expired rows removed by statements of at most 7 rows", 4,
                count("SELECT COUNT(*) FROM DATAPOLY_ACCESS_RECORD"));
        assertEquals(4, count("SELECT COUNT(*) FROM DATAPOLY_ACCESS_RECORD WHERE create_time >= ?", fresh));
    }

    /** The claim / lease / terminal statements of the data-task job table: UPDATE … WHERE status = … guards. */
    @Test
    public void dataTaskJobLeaseStatementsHoldOnThisEngine() {
        seedBusinessRows();
        DataTaskJobDao jobDao = store.dao(DataTaskJobDao.class);
        DataTaskJobEntity first = DataTaskJobEntity.builder().defId(seeded.defId).defName("nightly export").build();
        DataTaskJobEntity second = DataTaskJobEntity.builder().defId(seeded.defId).defName("nightly export").build();
        jobDao.insert(first);
        jobDao.insert(second);
        Timestamp now = new Timestamp(System.currentTimeMillis());
        Timestamp lease = new Timestamp(now.getTime() + 60_000L);

        List<Long> claimed = jobDao.claimPending(10, "worker-1", now, lease);
        assertEquals(new HashSet<>(Arrays.asList(first.getId(), second.getId())), new HashSet<>(claimed));
        assertTrue("a second worker finds nothing left to claim",
                jobDao.claimPending(10, "worker-2", now, lease).isEmpty());

        assertTrue(jobDao.heartbeat(first.getId(), 500L, lease));
        assertEquals(Long.valueOf(500L), jobDao.getById(first.getId()).getTotalRows());
        assertTrue(jobDao.markCancelRequested(first.getId()));
        assertEquals(Boolean.TRUE, jobDao.getById(first.getId()).getCancelRequested());
        assertTrue(jobDao.finishCanceled(first.getId(), "cancelled by user", 500L, now));
        assertFalse("a terminal job no longer answers a heartbeat", jobDao.heartbeat(first.getId(), 600L, lease));
        assertNull("the lease column is cleared on the terminal write", jobDao.getById(first.getId()).getLeaseExpireAt());

        assertTrue(jobDao.renewLease(second.getId(), lease));
        assertEquals("nothing expired while the lease is alive", 0, jobDao.reapExpiredReturning("lease lost").size());
        // a second reaper finds nothing left to flip: one job is reaped, and so announced, exactly once
        assertEquals("a reaped job is not reaped twice", 0, jobDao.reapExpiredReturning("lease lost").size());
        // a minute ago: the MySQL column has second precision, "one second ago" can round into the current second
        jdbc.update("UPDATE DATAPOLY_DATA_TASK_JOB SET lease_expire_at = ? WHERE id = ?",
                new Timestamp(now.getTime() - 60_000L), second.getId());
        List<DataTaskJobEntity> announced = jobDao.reapExpiredReturning("lease lost");
        assertEquals("the reaper learns exactly which job it flipped", 1, announced.size());
        assertEquals(second.getId(), announced.get(0).getId());
        assertEquals(DataTaskStatus.FAILED, announced.get(0).getStatus());
        assertEquals("lease lost", announced.get(0).getErrorMessage());
        DataTaskJobEntity reaped = jobDao.getById(second.getId());
        assertEquals(DataTaskStatus.FAILED, reaped.getStatus());
        assertEquals("lease lost", reaped.getErrorMessage());
        assertFalse("the queue cancel no longer applies to a terminal job", jobDao.cancelIfPending(second.getId()));

        assertEquals(2L, jobDao.count(seeded.defId, null));
        assertEquals(0L, jobDao.count(seeded.defId, DataTaskStatus.PENDING));
        assertEquals(1, jobDao.search(seeded.defId, DataTaskStatus.CANCELED, 0, 10).size());
        assertEquals(first.getId(), jobDao.search(seeded.defId, DataTaskStatus.CANCELED, 0, 10).get(0).getId());
    }

    /**
     * Two publishers of one interface race for the next version number (the seed already made version 1):
     * the loser's INSERT hits the (biz_id, version) unique key while the winner's row is still
     * uncommitted, and the retry has to run in its own transaction — on PostgreSQL the first attempt
     * leaves the surrounding transaction aborted, so the REQUIRES_NEW of doCreateVersion is what makes
     * attempt two succeed.
     *
     * <p>The winner holds its row not for a fixed time but until the engine reports the loser waiting for
     * that lock ({@link #awaitLockWaiter()}): a sleep that is "long enough" loses the race under load,
     * and on a fast machine it is two seconds held for nothing.
     */
    @Test
    public void aConflictingVersionCreateRetriesInItsOwnTransaction() throws Exception {
        seedBusinessRows();
        VersionCommitDao versionCommitDao = store.dao(VersionCommitDao.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch rowLocked = new CountDownLatch(1);
            Future<?> otherPublisher = pool.submit(() -> {
                try (Connection connection = store.dataSource.getConnection()) {
                    connection.setAutoCommit(false);
                    try (PreparedStatement statement = connection.prepareStatement(
                            "INSERT INTO DATAPOLY_VERSION_COMMIT (biz_id, version, description, content)"
                                    + " VALUES (?, ?, ?, ?)")) {
                        statement.setLong(1, seeded.assignmentId);
                        statement.setInt(2, 2);
                        statement.setString(3, "other publisher");
                        statement.setString(4, "{}");
                        statement.executeUpdate();
                    }
                    rowLocked.countDown();
                    awaitLockWaiter();
                    connection.commit();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
            if (!rowLocked.await(10, TimeUnit.SECONDS) && otherPublisher.isDone()) {
                otherPublisher.get(); // the holder died before it could signal: surface why, not a bare timeout
            }
            assertTrue("the other publisher never locked its row", rowLocked.await(10, TimeUnit.SECONDS));

            Future<VersionCommitEntity> victim =
                    pool.submit(() -> versionCommitDao.createVersion(seeded.assignmentId, "mine", "{}"));
            VersionCommitEntity created = victim.get(60, TimeUnit.SECONDS);
            otherPublisher.get(10, TimeUnit.SECONDS);

            assertEquals("attempt one lost version 2; the retry in a new transaction took version 3",
                    Integer.valueOf(3), created.getVersion());
            assertEquals(Arrays.asList(1, 2, 3), jdbc.queryForList(
                    "SELECT version FROM DATAPOLY_VERSION_COMMIT WHERE biz_id = ? ORDER BY version",
                    Integer.class, seeded.assignmentId));
            assertEquals("mine", versionCommitDao.getLatestVersion(seeded.assignmentId).getDescription());
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Blocks until the engine itself reports a session waiting for a lock in this database — the victim
     * parked on the uncommitted unique key — and gives up after ten seconds, in which case the victim's
     * outcome says whether it raced at all. A lock view the engine refuses to answer is an error, not a
     * reason to guess a duration.
     */
    private void awaitLockWaiter() throws InterruptedException {
        String waitingSessions = MetaStore.Dialect.MYSQL == dialect()
                ? "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'"
                : "SELECT COUNT(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer waiters = jdbc.queryForObject(waitingSessions, Integer.class);
            if (null != waiters && waiters > 0) {
                return;
            }
            Thread.sleep(50L);
        }
    }

    /** PageUtils relies on PageHelper's interceptor and its dialect detection: both must be wired. */
    @Test
    public void listEndpointsPaginateThroughPageHelperOnThisEngine() {
        seedBusinessRows();
        store.dao(AppClientDao.class).insert(AppClientEntity.builder()
                .name("second app").appKey("second").appSecret("s3cret")
                .expireDuration(DurationTimeEnum.FOR_EVER).expireAt(-1L).tokenAlive(AliveTimeEnum.PERIOD).build());
        AppClientDao appClientDao = store.dao(AppClientDao.class);

        PageResult<AppClientEntity> page = PageUtils.getPage(() -> appClientDao.listAll("e"), 2, 2);

        assertEquals(3, page.getPagination().getTotal());
        assertEquals(2, page.getPagination().getPage());
        assertEquals(2, page.getPagination().getSize());
        assertEquals("the last page holds the remainder", 1, page.getData().size());
    }

    // ------------------------------------------------------------------ every hand-written statement

    /**
     * Drives every mapper method that carries a hand-written statement with sample arguments and reads
     * what the engine answers. An INSERT or UPDATE may legitimately be refused by a constraint for sample
     * data, and a single-row select may find several rows — but a statement the engine rejects for its
     * GRAMMAR (syntax, unknown column, unknown table) is exactly the defect that lived unnoticed while
     * only fakes ran, and fails here.
     */
    @Test
    public void everyHandWrittenStatementRunsOnThisEngine() throws Exception {
        seedBusinessRows();
        List<String> ran = new ArrayList<>();
        List<String> refusedByGrammar = new ArrayList<>();
        List<String> tolerated = new ArrayList<>();
        for (Class<?> mapper : store.mappers()) {
            Object proxy = store.mapper(mapper);
            for (Method method : mapper.getDeclaredMethods()) {
                if (!isSqlStatement(method)) {
                    continue;
                }
                String name = mapper.getSimpleName() + "#" + method.getName();
                try {
                    method.invoke(proxy, sampleArgs(method));
                    ran.add(name);
                } catch (InvocationTargetException e) {
                    Throwable cause = null == e.getCause() ? e : e.getCause();
                    if (cause instanceof BadSqlGrammarException) {
                        refusedByGrammar.add(name + " -> "
                                + ((NestedRuntimeException) cause).getMostSpecificCause().getMessage());
                    } else {
                        tolerated.add(name + " -> " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
                    }
                }
            }
        }
        // nothing is printed for a human to read: the tolerated list rides along when an assertion fails
        assertEquals("statements " + dialect() + " rejects for their grammar: " + refusedByGrammar
                + "; ran cleanly: " + ran.size() + "; refused for sample data: " + tolerated,
                Collections.emptyList(), refusedByGrammar);
        assertFalse("no hand-written statement found to drive; refused for sample data: " + tolerated, ran.isEmpty());
    }

    private static boolean isSqlStatement(Method method) {
        for (java.lang.annotation.Annotation annotation : method.getAnnotations()) {
            if (SQL_MARKS.contains(annotation.annotationType().getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    /** Plausible arguments by parameter name and type: enough to reach the engine with real column values. */
    private Object[] sampleArgs(Method method) throws Exception {
        Parameter[] parameters = method.getParameters();
        Object[] args = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            args[i] = sampleValue(parameters[i]);
        }
        return args;
    }

    private Object sampleValue(Parameter parameter) throws Exception {
        Param named = parameter.getAnnotation(Param.class);
        String name = null == named ? "" : named.value();
        Class<?> type = parameter.getType();
        if (List.class.isAssignableFrom(type)) {
            if (parameter.getParameterizedType() instanceof ParameterizedType
                    && ClientGroupEntity.class == ((ParameterizedType) parameter.getParameterizedType())
                    .getActualTypeArguments()[0]) {
                ClientGroupEntity grant = new ClientGroupEntity();
                grant.setClientId(seeded.clientId);
                grant.setGroupId(seeded.groupId + 1);
                return Collections.singletonList(grant);
            }
            return Arrays.asList(seeded.assignmentId, 2L);
        }
        if (Long.class == type || long.class == type) {
            return name.contains("bizId") || name.contains("apiId") ? seeded.assignmentId : 1L;
        }
        if (Integer.class == type || int.class == type) {
            return name.contains("Size") ? 2 : 30;
        }
        if (Boolean.class == type || boolean.class == type) {
            return Boolean.TRUE;
        }
        if (type.isEnum()) {
            return type.getEnumConstants()[0];
        }
        if (String.class == type) {
            if (name.contains("searchText")) {
                return "e";
            }
            return name.contains("date") ? LocalDate.now().toString() : "sample";
        }
        if (Map.class.isAssignableFrom(type)) {
            return new HashMap<>();
        }
        if (ApiOnlineEntity.class == type) {
            return ApiOnlineEntity.builder()
                    .name("orders").method(HttpMethodEnum.GET).path("/orders")
                    .apiId(seeded.assignmentId).groupId(seeded.groupId).moduleId(seeded.moduleId)
                    .datasourceId(seeded.dataSourceId).commitId(seeded.commitId).version(2)
                    .open(false).alarm(false).flowStatus(false).content("{}").build();
        }
        return type.getDeclaredConstructor().newInstance();
    }

    // ------------------------------------------------------------------ helpers

    private Seeded seedBusinessRows() {
        Seeded ids = new Seeded();
        DataSourceEntity dataSource = DataSourceEntity.builder()
                .name("warehouse").type(ProductTypeEnum.MYSQL).version("8.0")
                .driver("com.mysql.cj.jdbc.Driver").url("jdbc:mysql://127.0.0.1:1/none")
                .username("reader").password("secret").build();
        store.dao(DataSourceDao.class).insert(dataSource);
        ids.dataSourceId = dataSource.getId();

        ApiGroupEntity group = new ApiGroupEntity();
        group.setName("Orders");
        store.dao(ApiGroupDao.class).insert(group);
        ids.groupId = group.getId();

        ApiModuleEntity module = new ApiModuleEntity();
        module.setName("Sales");
        store.dao(ApiModuleDao.class).insert(module);
        ids.moduleId = module.getId();

        ApiAssignmentEntity assignment = ApiAssignmentEntity.builder()
                .groupId(group.getId()).moduleId(module.getId()).datasourceId(dataSource.getId())
                .name("orders").description("order book").path("/orders").build();
        store.dao(ApiAssignmentDao.class).insert(assignment);
        ids.assignmentId = assignment.getId();

        ids.commitId = store.dao(VersionCommitDao.class).createVersion(assignment.getId(), "first", "{}").getId();
        store.dao(ApiOnlineDao.class).upsert(ApiOnlineEntity.builder()
                .name("orders").method(HttpMethodEnum.GET).path("/orders")
                .apiId(assignment.getId()).groupId(group.getId()).moduleId(module.getId())
                .datasourceId(dataSource.getId()).commitId(ids.commitId).version(1)
                .open(false).alarm(false).flowStatus(false).content("{}").build());

        AppClientEntity client = AppClientEntity.builder()
                .name("sample app").appKey("sample").appSecret("s3cret")
                .expireDuration(DurationTimeEnum.FOR_EVER).expireAt(-1L).tokenAlive(AliveTimeEnum.PERIOD).build();
        store.dao(AppClientDao.class).insert(client);
        ids.clientId = client.getId();
        store.dao(AppClientDao.class).saveAuthGroup(client.getId(), Collections.singletonList(group.getId()));

        DataTaskDefEntity definition = DataTaskDefEntity.builder()
                .name("nightly export").datasourceId(dataSource.getId()).sinkType("LOG").build();
        store.dao(DataTaskDefDao.class).insert(definition);
        ids.defId = definition.getId();

        seeded = ids;
        return ids;
    }

    private void insertAccessRecord(String path, Timestamp createTime) {
        jdbc.update("INSERT INTO DATAPOLY_ACCESS_RECORD (path, status, duration, ip_addr, user_agent, client_key,"
                        + " api_id, parameters, exception, create_time, executor_addr, gateway_addr)"
                        + " VALUES (?, 200, 12, '10.0.0.9', 'junit', 'sample', ?, NULL, NULL, ?, 'executor', 'gateway')",
                path, seeded.assignmentId, createTime);
    }

    private int count(String sql, Object... args) {
        Integer found = jdbc.queryForObject(sql, Integer.class, args);
        return null == found ? 0 : found;
    }

    private Timestamp updateTimeOf(long groupId) {
        return jdbc.queryForObject("SELECT update_time FROM DATAPOLY_API_GROUP WHERE id = ?",
                Timestamp.class, groupId);
    }

    private boolean tableExists(String upperCaseName) {
        String name = MetaStore.Dialect.MYSQL == dialect()
                ? upperCaseName : upperCaseName.toLowerCase(Locale.ROOT);
        String schema = MetaStore.Dialect.MYSQL == dialect() ? "DATABASE()" : "current_schema()";
        return 1 == count("SELECT COUNT(*) FROM information_schema.tables WHERE table_name = ? AND table_schema = "
                + schema, name);
    }
}
