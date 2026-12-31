// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.flowcontrol;

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import com.alibaba.csp.sentinel.node.IntervalProperty;
import com.cs.common.enums.HttpMethodEnum;
import com.cs.common.service.FlowControlLease;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.testing.ServletTestSupport;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static com.cs.testing.ReflectionTestSupport.setField;

/**
 * Sentinel flow-control rule loading and the request gate: QPS/thread grade mapping, skipping
 * non-configured rows, full-list reload clearing removed rules, lease close semantics, and the
 * 429 response written when a rule blocks. Sentinel state is JVM-global: every test starts and
 * ends with no rules, and the statistic window it widens is put back.
 */
public class SentinelFlowControlManagerTest {

    private SentinelFlowControlManager manager;
    private FakeApiOnlineDao apiOnlineDao;
    /** What the manager answered: status, headers and body are read back from it. */
    private MockHttpServletResponse response;

    @Before
    public void setUp() throws Exception {
        manager = new SentinelFlowControlManager();
        apiOnlineDao = new FakeApiOnlineDao();
        response = ServletTestSupport.response();
        setField(manager, "apiOnlineDao", apiOnlineDao);
        FlowRuleManager.loadRules(new ArrayList<>());
    }

    @After
    public void tearDown() {
        // Sentinel state is JVM-global; do not leak rules into other tests
        FlowRuleManager.loadRules(new ArrayList<>());
    }

    @Test
    public void loadFlowRulesMapsQpsAndThreadGrades() {
        apiOnlineDao.rows.add(assignment(HttpMethodEnum.GET, "orders", RuleConstant.FLOW_GRADE_QPS, 50));
        apiOnlineDao.rows.add(assignment(HttpMethodEnum.POST, "orders", RuleConstant.FLOW_GRADE_THREAD, 8));
        // flowCount <= 0 means "not configured" — must not produce a rule
        apiOnlineDao.rows.add(assignment(HttpMethodEnum.DELETE, "orders", RuleConstant.FLOW_GRADE_QPS, 0));

        manager.loadFlowRules();

        List<FlowRule> rules = new ArrayList<>(FlowRuleManager.getRules());
        assertEquals(2, rules.size());
        FlowRule qps = ruleForResource(rules, "/api/orders[GET]");
        FlowRule thread = ruleForResource(rules, "/api/orders[POST]");
        assertNotNull(qps);
        assertNotNull(thread);
        assertEquals(RuleConstant.FLOW_GRADE_QPS, qps.getGrade());
        assertEquals(50.0, qps.getCount(), 0.0);
        assertEquals(RuleConstant.FLOW_GRADE_THREAD, thread.getGrade());
        assertEquals(8.0, thread.getCount(), 0.0);
    }

    @Test
    public void loadFlowRulesSurvivesRowsWithoutAGradeOrACount() {
        // Regression: a null flowGrade / flowCount unboxed to an NPE that aborted the whole reload, so
        // one such row froze every interface's rules at their previous state
        apiOnlineDao.rows.add(row(HttpMethodEnum.GET, "first", RuleConstant.FLOW_GRADE_QPS, 5));
        apiOnlineDao.rows.add(row(HttpMethodEnum.PUT, "no-grade", null, 7));
        apiOnlineDao.rows.add(row(HttpMethodEnum.POST, "no-count", RuleConstant.FLOW_GRADE_QPS, null));
        apiOnlineDao.rows.add(row(HttpMethodEnum.DELETE, "last", RuleConstant.FLOW_GRADE_THREAD, 3));

        manager.loadFlowRules();

        List<FlowRule> rules = new ArrayList<>(FlowRuleManager.getRules());
        // the rows after the incomplete ones are still loaded
        assertNotNull(ruleForResource(rules, "/api/first[GET]"));
        assertNotNull(ruleForResource(rules, "/api/last[DELETE]"));
        // a missing grade means the default (QPS); a missing threshold means "not configured"
        FlowRule defaulted = ruleForResource(rules, "/api/no-grade[PUT]");
        assertNotNull(defaulted);
        assertEquals(RuleConstant.FLOW_GRADE_QPS, defaulted.getGrade());
        assertNull(ruleForResource(rules, "/api/no-count[POST]"));
    }

    private ApiAssignmentEntity row(HttpMethodEnum method, String path, Integer grade, Integer count) {
        ApiAssignmentEntity entity = new ApiAssignmentEntity();
        entity.setMethod(method);
        entity.setPath(path);
        entity.setFlowGrade(grade);
        entity.setFlowCount(count);
        return entity;
    }

    @Test
    public void loadFlowRulesReloadClearsDeletedRules() {
        apiOnlineDao.rows.add(assignment(HttpMethodEnum.GET, "orders", RuleConstant.FLOW_GRADE_QPS, 50));
        manager.loadFlowRules();
        assertEquals(1, FlowRuleManager.getRules().size());

        // the API went offline / flow control disabled — an empty reload must drop the rule
        apiOnlineDao.rows.clear();
        manager.loadFlowRules();
        assertEquals(0, FlowRuleManager.getRules().size());
    }

    @Test
    public void loadFlowRulesSwallowsDaoFailureAndKeepsTheLoadedRules() {
        apiOnlineDao.rows.add(assignment(HttpMethodEnum.GET, "orders", RuleConstant.FLOW_GRADE_QPS, 50));
        manager.loadFlowRules();
        List<FlowRule> loaded = new ArrayList<>(FlowRuleManager.getRules());
        assertEquals(1, loaded.size());

        // the database is down: the failed refresh must leave the previous rules in force —
        // clearing them would switch flow control off for every interface without a trace
        apiOnlineDao.failure = new IllegalStateException("db down");
        manager.loadFlowRules();

        assertEquals(2, apiOnlineDao.listCalls.get());
        assertEquals("a failed reload must not touch the rules in force", loaded, FlowRuleManager.getRules());
        assertSame("the very rule object stays registered", loaded.get(0), FlowRuleManager.getRules().get(0));
    }

    @Test
    public void loadFlowRulesLogsDebugCountWhenEnabled() {
        // the debug log statement only runs when the logger level allows it — and it is read here, not
        // just the rule count (which the mapping case already asserts)
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SentinelFlowControlManager.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logged =
                new ch.qos.logback.core.read.ListAppender<>();
        logger.addAppender(logged);
        logged.start();
        ch.qos.logback.classic.Level original = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        try {
            apiOnlineDao.rows.add(assignment(HttpMethodEnum.GET, "logged", RuleConstant.FLOW_GRADE_QPS, 5));
            manager.loadFlowRules();
            assertEquals(1, FlowRuleManager.getRules().size());
            assertEquals(1, logged.list.size());
            assertEquals(ch.qos.logback.classic.Level.DEBUG, logged.list.get(0).getLevel());
            assertTrue(logged.list.get(0).getFormattedMessage(), logged.list.get(0).getFormattedMessage().endsWith("count: 1"));
        } finally {
            logger.setLevel(original);
            logger.detachAppender(logged);
        }
    }

    @Test
    public void checkFlowControlPassesUnderLimit() throws Exception {
        apiOnlineDao.rows.add(assignment(HttpMethodEnum.GET, "orders", RuleConstant.FLOW_GRADE_QPS, 100));
        manager.loadFlowRules();

        FlowControlLease lease = manager.checkFlowControl("/api/orders[GET]", response);
        assertNotNull("limit 100 must admit the request", lease);
        lease.close();
        FlowControlLease second = manager.checkFlowControl("/api/orders[GET]", response);
        assertNotNull(second);
        second.close();
        assertEquals("an admitted request is answered with no error status", 200, response.getStatus());
        assertTrue(ServletTestSupport.body(response).isEmpty());
    }

    /**
     * What the lease is for: a thread-grade rule counts the entries still open. Closing the lease frees
     * the slot for the next call; a lease left open holds it, and the next call is refused. A QPS rule
     * cannot show this (its count only grows within the second), which is why the older case passed
     * whether or not close() did anything.
     */
    @Test
    public void leaseCloseReleasesTheThreadSlot() throws Exception {
        apiOnlineDao.rows.add(assignment(HttpMethodEnum.GET, "lease", RuleConstant.FLOW_GRADE_THREAD, 1));
        manager.loadFlowRules();

        FlowControlLease first = manager.checkFlowControl("/api/lease[GET]", response);
        assertNotNull("the one thread allowed is admitted", first);
        first.close();
        FlowControlLease second = manager.checkFlowControl("/api/lease[GET]", response);
        assertNotNull("the closed lease freed the slot", second);
        // left open on purpose: the slot stays taken
        assertNull("an open lease holds the slot", manager.checkFlowControl("/api/lease[GET]", response));
        assertEquals("the refused call is answered with 429", 429, response.getStatus());
        second.close();
    }

    /**
     * QPS is a rolling-window rate, so with the library default of a one second window "the second
     * request inside the window blocks" held only as long as both calls landed in it: a GC pause
     * or a slow machine let the first one age out and the second one through. The statistic window
     * is made a minute wide for this test, which turns the rule into a quota of 60 requests that
     * only ages after half a minute — and the quota is what the test drives.
     */
    @Test
    public void checkFlowControlBlockedWrites429AndReturnsNull() throws Exception {
        int previousInterval = IntervalProperty.INTERVAL;
        IntervalProperty.updateInterval(60_000);
        try {
            // QPS 1 on a resource unique to this test (sentinel statistics are JVM-global):
            // over the minute-long window that is 60 requests, then the next one is over it
            apiOnlineDao.rows.add(assignment(HttpMethodEnum.GET, "blocked", RuleConstant.FLOW_GRADE_QPS, 1));
            manager.loadFlowRules();

            for (int admittedSoFar = 1; admittedSoFar <= 60; admittedSoFar++) {
                FlowControlLease withinQuota = manager.checkFlowControl("/api/blocked[GET]", response);
                assertNotNull("request " + admittedSoFar + " is still within the quota", withinQuota);
                withinQuota.close();
            }
            assertEquals("nothing was blocked so far", 200, response.getStatus());

            FlowControlLease lease = manager.checkFlowControl("/api/blocked[GET]", response);
            assertNull("the request over the quota must be blocked", lease);
            assertEquals(429, response.getStatus());
            assertTrue("application/json", String.valueOf(response.getContentType()).startsWith("application/json"));
            assertEquals("UTF-8", response.getCharacterEncoding());
            assertTrue("body must be a 429 ResultEntity carrying the resource name, was: " + ServletTestSupport.body(response),
                    ServletTestSupport.body(response).contains("\"code\":429")
                            && ServletTestSupport.body(response).contains("/api/blocked[GET]"));
        } finally {
            // JVM-global again: the next test (and any other user of Sentinel) gets its one second back
            IntervalProperty.updateInterval(previousInterval);
        }
    }

    @Test
    public void checkFlowControlWithoutRulesAlwaysPasses() throws Exception {
        manager.loadFlowRules();
        FlowControlLease lease = manager.checkFlowControl("/api/unconfigured[GET]", response);
        assertNotNull(lease);
        lease.close();
    }

    private FlowRule ruleForResource(List<FlowRule> rules, String resource) {
        for (FlowRule rule : rules) {
            if (resource.equals(rule.getResource())) {
                return rule;
            }
        }
        return null;
    }

    private ApiAssignmentEntity assignment(HttpMethodEnum method, String path, int grade, int count) {
        ApiAssignmentEntity entity = new ApiAssignmentEntity();
        entity.setMethod(method);
        entity.setPath(path);
        entity.setFlowGrade(grade);
        entity.setFlowCount(count);
        return entity;
    }

    private static class FakeApiOnlineDao extends ApiOnlineDao {
        final List<ApiAssignmentEntity> rows = new ArrayList<>();
        final AtomicInteger listCalls = new AtomicInteger();
        RuntimeException failure;

        @Override
        public List<ApiAssignmentEntity> listFlowControlAll() {
            listCalls.incrementAndGet();
            if (null != failure) {
                throw failure;
            }
            return rows;
        }
    }
}
