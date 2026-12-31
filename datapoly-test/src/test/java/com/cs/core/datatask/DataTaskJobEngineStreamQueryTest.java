// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.ColumnMetadata;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.template.SqlMeta;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Locks the JDBC-level contract of {@link DataTaskJobEngine#streamQuery} using
 * proxy doubles: the single statement runs inside an explicit transaction so
 * PostgreSQL-family drivers honor the fetch size instead of buffering the whole
 * result set, DML is committed before the connection goes back to the pool, and
 * auto-commit is restored only when the engine flipped it. It also pins how a
 * cooperative cancel reaches a statement the streaming thread is blocked on, and
 * what happens when the driver cannot honor it.
 */
public class DataTaskJobEngineStreamQueryTest {

    /** Shared state between the proxy doubles plus a sequential call log. */
    private static class Trace {
        // written by the streaming thread and by the lease keeper alike
        final List<String> calls = Collections.synchronizedList(new ArrayList<String>());
        final List<Integer> fetchSizes = new ArrayList<>();
        boolean autoCommit = true;
        boolean autoCommitAtExecute;
        boolean committed;
        boolean closed;
        boolean rowset;
        boolean executed;
        int updateCount;
        int remainingRows;
        Object cellValue;
        String productName = "PostgreSQL";
        /** The keeper asks the driver to stop the statement; these script how the driver answers. */
        SQLException cancelFailure;
        boolean cancelClosesConnection;
        volatile boolean connectionBroken;
        volatile int cancelCalls;
        /** When set, execute() waits here first: the statement is the one in flight. */
        volatile CountDownLatch executeGate;
        /** When set, prepareStatement() waits here first: no statement is in flight yet. */
        volatile CountDownLatch prepareGate;
    }

    private static class CaptureChannel implements DataTaskJobEngine.ResultChannel {
        List<String> columns;
        final List<Object[]> rows = new ArrayList<>();

        @Override
        public void start(List<String> columns, List<ColumnMetadata> metadata) {
            this.columns = new ArrayList<>(columns);
        }

        @Override
        public boolean batch(List<Object[]> batch) {
            rows.addAll(batch);
            return true;
        }
    }

    private static final class FakeJdbc {
        final Trace trace;
        final Connection connection;
        final HikariDataSource dataSource;

        FakeJdbc(Trace trace) {
            this.trace = trace;
            this.connection = connectionProxy(trace);
            this.dataSource = new HikariDataSource() {
                @Override
                public Connection getConnection() {
                    return connection;
                }
            };
        }
    }

    private static Connection connectionProxy(final Trace trace) {
        final Connection[] self = new Connection[1];
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                trace.calls.add("conn." + name);
                if ("getAutoCommit".equals(name)) {
                    return trace.autoCommit;
                }
                if ("setAutoCommit".equals(name)) {
                    trace.autoCommit = (Boolean) args[0];
                    return null;
                }
                if ("commit".equals(name)) {
                    trace.committed = true;
                    return null;
                }
                if ("close".equals(name)) {
                    trace.closed = true;
                    return null;
                }
                if ("prepareStatement".equals(name)) {
                    await(trace.prepareGate);
                    return statementProxy((String) args[0], trace);
                }
                if ("getMetaData".equals(name)) {
                    return databaseMetaDataProxy(trace);
                }
                return scalarDefault(method.getReturnType());
            }
        };
        self[0] = (Connection) Proxy.newProxyInstance(
                DataTaskJobEngineStreamQueryTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, handler);
        return self[0];
    }

    private static PreparedStatement statementProxy(final String sql, final Trace trace) {
        final ResultSet[] resultSet = new ResultSet[1];
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                trace.calls.add("stmt." + name);
                if ("setQueryTimeout".equals(name)) {
                    return null;
                }
                if ("setFetchSize".equals(name)) {
                    trace.fetchSizes.add((Integer) args[0]);
                    return null;
                }
                if ("setObject".equals(name)) {
                    return null;
                }
                if ("cancel".equals(name)) {
                    trace.cancelCalls++;
                    if (null != trace.cancelFailure) {
                        throw trace.cancelFailure;
                    }
                    // some drivers stop a statement by dropping the connection it runs on
                    trace.connectionBroken = trace.cancelClosesConnection;
                    return null;
                }
                if ("execute".equals(name)) {
                    await(trace.executeGate);
                    if (trace.connectionBroken) {
                        throw new SQLException("Connection is closed", "08003");
                    }
                    trace.executed = true;
                    trace.autoCommitAtExecute = trace.autoCommit;
                    return trace.rowset;
                }
                if ("getUpdateCount".equals(name)) {
                    return trace.updateCount;
                }
                if ("getResultSet".equals(name)) {
                    resultSet[0] = resultSetProxy(trace);
                    return resultSet[0];
                }
                if ("close".equals(name)) {
                    return null;
                }
                if ("toString".equals(name)) {
                    return "statement(" + sql + ")";
                }
                return scalarDefault(method.getReturnType());
            }
        };
        return (PreparedStatement) Proxy.newProxyInstance(
                DataTaskJobEngineStreamQueryTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, handler);
    }

    private static ResultSet resultSetProxy(final Trace trace) {
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                trace.calls.add("rs." + name);
                if (trace.connectionBroken) {
                    throw new SQLException("Connection is closed", "08003");
                }
                if ("next".equals(name)) {
                    return trace.remainingRows-- > 0;
                }
                if ("getObject".equals(name)) {
                    return trace.cellValue;
                }
                if ("getMetaData".equals(name)) {
                    return resultSetMetaDataProxy(trace);
                }
                if ("close".equals(name)) {
                    return null;
                }
                return scalarDefault(method.getReturnType());
            }
        };
        return (ResultSet) Proxy.newProxyInstance(
                DataTaskJobEngineStreamQueryTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class}, handler);
    }

    private static ResultSetMetaData resultSetMetaDataProxy(final Trace trace) {
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                trace.calls.add("meta." + name);
                if ("getColumnCount".equals(name)) {
                    return 1;
                }
                if ("getColumnLabel".equals(name)) {
                    return "c1";
                }
                if ("getColumnType".equals(name)) {
                    return Types.VARCHAR;
                }
                if ("getColumnClassName".equals(name)) {
                    return "java.lang.String";
                }
                return scalarDefault(method.getReturnType());
            }
        };
        return (ResultSetMetaData) Proxy.newProxyInstance(
                DataTaskJobEngineStreamQueryTest.class.getClassLoader(),
                new Class<?>[]{ResultSetMetaData.class}, handler);
    }

    private static DatabaseMetaData databaseMetaDataProxy(final Trace trace) {
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                trace.calls.add("dbmd." + name);
                if ("getDatabaseProductName".equals(name)) {
                    return trace.productName;
                }
                return scalarDefault(method.getReturnType());
            }
        };
        return (DatabaseMetaData) Proxy.newProxyInstance(
                DataTaskJobEngineStreamQueryTest.class.getClassLoader(),
                new Class<?>[]{DatabaseMetaData.class}, handler);
    }

    /** Blocks the calling (streaming) thread on a keeper-controlled gate, if the test set one. */
    private static void await(CountDownLatch gate) {
        if (null == gate) {
            return;
        }
        try {
            Assert.assertTrue("the lease keeper never opened the gate", gate.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while blocked in the driver", e);
        }
    }

    private static Object scalarDefault(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0);
        }
        return null;
    }

    private DataTaskJobEngine.StreamSpec spec(HikariDataSource dataSource, int fetchSize) {
        return DataTaskJobEngine.StreamSpec.builder()
                .dataSource(dataSource)
                .product(ProductTypeEnum.POSTGRESQL)
                .sqlMeta(new SqlMeta("SELECT c1 FROM t", Collections.<Object>emptyList()))
                .naming(NamingStrategyEnum.NONE)
                .cancelSupplier(new java.util.function.BooleanSupplier() {
                    @Override
                    public boolean getAsBoolean() {
                        return false;
                    }
                })
                .rowLimit(10L)
                .flushIntervalMs(5000L)
                .fetchSize(fetchSize)
                .timeoutSeconds(1800)
                .progress(null)
                .build();
    }

    @Test
    public void rowsetRunsInLocalTransactionWithBoundedFetchAndRestoresAutoCommit() throws Exception {
        Trace trace = new Trace();
        trace.rowset = true;
        trace.remainingRows = 1;
        trace.cellValue = "v1";
        FakeJdbc jdbc = new FakeJdbc(trace);
        CaptureChannel channel = new CaptureChannel();
        DataTaskJobEngine engine = new DataTaskJobEngine();

        DataTaskJobEngine.StreamResult result = engine.streamQuery(spec(jdbc.dataSource, 1000), channel);

        Assert.assertTrue(result.isRowset());
        Assert.assertEquals(1L, result.getRows());
        Assert.assertEquals(Collections.singletonList("c1"), channel.columns);
        Assert.assertEquals(1, channel.rows.size());
        Assert.assertArrayEquals(new Object[]{"v1"}, channel.rows.get(0));

        // auto-commit flipped off before the statement ran, so the PG-family driver
        // must treat fetch size as a statement cursor bound instead of buffering all
        Assert.assertFalse(trace.autoCommitAtExecute);
        Assert.assertTrue(trace.executed);
        Assert.assertEquals(Collections.singletonList(Integer.valueOf(1000)), trace.fetchSizes);
        // reads never commit, the engine restores auto-commit before closing, and
        // restore + close happen after the statement finished
        Assert.assertFalse(trace.committed);
        int switchedOff = indexOfRequired(trace.calls, "conn.setAutoCommit");
        int prepared = indexOfRequired(trace.calls, "conn.prepareStatement");
        int lastRestore = lastIndexOfRequired(trace.calls, "conn.setAutoCommit");
        int statementClosed = indexOfRequired(trace.calls, "stmt.close");
        int connectionClosed = indexOfRequired(trace.calls, "conn.close");
        Assert.assertEquals("off before the statement, and back on once after it: exactly two toggles",
                2, count(trace.calls, "conn.setAutoCommit"));
        Assert.assertTrue("auto-commit is switched off before the statement is prepared", switchedOff < prepared);
        Assert.assertTrue("and restored only after the statement finished", lastRestore > statementClosed);
        Assert.assertTrue("the restore happens before the connection goes back to the pool", lastRestore < connectionClosed);
        Assert.assertTrue(trace.closed);
    }

    @Test
    public void updateStatementCommitsBeforeRestoringAutoCommit() throws Exception {
        Trace trace = new Trace();
        trace.rowset = false;
        trace.updateCount = 7;
        FakeJdbc jdbc = new FakeJdbc(trace);
        CaptureChannel channel = new CaptureChannel();
        DataTaskJobEngine engine = new DataTaskJobEngine();

        DataTaskJobEngine.StreamResult result = engine.streamQuery(spec(jdbc.dataSource, 1000), channel);

        Assert.assertFalse(result.isRowset());
        Assert.assertEquals(7, result.getUpdateCount());
        Assert.assertTrue(channel.rows.isEmpty());
        // DML now runs outside autocommit: rows must be committed, and the commit
        // lands after execute but before restore + close
        Assert.assertTrue(trace.committed);
        int executed = indexOfRequired(trace.calls, "stmt.execute");
        int committed = indexOfRequired(trace.calls, "conn.commit");
        int lastRestore = lastIndexOfRequired(trace.calls, "conn.setAutoCommit");
        int connectionClosed = indexOfRequired(trace.calls, "conn.close");
        Assert.assertTrue("the commit lands after execute", committed > executed);
        Assert.assertTrue("but before the restore", committed < lastRestore);
        Assert.assertTrue("and the restore before the close", lastRestore < connectionClosed);
    }

    /** A row-pipeline spec whose lease task runs every {@code intervalMs}: cancel predicate, refresher and all. */
    private static DataTaskJobEngine.StreamSpec keptSpec(HikariDataSource dataSource,
                                                         java.util.function.BooleanSupplier cancelled,
                                                         Runnable refresher, long intervalMs) {
        return DataTaskJobEngine.StreamSpec.builder()
                .dataSource(dataSource)
                .product(ProductTypeEnum.POSTGRESQL)
                .sqlMeta(new SqlMeta("SELECT c1 FROM t", Collections.<Object>emptyList()))
                .naming(NamingStrategyEnum.NONE)
                .cancelSupplier(cancelled)
                .rowLimit(10L)
                .flushIntervalMs(5000L)
                .fetchSize(1000)
                .timeoutSeconds(1800)
                .progress(null)
                .leaseRefresher(refresher)
                .leaseIntervalMs(intervalMs)
                .build();
    }

    private static final java.util.function.BooleanSupplier CANCELLED = () -> true;

    /**
     * The streaming thread is blocked in execute() and the cancel flag is set. The lease task asks the
     * driver to stop the statement on every tick, the driver cannot — and that must cost nothing: the
     * lease keeps being renewed while the statement blocks, and the cancel is then honored exactly
     * where it was before, by the streaming thread at its next batch boundary.
     */
    @Test
    public void aDriverThatCannotCancelKeepsTheLeaseAliveAndFallsBackToTheBatchBoundary() throws Exception {
        Trace trace = new Trace();
        trace.rowset = true;
        trace.remainingRows = 1;
        trace.cellValue = "v1";
        trace.cancelFailure = new SQLException("cancel not supported by this driver");
        // execute() returns only after two keeper ticks went by: the lease was renewed twice meanwhile
        final CountDownLatch ticks = new CountDownLatch(2);
        FakeJdbc jdbc = new FakeJdbc(trace);
        trace.executeGate = ticks;
        DataTaskJobEngine engine = new DataTaskJobEngine();
        CaptureChannel channel = new CaptureChannel();

        try {
            engine.streamQuery(keptSpec(jdbc.dataSource, CANCELLED, ticks::countDown, 200L), channel);
            Assert.fail("expected the batch boundary to notice the cancel");
        } catch (DataTaskJobEngine.CancelledException expected) {
            // the behavior the job had before the keeper could cancel a statement
        }

        Assert.assertTrue("the statement ran to its own end first", trace.executed);
        Assert.assertEquals("one attempt per tick while the statement was in flight", 2, trace.cancelCalls);
        Assert.assertTrue("every attempt precedes the batch boundary that noticed the cancel",
                lastIndexOfRequired(trace.calls, "stmt.cancel") < indexOfRequired(trace.calls, "rs.next"));
        Assert.assertEquals("off before the statement, and back on once after it: exactly two toggles",
                2, count(trace.calls, "conn.setAutoCommit"));
        Assert.assertTrue("the statement is still closed", contains(trace.calls, "stmt.close"));
        Assert.assertTrue("and the connection still returned", trace.closed);
    }

    /**
     * A driver that stops a statement by closing its connection: the failure it causes is handed to
     * the caller as it is (the job records CANCELED, since its cancel flag is set) and every resource
     * is released on the way out, as after any other SQLException.
     */
    @Test
    public void aDriverThatDropsTheConnectionOnCancelSurfacesThatFailureWithEverythingReleased()
            throws Exception {
        Trace trace = new Trace();
        trace.rowset = true;
        trace.cancelClosesConnection = true;
        final CountDownLatch ticks = new CountDownLatch(1);
        FakeJdbc jdbc = new FakeJdbc(trace);
        trace.executeGate = ticks;
        DataTaskJobEngine engine = new DataTaskJobEngine();

        try {
            engine.streamQuery(keptSpec(jdbc.dataSource, CANCELLED, ticks::countDown, 200L), new CaptureChannel());
            Assert.fail("expected the broken connection to fail the statement");
        } catch (SQLException e) {
            Assert.assertEquals("Connection is closed", e.getMessage());
        }

        Assert.assertEquals(1, trace.cancelCalls);
        int cancelled = indexOfRequired(trace.calls, "stmt.cancel");
        int statementClosed = indexOfRequired(trace.calls, "stmt.close");
        int restored = lastIndexOfRequired(trace.calls, "conn.setAutoCommit");
        int connectionClosed = indexOfRequired(trace.calls, "conn.close");
        Assert.assertTrue("the statement is closed after the cancel landed", cancelled < statementClosed);
        Assert.assertTrue("auto-commit is restored after the statement", statementClosed < restored);
        Assert.assertTrue("and the connection returned last", restored < connectionClosed);
    }

    /**
     * A cancel that lands before the driver even holds the statement is a no-op for most drivers, so
     * the attempt is not spent on it: nothing is cancelled while no statement is in flight, and the
     * next tick tries again once there is one.
     */
    @Test
    public void cancelIsOnlyAttemptedOnceAStatementIsInFlightAndRetriedOnTheNextTick() throws Exception {
        Trace trace = new Trace();
        trace.rowset = false; // DML-shaped: no batch boundary at all, the keeper is the only chance
        trace.updateCount = 1;
        // tick 1 opens prepareStatement (no statement in flight yet), tick 2 lets execute() return
        final CountDownLatch ticks = new CountDownLatch(2);
        FakeJdbc jdbc = new FakeJdbc(trace);
        trace.prepareGate = new CountDownLatch(1);
        trace.executeGate = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicInteger tick = new java.util.concurrent.atomic.AtomicInteger();
        Runnable refresher = () -> {
            if (1 == tick.incrementAndGet()) {
                trace.prepareGate.countDown();
            } else {
                trace.executeGate.countDown();
            }
            ticks.countDown();
        };
        DataTaskJobEngine engine = new DataTaskJobEngine();

        DataTaskJobEngine.StreamResult result = engine.streamQuery(
                keptSpec(jdbc.dataSource, CANCELLED, refresher, 200L), new CaptureChannel());

        Assert.assertEquals(1, result.getUpdateCount());
        Assert.assertEquals("exactly one attempt: the first tick had no statement to cancel", 1, trace.cancelCalls);
        Assert.assertTrue("and it came once the statement was in flight",
                indexOfRequired(trace.calls, "conn.prepareStatement") < indexOfRequired(trace.calls, "stmt.cancel"));
        Assert.assertTrue(ticks.getCount() == 0L);
    }

    @Test
    public void autocommitAlreadyDisabledIsLeftAlone() throws Exception {
        Trace trace = new Trace();
        trace.autoCommit = false;
        trace.rowset = false;
        trace.updateCount = 3;
        FakeJdbc jdbc = new FakeJdbc(trace);
        DataTaskJobEngine engine = new DataTaskJobEngine();

        DataTaskJobEngine.StreamResult result = engine.streamQuery(spec(jdbc.dataSource, 1000), new CaptureChannel());

        Assert.assertEquals(3, result.getUpdateCount());
        // the pool owns the autocommit state here: the engine must neither flip nor
        // restore it, only commit its own single-statement transaction
        Assert.assertFalse(contains(trace.calls, "conn.setAutoCommit"));
        Assert.assertTrue(trace.committed);
        Assert.assertTrue(trace.closed);
    }

    private static boolean contains(List<String> calls, String name) {
        return calls.contains(name);
    }

    private static int count(List<String> calls, String name) {
        return Collections.frequency(calls, name);
    }

    /**
     * Index of a call the test compares against. A missing call is -1, and {@code someIndex > -1} /
     * {@code -1 < someIndex} are silently true, so an order assertion built on it passes without the call
     * ever having happened.
     */
    private static int indexOfRequired(List<String> calls, String name) {
        int index = calls.indexOf(name);
        Assert.assertTrue("the call " + name + " never happened; trace: " + calls, index >= 0);
        return index;
    }

    private static int lastIndexOfRequired(List<String> calls, String name) {
        int index = calls.lastIndexOf(name);
        Assert.assertTrue("the call " + name + " never happened; trace: " + calls, index >= 0);
        return index;
    }
}