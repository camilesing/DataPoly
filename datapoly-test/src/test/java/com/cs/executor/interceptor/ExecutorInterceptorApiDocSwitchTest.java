// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.interceptor;

import cn.hutool.json.JSONUtil;
import com.cs.common.consts.Constants;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.persistence.dao.SystemParamDao;
import com.cs.persistence.entity.SystemParamEntity;
import com.cs.testing.ServletTestSupport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * The apidoc switch ({@code apiDocOpen}) over time. {@link ExecutorInterceptor#preHandle} reads it
 * from the metadata DB and keeps it for a few seconds, so that a closed switch does not cost one
 * unauthenticated query per blocked probe. The cached value has to be let go of inside that window:
 * closing the switch has to stop serving the docs, and opening it has to start again.
 *
 * <p>The interceptor offers no clock seam — it calls {@link System#currentTimeMillis()} itself and
 * keeps the moment of its last read in a private field. The tests age a cached entry by moving that
 * timestamp into the past (the reflection ExceptionControllerTest uses for its private switch); no
 * test here sleeps.
 */
public class ExecutorInterceptorApiDocSwitchTest {

    private static final String APIDOC_URI = Constants.API_DOC_PATH_PREFIX + "/swagger.json";

    // ------------------------------------------------------------------ fakes

    /** The parameter table: counts reads of apiDocOpen and answers from a mutable stored row. */
    private static final class SwitchTable extends SystemParamDao {
        final AtomicInteger reads = new AtomicInteger();
        /** The value the row holds: null = there is no row, "BROKEN" = the read itself fails. */
        volatile String stored;
        volatile ParamTypeEnum type = ParamTypeEnum.BOOLEAN;

        SwitchTable(String stored) {
            this.stored = stored;
        }

        @Override
        public SystemParamEntity getByParamKey(String paramKey) {
            assertEquals("only the apidoc switch is read through this table",
                    Constants.SYS_PARAM_KEY_API_DOC_OPEN, paramKey);
            reads.incrementAndGet();
            if ("BROKEN".equals(stored)) {
                throw new IllegalStateException("simulated dao failure");
            }
            return null == stored ? null : SystemParamEntity.builder()
                    .paramKey(paramKey)
                    .paramType(type)
                    .paramValue(stored)
                    .build();
        }
    }

    /** What the interceptor answered: whether it let the request through, the status it set, the body. */
    private static final class Answer {
        final MockHttpServletResponse response = ServletTestSupport.response();
        boolean allowed;
    }

    private static HttpServletRequest request(String uri) {
        return ServletTestSupport.request("GET", uri);
    }

    /** Sends one probe for the apidoc document; hands back what was answered. */
    private static Answer probe(ExecutorInterceptor interceptor) throws Exception {
        Answer answer = new Answer();
        answer.allowed = interceptor.preHandle(request(APIDOC_URI), answer.response, new Object());
        return answer;
    }

    private static void assertRefused(Answer answer) {
        assertFalse("the request must not reach the apidoc handlers", answer.allowed);
        assertEquals("a closed switch answers 403", HttpServletResponse.SC_FORBIDDEN, answer.response.getStatus());
        assertEquals("in the common envelope, with the forbidden code",
                403, JSONUtil.parseObj(ServletTestSupport.body(answer.response)).getInt("code").intValue());
        assertTrue(ServletTestSupport.body(answer.response),
                ServletTestSupport.body(answer.response).contains("apidoc disabled"));
    }

    private static void assertServed(Answer answer) {
        assertTrue("an open switch lets the request through", answer.allowed);
        assertEquals("nothing is written when the switch is open: the status stays the container's 200",
                200, answer.response.getStatus());
        assertTrue("no body either", ServletTestSupport.body(answer.response).isEmpty());
    }

    /** Ages the cached value past its window: the interceptor's own record of the read is moved back. */
    private static void expireCacheWindow(ExecutorInterceptor interceptor) throws Exception {
        Field cachedAt = ExecutorInterceptor.class.getDeclaredField("cachedApiDocOpenAt");
        cachedAt.setAccessible(true);
        cachedAt.setLong(interceptor, System.currentTimeMillis() - 60_000L);
    }

    // ------------------------------------------------------------------ what reads as open, what as closed

    /** The parameter row has to say true explicitly; anything else — no row included — is closed. */
    @Test
    public void onlyAnExplicitBooleanTrueOnABooleanRowOpensTheSwitch() throws Exception {
        for (String stored : new String[]{null, "false", "1", "yes", "on", ""}) {
            SwitchTable table = new SwitchTable(stored);
            ExecutorInterceptor interceptor = new ExecutorInterceptor(table);

            assertRefused(probe(interceptor));
            assertEquals("stored value " + stored + ": one query", 1, table.reads.get());
        }
        for (String stored : new String[]{"true", "TRUE", "True"}) { // Boolean.parseBoolean ignores case
            assertServed(probe(new ExecutorInterceptor(new SwitchTable(stored))));
        }
        // the row exists and says true, but is typed as something else
        SwitchTable mistyped = new SwitchTable("true");
        mistyped.type = ParamTypeEnum.STRING;
        assertRefused(probe(new ExecutorInterceptor(mistyped)));
    }

    /** Data calls are not affected: the switch is not even read for them. */
    @Test
    public void aDataCallNeverReadsTheSwitch() throws Exception {
        SwitchTable table = new SwitchTable("false");
        ExecutorInterceptor interceptor = new ExecutorInterceptor(table);

        assertTrue(interceptor.preHandle(request("/api/anything"), new Answer().response, new Object()));
        assertEquals(0, table.reads.get());
    }

    // ------------------------------------------------------------------ the window

    /** The first probe pays the query; the probes right behind it are answered from the cache. */
    @Test
    public void firstProbeReadsTheParameterAndTheWindowServesTheNextOnes() throws Exception {
        SwitchTable table = new SwitchTable("false");
        ExecutorInterceptor interceptor = new ExecutorInterceptor(table);

        assertRefused(probe(interceptor));
        assertEquals("the first lookup queries the parameter", 1, table.reads.get());

        for (int i = 0; i < 4; i++) {
            assertRefused(probe(interceptor));
        }
        assertEquals("inside the window the parameter is not queried again", 1, table.reads.get());
    }

    /**
     * The window is a delay, not a verdict: once it is over the parameter is read again, and the
     * value found there is the one that counts. An opened switch cannot stay closed because of a
     * value read earlier.
     */
    @Test
    public void afterTheWindowTheParameterIsReadAgainAndTheChangedValueIsFollowed() throws Exception {
        SwitchTable table = new SwitchTable("false");
        ExecutorInterceptor interceptor = new ExecutorInterceptor(table);
        assertRefused(probe(interceptor));

        table.stored = "true"; // the administrator opens the switch
        assertRefused(probe(interceptor));
        assertEquals("inside the window the change is not visible yet: the cost of the cache",
                1, table.reads.get());

        expireCacheWindow(interceptor);
        assertServed(probe(interceptor));
        assertEquals("past the window the parameter is queried again", 2, table.reads.get());

        // that read opens a fresh window
        assertServed(probe(interceptor));
        assertEquals(2, table.reads.get());
    }

    /** The same in the worrying direction: closing the switch stops serving the docs one window later. */
    @Test
    public void closingTheSwitchTakesEffectOnceTheWindowIsOver() throws Exception {
        SwitchTable table = new SwitchTable("true");
        ExecutorInterceptor interceptor = new ExecutorInterceptor(table);
        assertServed(probe(interceptor));

        table.stored = "false";
        assertServed(probe(interceptor));
        assertEquals(1, table.reads.get());

        expireCacheWindow(interceptor);
        assertRefused(probe(interceptor));
        assertEquals(2, table.reads.get());
    }

    /**
     * A parameter that cannot be read — the query fails, or there is no row — keeps the switch
     * closed (fail-closed), and that answer is cached like any other: the blocked probes behind it
     * cost no query. It is not cached for good: past the window the parameter is read again, and a
     * recovered one opens the switch.
     */
    @Test
    public void aFailingReadKeepsTheSwitchClosedAndIsRetriedAfterTheWindow() throws Exception {
        SwitchTable table = new SwitchTable("BROKEN");
        ExecutorInterceptor interceptor = new ExecutorInterceptor(table);

        assertRefused(probe(interceptor));
        assertRefused(probe(interceptor));
        assertEquals("the failure is cached like a value: one query", 1, table.reads.get());

        expireCacheWindow(interceptor);
        assertRefused(probe(interceptor));
        assertEquals("past the window the read is attempted again", 2, table.reads.get());

        table.stored = "true";
        expireCacheWindow(interceptor);
        assertServed(probe(interceptor));
        assertEquals(3, table.reads.get());
    }
}
