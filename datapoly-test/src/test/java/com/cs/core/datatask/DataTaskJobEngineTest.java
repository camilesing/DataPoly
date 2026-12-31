// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.CellDecorator;
import com.cs.common.datatask.ColumnMetadata;
import com.cs.common.dto.ItemParam;
import com.cs.common.datatask.DataTaskSink;
import com.cs.common.datatask.DataTaskStatementRequest;
import com.cs.common.datatask.DataTaskStatementSink;
import com.cs.common.datatask.SinkOutcome;
import com.cs.common.datatask.SinkRequest;
import com.cs.common.datatask.SinkSession;
import com.cs.common.enums.DataTaskStatus;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.util.DataSourceUtils;
import com.cs.core.util.DriverJarTestSupport;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.entity.DataTaskDefEntity;
import com.cs.persistence.entity.DataTaskJobEntity;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import static com.cs.testing.ReflectionTestSupport.setField;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class DataTaskJobEngineTest {

    /** Thread the engine names its lease keeper; counted around the class so that no keeper outlives it. */
    private static final String LEASE_KEEPER_THREAD_NAME = "data-task-lease-keeper";
    /** Lease window injected into every engine of this class: keeper interval and lease deadline derive from it. */
    private static final int LEASE_SECONDS = 3;
    /** Refreshes a blocking delegated statement waits for before it returns. */
    private static final int EXPECTED_LEASE_REFRESHES = 2;

    private static int keeperThreadsBeforeClass;
    private static Set<java.nio.file.Path> h2DriverDirsBeforeClass;
    /** Driver paths whose loaders were registered before this class ran: none this class adds may survive it. */
    private static Set<String> driverPathsBeforeClass;

    // ------------------------------------------------------------------ fakes

    private static class StubSession implements SinkSession {
        final List<List<Object>> rows = new ArrayList<>();
        boolean completed;
        Throwable abortedWith;

        @Override
        public boolean writeRows(Iterable<List<Object>> batch) {
            for (List<Object> row : batch) {
                rows.add(row);
            }
            return true;
        }

        @Override
        public SinkOutcome complete() {
            completed = true;
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("provider", "stub");
            return SinkOutcome.builder().artifactUri("stub://artifact").info(info).build();
        }

        @Override
        public void close() {
        }

        @Override
        public void abort(Throwable cause) {
            abortedWith = cause;
        }
    }

    private static class StubSink implements DataTaskSink {
        final List<SinkRequest> requests = new ArrayList<>();
        final List<StubSession> sessions = new ArrayList<>();

        @Override
        public String type() {
            return "stub";
        }

        @Override
        public SinkSession openSession(SinkRequest request) {
            requests.add(request);
            StubSession session = new StubSession();
            sessions.add(session);
            return session;
        }
    }

    /** Same registration type as {@link StubSink}: one sink, two delivery modes. */
    private static class StubStatementSink extends StubSink implements DataTaskStatementSink {
        final List<DataTaskStatementRequest> consulted = new ArrayList<>();
        final List<DataTaskStatementRequest> executed = new ArrayList<>();
        boolean handles = true;
        boolean inlineParameters;
        boolean declineInlined;
        boolean throwOnExecute;
        boolean cancelledAtSubmission;
        boolean nullOutcome;
        boolean outcomeWithoutInfo;
        Runnable duringExecution;

        @Override
        public boolean handlesStatement(DataTaskStatementRequest request) {
            consulted.add(request);
            if (!handles || !request.isQuery()) {
                // mirrors the real contract: only queries can be wrapped by a server-side export
                return false;
            }
            // a sink that only accepts a statement it can run as-is declines the rewritten one
            return !(declineInlined && request.getSqlParameters().isEmpty());
        }

        @Override
        public boolean requiresInlinedParameters() {
            return inlineParameters;
        }

        @Override
        public SinkOutcome executeStatement(DataTaskStatementRequest request) throws Exception {
            executed.add(request);
            cancelledAtSubmission = request.getCancelled().getAsBoolean();
            if (cancelledAtSubmission) {
                // mirrors a well-behaved server-side sink: never submit once the job asks out
                throw new IllegalStateException("cancelled before submission");
            }
            if (null != duringExecution) {
                duringExecution.run();
            }
            if (throwOnExecute) {
                throw new IllegalStateException("unload rejected by MaxCompute");
            }
            if (nullOutcome) {
                return null;
            }
            if (outcomeWithoutInfo) {
                return SinkOutcome.builder().artifactUri(ARTIFACT_LOCATION).build();
            }
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("location", ARTIFACT_LOCATION);
            return SinkOutcome.builder().artifactUri(ARTIFACT_LOCATION).info(info).build();
        }
    }

    private static class RecordingJobDao extends com.cs.persistence.dao.DataTaskJobDao {
        DataTaskJobEntity current;
        Long successRows;
        String successUri;
        String successInfoJson;
        String failureMessage;
        /** written by the lease-keeper thread and read by the test thread */
        volatile int heartbeats;
        /** lease-only renewals of the row pipeline (they leave the row count alone) */
        volatile int leaseRenewals;
        /** job id, wall-clock time and lease deadline of every heartbeat, in call order */
        final List<Long> heartbeatIds = Collections.synchronizedList(new ArrayList<Long>());
        final List<Long> heartbeatAt = Collections.synchronizedList(new ArrayList<Long>());
        final List<Long> heartbeatDeadlines = Collections.synchronizedList(new ArrayList<Long>());
        /** the boolean each heartbeat returned to the engine; one that threw records nothing */
        final List<Boolean> heartbeatResults = Collections.synchronizedList(new ArrayList<Boolean>());
        /** when set, opened once per heartbeat: tests wait on it instead of sleeping for a fixed time */
        volatile CountDownLatch heartbeatLatch;
        List<Long> claimPendingResult = Collections.emptyList();
        String reapedMessage;
        /** what {@link #reapExpiredReturning} answers: the jobs the reaper really flipped */
        List<DataTaskJobEntity> reapedRows = Collections.emptyList();
        /** Simulates the row vanishing between the pickup read and the RUNNING check. */
        boolean getByIdVanishesAfterFirst;
        private int getByIdCalls;
        /** Optional per-call script of Boolean / RuntimeException results for the lease keeper. */
        final java.util.Queue<Object> heartbeatScript = new java.util.ArrayDeque<>();
        /**
         * false stands for "the conditional RUNNING update flipped no row": another writer (the
         * lease reaper) owned the record first. The stored status is then left as the test set it.
         */
        boolean finishResult = true;

        @Override
        public DataTaskJobEntity getById(Long id) {
            if (getByIdVanishesAfterFirst && ++getByIdCalls > 1) {
                return null;
            }
            return current;
        }

        @Override
        public boolean heartbeat(Long id, long totalRows, java.sql.Timestamp leaseExpireAt) {
            heartbeats++;
            heartbeatIds.add(id);
            heartbeatAt.add(System.currentTimeMillis());
            heartbeatDeadlines.add(null == leaseExpireAt ? null : leaseExpireAt.getTime());
            current.setTotalRows(totalRows);
            CountDownLatch latch = heartbeatLatch;
            if (null != latch) {
                latch.countDown();
            }
            boolean result = true;
            if (!heartbeatScript.isEmpty()) {
                Object next = heartbeatScript.poll();
                if (next instanceof RuntimeException) {
                    throw (RuntimeException) next;
                }
                result = (Boolean) next;
            }
            heartbeatResults.add(result);
            return result;
        }

        @Override
        public boolean renewLease(Long id, java.sql.Timestamp leaseExpireAt) {
            leaseRenewals++;
            return null != current && DataTaskStatus.RUNNING == current.getStatus();
        }

        @Override
        public List<Long> claimPending(int limit, String workerAddr, java.sql.Timestamp startTime,
                                        java.sql.Timestamp leaseExpireAt) {
            return claimPendingResult;
        }

        @Override
        public List<DataTaskJobEntity> reapExpiredReturning(String message) {
            reapedMessage = message;
            return reapedRows;
        }

        @Override
        public boolean finishSuccess(Long id, long totalRows, String artifactUri,
                                     String artifactInfo, java.sql.Timestamp finishTime) {
            this.successRows = totalRows;
            this.successUri = artifactUri;
            this.successInfoJson = artifactInfo;
            if (finishResult) {
                current.setStatus(DataTaskStatus.SUCCESS);
            }
            return finishResult;
        }

        @Override
        public boolean finishFailure(Long id, String errorMessage, long totalRows,
                                     java.sql.Timestamp finishTime) {
            this.failureMessage = errorMessage;
            if (finishResult && null != current) {
                current.setStatus(DataTaskStatus.FAILED);
            }
            return finishResult;
        }

        @Override
        public boolean finishCanceled(Long id, String errorMessage, long totalRows,
                                      java.sql.Timestamp finishTime) {
            this.failureMessage = errorMessage;
            if (finishResult && null != current) {
                current.setStatus(DataTaskStatus.CANCELED);
            }
            return finishResult;
        }
    }

    private static class RecordingDataSourceDao extends DataSourceDao {
        boolean missing;

        @Override
        public DataSourceEntity getById(Long id) {
            if (missing) {
                return null;
            }
            return DataSourceEntity.builder()
                    .id(id)
                    .type(ProductTypeEnum.MYSQL)
                    .version("8.0")
                    .build();
        }
    }

    private interface ChannelScript {
        void drive(DataTaskJobEngine.ResultChannel channel) throws Exception;
    }

    private static class EventCollector implements ApplicationEventPublisher {
        final List<DataTaskEvent> events = new ArrayList<>();

        // DataTaskEvent extends ApplicationEvent, so static dispatch lands on this overload
        @Override
        public void publishEvent(ApplicationEvent event) {
            collect(event);
        }

        @Override
        public void publishEvent(Object event) {
            collect(event);
        }

        private void collect(Object event) {
            if (event instanceof DataTaskEvent) {
                events.add((DataTaskEvent) event);
            }
        }
    }

    // ------------------------------------------------------------------ state

    private static final String ARTIFACT_LOCATION = "oss://oss-cn-hangzhou-internal.aliyuncs.com/reports/orders/";

    private int cannedRows;
    private boolean cannedTruncated;
    private boolean cannedRowset = true;
    private int cannedUpdate;
    private boolean rowPipelineRan;
    private RecordingDataSourceDao dataSourceDao = new RecordingDataSourceDao();
    private List<DataTaskEvent> events = new ArrayList<>();
    /** Engines built through the helpers of this class: their lease keeper is stopped again in tearDown. */
    private final List<DataTaskJobEngine> engines = new ArrayList<>();

    // ------------------------------------------------------------------ helpers

    private DataTaskDefEntity definition() {
        Map<String, String> alias = new LinkedHashMap<>();
        alias.put("raw_b", "B");
        DataTaskDefEntity def = DataTaskDefEntity.builder()
                .name("demo-task")
                .datasourceId(3L)
                .sqlText("SELECT raw_a, raw_b FROM demo WHERE x >= #{x}")
                .namingStrategy(NamingStrategyEnum.NONE)
                .columnAlias(alias)
                .columnOrder(Arrays.asList("raw_b", "raw_a"))
                .applyFormatToString(Boolean.FALSE)
                .dollarAllowed(Boolean.FALSE)
                .maxRows(100L)
                .sinkType("stub")
                .sinkConfig("{\"bucket\":\"reports\"}")
                .enabled(Boolean.TRUE)
                .build();
        def.setResponseFormat(Collections.emptyMap());
        return def;
    }

    /** Registers an engine so that tearDown stops the lease keeper it may have started. */
    private <T extends DataTaskJobEngine> T tracked(T engine) {
        engines.add(engine);
        return engine;
    }

    /**
     * Blocks until the lease keeper produced what the test waits for. A fixed sleep used to stand in for
     * this and had to guess the keeper's schedule, which is what made these tests flaky on a busy machine.
     */
    private static void awaitOrFail(CountDownLatch latch, String what) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError(what + " (nothing happened for 10 s)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(what + " (interrupted while waiting)", e);
        }
    }

    private static int liveLeaseKeeperThreads() {
        int live = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (LEASE_KEEPER_THREAD_NAME.equals(thread.getName()) && thread.isAlive()) {
                live++;
            }
        }
        return live;
    }

    private DataTaskJobEntity jobFor(DataTaskDefEntity def) {
        return DataTaskJobEntity.builder()
                .id(77L)
                .defId(9L)
                .defName(def.getName())
                .status(DataTaskStatus.RUNNING)
                .snapshot(DataTaskService.buildSnapshotJson(def))
                .cancelRequested(Boolean.FALSE)
                .totalRows(0L)
                .submittedBy("tester")
                .build();
    }

    /** Overridden streamQuery plays the JDBC layer role with canned batches/results. */
    private DataTaskJobEngine engine(RecordingJobDao jobDao, DataTaskSink sink, final ChannelScript script) {
        DataTaskJobEngine engineInstance = new DataTaskJobEngine() {
            @Override
            protected HikariDataSource loadDataSource(DataSourceEntity dsEntity) {
                return new HikariDataSource();
            }

            @Override
            protected StreamResult streamQuery(StreamSpec spec, ResultChannel channel) throws Exception {
                rowPipelineRan = true;
                script.drive(channel);
                return cannedRowset ? StreamResult.rows(cannedRows, cannedTruncated)
                        : StreamResult.update(cannedUpdate);
            }
        };
        DataTaskTestSupport.setField(engineInstance, "dataTaskJobDao", jobDao);
        DataTaskTestSupport.setField(engineInstance, "dataSourceDao", dataSourceDao);
        DataTaskTestSupport.setField(engineInstance, "sinkRegistry", new DataTaskSinkRegistry(
                Collections.<DataTaskSink>singletonList(sink)));
        EventCollector collector = new EventCollector();
        DataTaskTestSupport.setField(engineInstance, "eventPublisher", collector);
        events = collector.events;
        // explicit, as Spring would inject it: the lease keeper's interval and deadline derive from it
        DataTaskTestSupport.setField(engineInstance, "leaseSeconds", LEASE_SECONDS);
        return tracked(engineInstance);
    }

    /** Definition authored for server-side delivery: one query, ${} inlined parameters. */
    private DataTaskDefEntity statementDefinition() {
        DataTaskDefEntity def = DataTaskDefEntity.builder()
                .name("odps-export")
                .datasourceId(3L)
                .sqlText("SELECT shop_name FROM sale_detail WHERE sale_date = '${sale_date}'")
                .namingStrategy(NamingStrategyEnum.NONE)
                .dollarAllowed(Boolean.TRUE)
                .maxRows(100L)
                .sinkType("stub")
                .sinkConfig("{\"format\":\"PARQUET\"}")
                .enabled(Boolean.TRUE)
                .build();
        def.setResponseFormat(Collections.emptyMap());
        return def;
    }

    private DataTaskJobEntity statementJob(DataTaskDefEntity def) {
        DataTaskJobEntity job = jobFor(def);
        job.setParamsJson("{\"sale_date\":\"2013\"}");
        return job;
    }

    /** Definition in the parameterized style: one query, one #{} bind value. */
    private DataTaskJobEntity boundStatementJob() {
        DataTaskJobEntity job = jobFor(definition());
        job.setParamsJson("{\"x\":10}");
        return job;
    }

    private static ChannelScript mustNotStream() {
        return new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) {
                Assert.fail("the row pipeline must not run for a delegated statement");
            }
        };
    }

    // ------------------------------------------------------------------ cases

    @Test
    public void successRunsShapedDeliveryAndFinalizesRecord() throws Exception {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());

        cannedRows = 2;
        cannedTruncated = false;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                List<ColumnMetadata> metadata = new ArrayList<>();
                metadata.add(ColumnMetadata.builder().jdbcType(java.sql.Types.VARCHAR)
                        .className("java.lang.String").build());
                metadata.add(ColumnMetadata.builder().jdbcType(java.sql.Types.INTEGER)
                        .className("java.lang.Long").build());
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")), metadata);
                List<Object[]> first = new ArrayList<>();
                first.add(new Object[]{"a1", 10});
                channel.batch(first);
                List<Object[]> second = new ArrayList<>();
                second.add(new Object[]{"a2", 20});
                channel.batch(second);
            }
        });

        localEngine.run(77L);

        Assert.assertEquals(1, sink.requests.size());
        SinkRequest request = sink.requests.get(0);
        Assert.assertEquals("stub", request.getSinkType());
        Assert.assertEquals("{\"bucket\":\"reports\"}", request.getSinkConfig());
        Assert.assertEquals("tester", request.getSubmittedBy());
        // columns follow the declared order [raw_b, raw_a] with alias applied to raw_b
        Assert.assertEquals(Arrays.asList("B", "raw_a"), request.getColumns());
        // type metadata travels in parallel with the shaped columns
        Assert.assertEquals(Integer.valueOf(java.sql.Types.INTEGER),
                request.getColumnMetadata().get(0).getJdbcType());
        Assert.assertEquals("java.lang.Long", request.getColumnMetadata().get(0).getClassName());
        Assert.assertEquals(Integer.valueOf(java.sql.Types.VARCHAR),
                request.getColumnMetadata().get(1).getJdbcType());
        Assert.assertEquals("java.lang.String", request.getColumnMetadata().get(1).getClassName());

        StubSession session = sink.sessions.get(0);
        Assert.assertTrue(session.completed);
        Assert.assertNull(session.abortedWith);
        Assert.assertEquals(Arrays.asList(
                        Arrays.asList((Object) 10, "a1"),
                        Arrays.asList((Object) 20, "a2")),
                session.rows);

        Assert.assertEquals(Long.valueOf(2), jobDao.successRows);
        Assert.assertEquals("stub://artifact", jobDao.successUri);
        Assert.assertNotNull(jobDao.successInfoJson);
        Assert.assertTrue(jobDao.successInfoJson.contains("\"truncated\":false"));
        Assert.assertTrue(jobDao.successInfoJson.contains("\"provider\":\"stub\""));

        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
        Assert.assertEquals(2L, events.get(0).getTotalRows());
        Assert.assertEquals("stub://artifact", events.get(0).getArtifactUri());
        Assert.assertEquals("stub", events.get(0).getSinkType());
    }

    @Test
    public void failureBeforeStartMarksFailedAndPublishesEvent() throws Exception {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());

        cannedRows = 0;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) {
                throw new RuntimeException("boom");
            }
        });

        localEngine.run(77L);

        Assert.assertTrue(sink.sessions.isEmpty());
        Assert.assertTrue(String.valueOf(jobDao.failureMessage).contains("boom"));
        Assert.assertNull(jobDao.successUri);
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    /**
     * Regression: abort() is extension code. When it threw, the terminal state and the event were
     * both skipped — the job stayed RUNNING until the lease reaper rewrote it and the real reason
     * was lost.
     */
    @Test
    public void sinkAbortFailureStillFinalizesTheRecordAndPublishesTheEvent() throws Exception {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        final int[] aborts = {0};
        DataTaskSink explodingSink = new DataTaskSink() {
            @Override
            public String type() {
                return "stub";
            }

            @Override
            public SinkSession openSession(SinkRequest request) {
                return new SinkSession() {
                    @Override
                    public boolean writeRows(Iterable<List<Object>> batch) {
                        return true;
                    }

                    @Override
                    public SinkOutcome complete() {
                        return null;
                    }

                    @Override
                    public void close() {
                    }

                    @Override
                    public void abort(Throwable cause) {
                        aborts[0]++;
                        throw new IllegalStateException("abort rejected by the sink");
                    }
                };
            }
        };
        cannedRows = 0;
        DataTaskJobEngine localEngine = engine(jobDao, explodingSink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                // opens the session, so the failure below finds something to abort
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")),
                        Collections.<ColumnMetadata>emptyList());
                throw new RuntimeException("boom before any row");
            }
        });

        localEngine.run(77L);

        Assert.assertEquals("abort was attempted", 1, aborts[0]);
        Assert.assertTrue(String.valueOf(jobDao.failureMessage), jobDao.failureMessage.contains("boom"));
        Assert.assertEquals(DataTaskStatus.FAILED, jobDao.current.getStatus());
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
        Assert.assertNull(jobDao.successUri);
    }

    /**
     * Regression: the boolean of finishSuccess/finishCanceled/finishFailure was dropped. When the
     * lease reaper had failed the expired job in the meantime, the record said FAILED while the
     * event announced a SUCCESS (or CANCELED) that was never recorded.
     */
    @Test
    public void eventReportsTheStoredStateWhenAnotherWriterOwnedTheRow() throws Exception {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        jobDao.finishResult = false; // no row still RUNNING to flip
        cannedRows = 1;
        DataTaskJobEngine localEngine = engine(jobDao, new StubSink(), new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")),
                        Collections.<ColumnMetadata>emptyList());
                jobDao.current.setStatus(DataTaskStatus.FAILED); // what the reaper wrote meanwhile
            }
        });

        localEngine.run(77L);

        Assert.assertEquals(DataTaskStatus.FAILED, jobDao.current.getStatus());
        Assert.assertEquals(1, events.size());
        Assert.assertEquals("the event follows the stored state, not the unrecorded SUCCESS",
                DataTaskStatus.FAILED, events.get(0).getStatus());
        Assert.assertEquals(1L, events.get(0).getTotalRows());
    }

    @Test
    public void canceledEventFollowsTheStoredStateWhenTheRowWasReaped() throws Exception {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        jobDao.finishResult = false;
        DataTaskJobEngine localEngine = engine(jobDao, new StubSink(), new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")),
                        Collections.<ColumnMetadata>emptyList());
                jobDao.current.setStatus(DataTaskStatus.FAILED); // reaped: no longer RUNNING
                throw new DataTaskJobEngine.CancelledException();
            }
        });

        localEngine.run(77L);

        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
        Assert.assertEquals(DataTaskStatus.FAILED, jobDao.current.getStatus());
    }

    @Test
    public void eventKeepsTheComputedStateWhenTheRowCannotBeReadBack() throws Exception {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        jobDao.finishResult = false;
        engine(jobDao, new StubSink(), new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) {
                jobDao.current = null; // the row is gone: nothing stored to agree with
                throw new RuntimeException("boom with the row gone");
            }
        }).run(77L);

        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    @Test
    public void cancellationMapsToCanceledTerminalState() throws Exception {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        jobDao.current.setCancelRequested(Boolean.TRUE); // cooperatively flagged beforehand

        cannedRows = 1;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")), Collections.<ColumnMetadata>emptyList());
                throw new DataTaskJobEngine.CancelledException();
            }
        });

        localEngine.run(77L);

        // a session was opened before the cancellation hit and got aborted
        Assert.assertEquals(1, sink.sessions.size());
        Assert.assertNotNull(sink.sessions.get(0).abortedWith);

        Assert.assertTrue(String.valueOf(jobDao.failureMessage).toLowerCase().contains("cancel"));
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.CANCELED, events.get(0).getStatus());
        // the record must tell the same story as the event (the state machine: RUNNING → CANCELED)
        Assert.assertEquals(DataTaskStatus.CANCELED, jobDao.current.getStatus());
    }

    @Test
    public void truncationFlagIsStoredOnTheArtifactInfo() throws Exception {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());

        cannedRows = 5;
        cannedTruncated = true;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")), Collections.<ColumnMetadata>emptyList());
                List<Object[]> all = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    all.add(new Object[]{"v" + i, i});
                }
                channel.batch(all);
            }
        });

        localEngine.run(77L);

        Assert.assertEquals(Long.valueOf(5), jobDao.successRows);
        Assert.assertNotNull(jobDao.successInfoJson);
        Assert.assertTrue(jobDao.successInfoJson.contains("\"truncated\":true"));
    }

    // -------------------------------------------------- delegated (statement) delivery

    @Test
    public void delegatedStatementSkipsTheRowPipelineAndRecordsItsOutcome() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        Assert.assertFalse(rowPipelineRan);
        Assert.assertTrue(sink.sessions.isEmpty());
        Assert.assertEquals(1, sink.executed.size());
        DataTaskStatementRequest request = sink.executed.get(0);
        Assert.assertEquals(Long.valueOf(77L), request.getJobId());
        Assert.assertEquals("odps-export", request.getTaskName());
        Assert.assertEquals("stub", request.getSinkType());
        Assert.assertEquals("{\"format\":\"PARQUET\"}", request.getSinkConfig());
        // ${} inlining leaves a complete statement: no placeholders for the engine to bind
        Assert.assertEquals("SELECT shop_name FROM sale_detail WHERE sale_date = '2013'", request.getSql());
        Assert.assertTrue(request.getSqlParameters().isEmpty());
        Assert.assertEquals("2013", request.getParams().get("sale_date"));
        Assert.assertEquals(Long.valueOf(3L), request.getDatasourceId());
        Assert.assertEquals(ProductTypeEnum.MYSQL, request.getProduct());
        Assert.assertNotNull(request.getDataSource());
        Assert.assertEquals("tester", request.getSubmittedBy());
        Assert.assertTrue("a SELECT is a query the sink may export server-side", request.isQuery());
        // the cancel probe is read while the job is still RUNNING
        Assert.assertFalse(sink.cancelledAtSubmission);

        Assert.assertEquals(Long.valueOf(0L), jobDao.successRows);
        Assert.assertEquals(ARTIFACT_LOCATION, jobDao.successUri);
        Assert.assertTrue(jobDao.successInfoJson.contains("\"statementDelegated\":true"));
        Assert.assertTrue(jobDao.successInfoJson.contains("\"sinkType\":\"stub\""));

        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
        Assert.assertEquals(ARTIFACT_LOCATION, events.get(0).getArtifactUri());
    }

    @Test
    public void statementSinkDecliningKeepsTheDefinitionOnTheRowPipeline() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.handles = false;
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());

        cannedRows = 1;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("shop_name")),
                        Collections.<ColumnMetadata>emptyList());
                List<Object[]> batch = new ArrayList<>();
                batch.add(new Object[]{"s1"});
                channel.batch(batch);
            }
        });

        localEngine.run(77L);

        Assert.assertTrue(rowPipelineRan);
        Assert.assertTrue(sink.executed.isEmpty());
        Assert.assertEquals(1, sink.sessions.size());
        Assert.assertTrue(sink.sessions.get(0).completed);
        Assert.assertEquals(Long.valueOf(1L), jobDao.successRows);
    }

    @Test
    public void declaredInliningHandsTheStatementOverWithLiterals() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.inlineParameters = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = boundStatementJob();

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        Assert.assertFalse(rowPipelineRan);
        Assert.assertEquals(1, sink.executed.size());
        DataTaskStatementRequest request = sink.executed.get(0);
        // the #{} value arrives as a literal and nothing is left for the sink to bind
        Assert.assertEquals("SELECT raw_a, raw_b FROM demo WHERE x >= 10", request.getSql());
        Assert.assertTrue(request.getSqlParameters().isEmpty());
        Assert.assertTrue(request.isQuery());
        // the sink judged the statement it would actually execute, not just the bound rendering
        Assert.assertEquals(2, sink.consulted.size());
        Assert.assertEquals("SELECT raw_a, raw_b FROM demo WHERE x >= ?", sink.consulted.get(0).getSql());
        Assert.assertTrue(jobDao.successInfoJson.contains("\"parameterInlining\":true"));
        Assert.assertTrue(jobDao.successInfoJson.contains("\"statementDelegated\":true"));
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void sinksThatDoNotDeclareInliningKeepTheirBoundRendering() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = boundStatementJob();

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        DataTaskStatementRequest request = sink.executed.get(0);
        Assert.assertEquals("SELECT raw_a, raw_b FROM demo WHERE x >= ?", request.getSql());
        Assert.assertEquals(1, request.getSqlParameters().size());
        Assert.assertEquals(1, sink.consulted.size());
        Assert.assertFalse(jobDao.successInfoJson.contains("parameterInlining"));
    }

    @Test
    public void decliningTheRewrittenStatementFallsBackToTheRowPipeline() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.inlineParameters = true;
        sink.declineInlined = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = boundStatementJob();

        cannedRows = 1;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")),
                        Collections.<ColumnMetadata>emptyList());
                List<Object[]> batch = new ArrayList<>();
                batch.add(new Object[]{"a1", 10});
                channel.batch(batch);
            }
        });

        localEngine.run(77L);

        // the row pipeline still needs the bound rendering, so the rewrite is discarded entirely
        Assert.assertTrue(rowPipelineRan);
        Assert.assertTrue(sink.executed.isEmpty());
        Assert.assertEquals(2, sink.consulted.size());
        Assert.assertEquals(Long.valueOf(1L), jobDao.successRows);
        Assert.assertFalse(jobDao.successInfoJson.contains("parameterInlining"));
    }

    @Test
    public void statementsThatCannotBeInlinedFailWithTheReasonOnTheRecord() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.inlineParameters = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEntity job = jobFor(definition());
        job.setParamsJson("{\"x\":[1,2]}"); // an array bound as one placeholder has no literal form
        jobDao.current = job;

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        // the record names the parameter that could not be inlined ("parameter [x] holds a ArrayList, ...")
        Assert.assertTrue(String.valueOf(jobDao.failureMessage),
                jobDao.failureMessage.contains("parameter [x]"));
        Assert.assertTrue(sink.executed.isEmpty());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    @Test
    public void nonQueryDefinitionsStayOnThePathTheyHadBefore() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskDefEntity def = statementDefinition();
        // DML/DDL cannot be wrapped by a server-side export command
        def.setSqlText("DELETE FROM sale_detail WHERE sale_date = '${sale_date}'");
        jobDao.current = statementJob(def);

        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("cnt")),
                        Collections.<ColumnMetadata>emptyList());
            }
        });

        localEngine.run(77L);

        Assert.assertTrue(rowPipelineRan);
        Assert.assertTrue(sink.executed.isEmpty());
        Assert.assertEquals("stub://artifact", jobDao.successUri);
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void delegatedStatementFailureMarksTheJobFailed() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.throwOnExecute = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        Assert.assertTrue(String.valueOf(jobDao.failureMessage).contains("unload rejected"));
        Assert.assertNull(jobDao.successUri);
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    @Test
    public void cancelRequestedBeforeSubmissionMarksTheDelegatedJobCanceled() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());
        jobDao.current.setCancelRequested(Boolean.TRUE); // cooperatively flagged beforehand

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        Assert.assertTrue(sink.cancelledAtSubmission);
        Assert.assertNull(jobDao.successUri);
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.CANCELED, events.get(0).getStatus());
    }

    @Test
    public void lateCancelKeepsTheArtifactAndIsRecordedOnIt() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());
        // the export is already accepted by the source engine when the cancel arrives
        sink.duringExecution = new Runnable() {
            @Override
            public void run() {
                jobDao.current.setCancelRequested(Boolean.TRUE);
            }
        };

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        Assert.assertEquals(ARTIFACT_LOCATION, jobDao.successUri);
        Assert.assertTrue(jobDao.successInfoJson.contains("\"cancelRequested\":true"));
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    /**
     * The export returns once the lease keeper refreshed the lease on its own schedule, however long that
     * takes. A fixed sleep could not express that: with the lease window never injected (0) the interval
     * fell back to its 1000 ms floor and the second refresh had to land inside the last 500 ms of the sleep.
     */
    @Test
    public void delegatedStatementKeepsItsLeaseAliveWhileItBlocks() throws Exception {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());
        final CountDownLatch refreshed = new CountDownLatch(EXPECTED_LEASE_REFRESHES);
        jobDao.heartbeatLatch = refreshed;
        final StubStatementSink sink = new StubStatementSink();
        sink.duringExecution = new Runnable() {
            @Override
            public void run() {
                awaitOrFail(refreshed, "the lease keeper did not refresh the lease while the statement blocked");
            }
        };

        engine(jobDao, sink, mustNotStream()).run(77L);

        // without the keeper the lease would expire mid-export and the reaper would fail the job
        Assert.assertTrue("expected " + EXPECTED_LEASE_REFRESHES + " periodic lease refreshes, saw "
                + jobDao.heartbeats + ", record: " + jobDao.failureMessage,
                jobDao.heartbeats >= EXPECTED_LEASE_REFRESHES);
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
        // and each refresh extends the lease of this job by the configured window
        for (int i = 0; i < jobDao.heartbeatIds.size(); i++) {
            Assert.assertEquals(Long.valueOf(77L), jobDao.heartbeatIds.get(i));
            long window = jobDao.heartbeatDeadlines.get(i) - jobDao.heartbeatAt.get(i);
            Assert.assertTrue("lease deadline = refresh time + leaseSeconds, but the window was " + window,
                    window <= LEASE_SECONDS * 1000L && window > LEASE_SECONDS * 1000L - 1000L);
        }
    }

    @Test
    public void leaseKeeperToleratesLostAndBrokenHeartbeats() throws Exception {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());
        jobDao.heartbeatScript.add(Boolean.FALSE); // job row moved on: refresh refused, only logged
        jobDao.heartbeatScript.add(new RuntimeException("db gone")); // dao outage: only logged
        // one refresh more than there are scripted failures: the keeper has to carry on past both
        final CountDownLatch refreshed = new CountDownLatch(jobDao.heartbeatScript.size() + 1);
        jobDao.heartbeatLatch = refreshed;
        final StubStatementSink sink = new StubStatementSink();
        sink.duringExecution = new Runnable() {
            @Override
            public void run() {
                awaitOrFail(refreshed, "the lease keeper stopped refreshing after a refused/broken heartbeat");
            }
        };

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        Assert.assertTrue("the delegated statement must survive refused/broken heartbeats, saw "
                + jobDao.heartbeats + " refreshes", jobDao.heartbeats >= 3);
        Assert.assertTrue("both scripted outcomes were played", jobDao.heartbeatScript.isEmpty());
        Assert.assertEquals("the first refresh was refused", Boolean.FALSE, jobDao.heartbeatResults.get(0));
        Assert.assertEquals("the refresh after the broken one ran and succeeded",
                Boolean.TRUE, jobDao.heartbeatResults.get(1));
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
        // shutdown is idempotent and safe once the keeper exists
        localEngine.shutdownLeaseKeeper();
        localEngine.shutdownLeaseKeeper();
    }

    @Test
    public void shutdownLeaseKeeperIsSafeWithoutAKeeper() {
        DataTaskJobEngine localEngine = engine(new RecordingJobDao(), new StubSink(), mustNotStream());
        localEngine.shutdownLeaseKeeper(); // leaseKeeper still null: nothing to stop
    }

    // ------------------------------------------------------------- claiming / reaping

    @Test
    public void claimNextReturnsTheClaimedIdOrNull() {
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = engine(jobDao, new StubSink(), mustNotStream());

        jobDao.claimPendingResult = Collections.emptyList();
        Assert.assertNull(localEngine.claimNext("worker-1"));

        jobDao.claimPendingResult = Collections.singletonList(5L);
        Assert.assertEquals(Long.valueOf(5L), localEngine.claimNext("worker-1"));
    }

    /**
     * A reaped job must reach listeners like any other terminal state: the reaper announces one FAILED
     * event per job it really flipped, carrying the reap reason, and nothing when there was nothing to
     * reap — a listener that only reconciles events would otherwise never learn that the job is over.
     */
    @Test
    public void reapLostAnnouncesEveryJobItReaped() {
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = engine(jobDao, new StubSink(), mustNotStream());

        jobDao.reapedRows = Collections.emptyList();
        localEngine.reapLost("worker died");
        Assert.assertEquals("worker died", jobDao.reapedMessage);
        Assert.assertEquals("nothing reaped, nothing announced", 0, events.size());

        DataTaskJobEntity lost = DataTaskJobEntity.builder().id(11L).defId(4L).defName("nightly")
                .totalRows(900L).errorMessage("worker died").build();
        DataTaskJobEntity lostToo = DataTaskJobEntity.builder().id(12L).defId(4L).defName("nightly")
                .totalRows(0L).errorMessage("worker died").build();
        jobDao.reapedRows = Arrays.asList(lost, lostToo);

        localEngine.reapLost("worker died");

        Assert.assertEquals(2, events.size());
        Assert.assertEquals(11L, events.get(0).getJobId().longValue());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
        Assert.assertEquals("worker died", events.get(0).getErrorMessage());
        Assert.assertEquals(900L, events.get(0).getTotalRows());
        Assert.assertEquals(12L, events.get(1).getJobId().longValue());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(1).getStatus());
    }

    // ------------------------------------------------------------- run() early exits and failures

    @Test
    public void runIgnoresJobsThatDisappeared() {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = null; // the row vanished between claim and pickup

        engine(jobDao, new StubSink(), mustNotStream()).run(77L);

        Assert.assertTrue(events.isEmpty());
        Assert.assertNull(jobDao.failureMessage);
        Assert.assertNull(jobDao.successRows);
    }

    @Test
    public void runIgnoresJobsNoLongerRunningAtPickup() {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        jobDao.current.setStatus(DataTaskStatus.CANCELED); // canceled/reaped between claim and pickup

        engine(jobDao, new StubSink(), mustNotStream()).run(77L);

        Assert.assertTrue(events.isEmpty());
        Assert.assertNull(jobDao.failureMessage);
    }

    @Test
    public void runFailsWhenTheDatasourceVanished() {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        dataSourceDao.missing = true;

        engine(jobDao, new StubSink(), mustNotStream()).run(77L);

        Assert.assertNotNull(jobDao.failureMessage);
        Assert.assertNull(jobDao.successUri);
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    @Test
    public void runFailsForUnregisteredSinkType() {
        final RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskDefEntity def = definition();
        def.setSinkType("no-such-sink");
        jobDao.current = jobFor(def);

        engine(jobDao, new StubSink(), mustNotStream()).run(77L);

        Assert.assertNotNull(jobDao.failureMessage);
        Assert.assertNull(jobDao.successUri);
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
        Assert.assertEquals("no-such-sink", events.get(0).getSinkType());
    }

    @Test
    public void runFailsOnUnparsableSnapshot() {
        final RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEntity job = jobFor(definition());
        job.setSnapshot("null"); // parses to a null definition
        jobDao.current = job;

        engine(jobDao, new StubSink(), mustNotStream()).run(77L);

        Assert.assertNotNull(jobDao.failureMessage);
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    @Test
    public void updateCountResultsRecordTheCountInsteadOfADelivery() {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());

        cannedRowset = false;
        cannedUpdate = 3;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("updated")),
                        Collections.<ColumnMetadata>emptyList());
            }
        });

        localEngine.run(77L);

        // a session was opened (start ran) but never completed: nothing was delivered
        Assert.assertEquals(1, sink.sessions.size());
        Assert.assertFalse(sink.sessions.get(0).completed);
        Assert.assertEquals(Long.valueOf(0L), jobDao.successRows);
        Assert.assertNull(jobDao.successUri);
        Assert.assertTrue(String.valueOf(jobDao.successInfoJson),
                jobDao.successInfoJson.contains("\"updateCount\":3"));
        Assert.assertTrue(String.valueOf(jobDao.successInfoJson),
                jobDao.successInfoJson.contains("\"sinkStopped\":false"));
    }

    @Test
    public void failureMessagesAreCappedAndBlankOnesBecomeUnknown() {
        RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        char[] big = new char[2500];
        Arrays.fill(big, 'x');
        engine(jobDao, new StubSink(), boom(new String(big))).run(77L);
        Assert.assertEquals(2000, jobDao.failureMessage.length());

        RecordingJobDao blankDao = new RecordingJobDao();
        blankDao.current = jobFor(definition());
        engine(blankDao, new StubSink(), boom("   ")).run(77L);
        Assert.assertEquals("unknown error", blankDao.failureMessage);
    }

    private static ChannelScript boom(final String message) {
        return new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) {
                throw new RuntimeException(message);
            }
        };
    }

    @Test
    public void cellDecoratorsRunAfterProjectionBeforeDelivery() {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());

        cannedRows = 1;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")),
                        Collections.<ColumnMetadata>emptyList());
                List<Object[]> batch = new ArrayList<>();
                batch.add(new Object[]{"secret", 10});
                channel.batch(batch);
            }
        });
        localEngine.setCellDecorators(Collections.<CellDecorator>singletonList(new CellDecorator() {
            @Override
            public Object decorate(String column, int columnIndex, Object value) {
                return "secret".equals(value) ? "masked" : value;
            }
        }));

        localEngine.run(77L);

        // shaped order is [B, raw_a]; the decorator replaced the sensitive cell in place
        Assert.assertEquals(Arrays.asList(
                Arrays.asList((Object) 10, "masked")), sink.sessions.get(0).rows);
    }

    @Test
    public void eventPublishingFailureNeverFailsTheJob() {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());

        cannedRows = 0;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a", "raw_b")),
                        Collections.<ColumnMetadata>emptyList());
            }
        });
        DataTaskTestSupport.setField(localEngine, "eventPublisher", new ApplicationEventPublisher() {
            @Override
            public void publishEvent(ApplicationEvent event) {
                throw new IllegalStateException("bus down");
            }

            @Override
            public void publishEvent(Object event) {
                throw new IllegalStateException("bus down");
            }
        });

        localEngine.run(77L);

        Assert.assertEquals(DataTaskStatus.SUCCESS, jobDao.current.getStatus());
        Assert.assertNotNull(jobDao.successRows);
    }

    // ------------------------------------------------------------- snapshot normalization

    @Test
    public void normalizeLeavesParamsWithoutChildrenUntouched() {
        Assert.assertNull(DataTaskJobEngine.normalize(DataTaskDefEntity.builder().build()).getParams());

        ItemParam noChildren = new ItemParam();
        noChildren.setName("a");
        noChildren.setChildren(null);
        ItemParam emptyChildren = new ItemParam();
        emptyChildren.setName("b");
        emptyChildren.setChildren(Collections.<com.cs.common.dto.BaseParam>emptyList());
        DataTaskDefEntity entity = DataTaskDefEntity.builder()
                .params(new ArrayList<ItemParam>(Arrays.asList(noChildren, emptyChildren)))
                .build();

        Assert.assertSame(entity, DataTaskJobEngine.normalize(entity));
    }

    /**
     * A child that is both a BaseParam and a Map reaches the restoration branch: the loop's
     * element type is {@code BaseParam}, so a plain LinkedHashMap cannot travel through it,
     * while a Map-flavored subclass can and still exercises the "erased to a map" path.
     */
    private static class ErasedChild extends com.cs.common.dto.BaseParam implements Map<String, Object> {
        private final Map<String, Object> values = new LinkedHashMap<>();

        ErasedChild() {
            setName("restored");
            setRequired(Boolean.TRUE);
            values.put("name", "restored");
            values.put("required", Boolean.TRUE);
        }

        @Override
        public int size() {
            return values.size();
        }

        @Override
        public boolean isEmpty() {
            return values.isEmpty();
        }

        @Override
        public boolean containsKey(Object key) {
            return values.containsKey(key);
        }

        @Override
        public boolean containsValue(Object value) {
            return values.containsValue(value);
        }

        @Override
        public Object get(Object key) {
            return values.get(key);
        }

        @Override
        public Object put(String key, Object value) {
            return values.put(key, value);
        }

        @Override
        public Object remove(Object key) {
            return values.remove(key);
        }

        @Override
        public void putAll(Map<? extends String, ?> m) {
            values.putAll(m);
        }

        @Override
        public void clear() {
            values.clear();
        }

        @Override
        public Set<String> keySet() {
            return values.keySet();
        }

        @Override
        public Collection<Object> values() {
            return values.values();
        }

        @Override
        public Set<Entry<String, Object>> entrySet() {
            return values.entrySet();
        }
    }

    @Test
    public void normalizeRestoresChildrenErasedToMaps() {
        DataTaskDefEntity entity = DataTaskDefEntity.builder().build();
        ItemParam parent = new ItemParam();
        parent.setName("p");
        List<com.cs.common.dto.BaseParam> children = new ArrayList<>();
        com.cs.common.dto.BaseParam real = new com.cs.common.dto.BaseParam();
        real.setName("kept");
        children.add(real);
        children.add(new ErasedChild());
        parent.setChildren(children);
        entity.setParams(new ArrayList<ItemParam>(Collections.singletonList(parent)));

        DataTaskDefEntity normalized = DataTaskJobEngine.normalize(entity);

        List<com.cs.common.dto.BaseParam> fixed = normalized.getParams().get(0).getChildren();
        Assert.assertEquals(2, fixed.size());
        Assert.assertSame("concrete children are kept as-is", real, fixed.get(0));
        Assert.assertEquals("restored", fixed.get(1).getName());
        Assert.assertEquals(Boolean.TRUE, fixed.get(1).getRequired());
        Assert.assertNotSame("the map-flavored child is copied to a plain BaseParam",
                ErasedChild.class, fixed.get(1).getClass());
    }

    // ------------------------------------------------------------- debugPreview over real H2

    private static String h2DriverDir;

    private static synchronized String h2DriverDir() throws Exception {
        if (null == h2DriverDir) {
            java.net.URL jar = org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation();
            Assert.assertNotNull("h2 jar not resolvable on the test classpath", jar);
            java.nio.file.Path dir = Files.createTempDirectory("dt-h2-driver");
            Files.copy(Paths.get(jar.toURI()), dir.resolve("h2.jar"));
            h2DriverDir = dir.toString();
        }
        return h2DriverDir;
    }

    private static class FixedDriverLoadService extends DriverLoadService {
        @Override
        public File getVersionDriverFile(ProductTypeEnum dbTypeEnum, String driverVersion) {
            try {
                return new File(h2DriverDir());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static String h2Url(String db) {
        return "jdbc:h2:mem:" + db + ";DB_CLOSE_DELAY=-1";
    }

    /**
     * Initializes schema through the same driver classloader the pools use: H2's in-memory
     * database registry is per-classloader, so a plain DriverManager connection from the test
     * classpath would create a database the JarFileClassLoader-loaded driver cannot see.
     */
    private static void h2Exec(DataSourceEntity entity, String... statements) throws Exception {
        HikariDataSource pool = DataSourceUtils.createDataSource(entity, h2DriverDir());
        try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        } finally {
            pool.close();
        }
    }

    private static void h2InsertRows(DataSourceEntity entity, int rows) throws Exception {
        HikariDataSource pool = DataSourceUtils.createDataSource(entity, h2DriverDir());
        try (Connection connection = pool.getConnection();
             PreparedStatement insert = connection.prepareStatement(
                     "INSERT INTO t_batch (n, raw_a, raw_b) VALUES (?, ?, ?)")) {
            for (int i = 1; i <= rows; i++) {
                insert.setLong(1, i);
                insert.setString(2, "v" + i);
                insert.setLong(3, i);
                insert.addBatch();
            }
            insert.executeBatch();
        } finally {
            pool.close();
        }
    }

    private static DataSourceEntity h2Entity(long id, String db) {
        DataSourceEntity entity = new DataSourceEntity();
        entity.setId(id);
        entity.setType(ProductTypeEnum.MYSQL);
        entity.setVersion("8.0");
        entity.setName("h2-" + db);
        entity.setUrl(h2Url(db));
        entity.setDriver("org.h2.Driver");
        entity.setUsername("sa");
        entity.setPassword("");
        return entity;
    }

    private final List<Long> previewPoolIds = new ArrayList<>();
    private final List<HikariDataSource> openPools = new ArrayList<>();

    /**
     * Installs a container so DataSourceUtils can resolve its environment switches; the
     * datasource encryption switch answers "false", so plain-text H2 credentials pass through.
     * Closed again after every test so the registry holds what it held before.
     */
    private Registration spring;

    @BeforeClass
    public static void rememberWhatWasRunningBeforeThisClass() throws Exception {
        keeperThreadsBeforeClass = liveLeaseKeeperThreads();
        h2DriverDirsBeforeClass = h2DriverTempDirs();
        driverPathsBeforeClass = DriverJarTestSupport.registeredDriverPaths();
    }

    @Before
    public void installStubEnvironment() {
        spring = HutoolSpringStub.install(HutoolSpringStub.environment(
                Collections.singletonMap("datapoly.datasource.encrypt", "false")));
    }

    @After
    public void tearDownH2AndEnvironment() throws Exception {
        // every run() starts (or reuses) one single-thread lease keeper per engine; they are daemons,
        // but without this they stayed alive until the JVM exited
        for (DataTaskJobEngine engine : engines) {
            engine.shutdownLeaseKeeper();
        }
        engines.clear();
        spring.close();
        for (Long id : previewPoolIds) {
            DataSourceUtils.dropHikariDataSource(id);
        }
        previewPoolIds.clear();
        for (HikariDataSource pool : openPools) {
            pool.close();
        }
        openPools.clear();
    }

    /**
     * Nothing this class started may outlive it: no lease-keeper thread, and no copy of the h2 driver in
     * the temp directory (one used to be left behind on every build).
     */
    @AfterClass
    public static void nothingOutOfThisClassOutlivesIt() throws Exception {
        int keeperThreads;
        try {
            long deadline = System.currentTimeMillis() + 5000L;
            // shutdownNow() returns before the keeper thread is actually gone
            while (liveLeaseKeeperThreads() != keeperThreadsBeforeClass && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            keeperThreads = liveLeaseKeeperThreads();
        } finally {
            // the cleanup must not depend on the assertions below: a violated invariant must not leave
            // the directory and the loader behind as well
            // the copy is held open by the class loader DataSourceUtils caches per driver path: forget
            // and close that loader first, then the directory can go
            DriverJarTestSupport.forgetDriverLoadersRegisteredSince(driverPathsBeforeClass);
            if (null != h2DriverDir) {
                DriverJarTestSupport.deleteRecursively(Paths.get(h2DriverDir));
                h2DriverDir = null;
            }
        }
        Assert.assertEquals("every lease keeper a test started must be stopped again",
                keeperThreadsBeforeClass, keeperThreads);
        Assert.assertEquals("no driver class loader of this class may outlive it",
                driverPathsBeforeClass, DriverJarTestSupport.registeredDriverPaths());
        Assert.assertEquals("the h2 driver copy of this class must not outlive it",
                h2DriverDirsBeforeClass, h2DriverTempDirs());
    }

    private static Set<java.nio.file.Path> h2DriverTempDirs() throws Exception {
        Set<java.nio.file.Path> dirs = new HashSet<>();
        try (java.util.stream.Stream<java.nio.file.Path> entries =
                     Files.list(Paths.get(System.getProperty("java.io.tmpdir")))) {
            entries.filter(path -> path.getFileName().toString().startsWith("dt-h2-driver")).forEach(dirs::add);
        }
        return dirs;
    }

    private DataTaskJobEngine previewEngine(final DataSourceEntity entity) {
        DataTaskJobEngine engineInstance = new DataTaskJobEngine();
        DataSourceDao dao = new DataSourceDao() {
            @Override
            public DataSourceEntity getById(Long id) {
                return entity;
            }
        };
        DataTaskTestSupport.setField(engineInstance, "dataSourceDao", dao);
        DataTaskTestSupport.setField(engineInstance, "driverLoadService", new FixedDriverLoadService());
        if (null != entity) {
            previewPoolIds.add(entity.getId());
        }
        return tracked(engineInstance);
    }

    private DataTaskDefEntity previewDefinition(long datasourceId, String sql) {
        Map<String, String> alias = new LinkedHashMap<>();
        alias.put("raw_b", "B");
        DataTaskDefEntity def = DataTaskDefEntity.builder()
                .name("preview-task")
                .datasourceId(datasourceId)
                .sqlText(sql)
                .namingStrategy(NamingStrategyEnum.NONE)
                .columnAlias(alias)
                .columnOrder(Arrays.asList("raw_b", "raw_a"))
                .applyFormatToString(Boolean.FALSE)
                .dollarAllowed(Boolean.FALSE)
                .sinkType("stub")
                .enabled(Boolean.TRUE)
                .build();
        def.setResponseFormat(Collections.emptyMap());
        return def;
    }

    @Test
    public void debugPreviewShapingTruncationAndBinding() throws Exception {
        String db = "dtPreviewShaping";
        DataSourceEntity entity = h2Entity(9001L, db);
        h2Exec(entity,
                "CREATE TABLE t_preview (\"raw_a\" VARCHAR(64), \"raw_b\" INT, \"n\" INT)",
                "INSERT INTO t_preview VALUES ('a1', 1, 1), ('a2', 2, 2), ('a3', 3, 3)");
        DataTaskDefEntity def = previewDefinition(9001L,
                "SELECT \"raw_a\", \"raw_b\" FROM t_preview WHERE \"n\" >= #{n} ORDER BY \"raw_b\"");

        Map<String, Object> params = new HashMap<>();
        params.put("n", 1);
        Map<String, Object> view = previewEngine(entity).debugPreview(def, params, 2);

        // declared order [raw_b, raw_a] with the alias applied; parameter bound through #{}
        Assert.assertEquals(Arrays.asList("B", "raw_a"), view.get("columns"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) view.get("rows");
        Assert.assertEquals(2, rows.size());
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("B", 1);
        expected.put("raw_a", "a1");
        Assert.assertEquals(expected, rows.get(0));
        Assert.assertEquals(2L, view.get("totalPreviewed"));
        Assert.assertNull(view.get("updateCount"));
        Assert.assertEquals(Boolean.TRUE, view.get("truncated")); // a third row existed past the cap
    }

    @Test
    public void debugPreviewCapReachedExactlyIsNotTruncated() throws Exception {
        String db = "dtPreviewExact";
        DataSourceEntity entity = h2Entity(9002L, db);
        h2Exec(entity,
                "CREATE TABLE t_preview (\"raw_a\" VARCHAR(64), \"raw_b\" INT)",
                "INSERT INTO t_preview VALUES ('a1', 1), ('a2', 2), ('a3', 3)");
        DataTaskDefEntity def = previewDefinition(9002L, "SELECT \"raw_a\", \"raw_b\" FROM t_preview");

        Map<String, Object> view = previewEngine(entity).debugPreview(
                def, Collections.emptyMap(), 3);

        Assert.assertEquals(3L, view.get("totalPreviewed"));
        Assert.assertEquals(Boolean.FALSE, view.get("truncated"));
        Assert.assertEquals(3, ((List<?>) view.get("rows")).size());
    }

    /**
     * Used to assert the opposite — that a preview of an UPDATE runs it and reports its update count.
     * A preview is a dry run: it only ever reads now, and this is where a write used to be committed.
     */
    @Test
    public void debugPreviewRefusesAnUpdateInsteadOfRunningIt() throws Exception {
        String db = "dtPreviewUpdate";
        DataSourceEntity entity = h2Entity(9003L, db);
        h2Exec(entity,
                "CREATE TABLE t_preview (\"raw_a\" VARCHAR(64), \"raw_b\" INT)",
                "INSERT INTO t_preview VALUES ('a1', 1), ('a2', 2), ('a3', 3)");
        DataTaskDefEntity def = previewDefinition(9003L, "UPDATE t_preview SET \"raw_b\" = 99");

        try {
            previewEngine(entity).debugPreview(def, Collections.emptyMap(), 10);
            Assert.fail("expected CommonException");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        } catch (Exception e) {
            Assert.fail("unexpected " + e);
        }

        // nothing ran and nothing was committed: the next read sees the original rows
        Map<String, Object> view = previewEngine(entity).debugPreview(
                previewDefinition(9003L, "SELECT \"raw_b\" FROM t_preview ORDER BY \"raw_b\""),
                Collections.emptyMap(), 10);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) view.get("rows");
        Assert.assertEquals(Arrays.asList(1, 2, 3), Arrays.asList(
                rows.get(0).get("B"), rows.get(1).get("B"), rows.get(2).get("B")));
    }
    @Test
    public void debugPreviewCamelCasesColumnsByDefault() throws Exception {
        String db = "dtPreviewCamel";
        DataSourceEntity entity = h2Entity(9004L, db);
        h2Exec(entity, "CREATE TABLE t_preview (unused INT)");
        DataTaskDefEntity def = previewDefinition(9004L, "SELECT 1 AS \"mixed_Case_x\"");
        def.setNamingStrategy(null); // falls back to CAMEL_CASE inside the preview spec
        // the projected column is neither ordered nor aliased: keep the natural column list
        def.setColumnOrder(Collections.<String>emptyList());

        Map<String, Object> view = previewEngine(entity).debugPreview(
                def, Collections.emptyMap(), 5);

        Assert.assertEquals(Collections.singletonList("mixedCaseX"), view.get("columns"));
        Assert.assertEquals(1L, view.get("totalPreviewed"));
    }

    @Test
    public void debugPreviewWithoutDatasourceFails() {
        DataTaskJobEngine localEngine = previewEngine(null);
        try {
            localEngine.debugPreview(previewDefinition(1L, "SELECT 1"), Collections.emptyMap(), 10);
            Assert.fail("expected CommonException");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        } catch (Exception e) {
            Assert.fail("unexpected " + e);
        }
    }

    // ------------------------------------------------------------- run() over real H2

    /** Row sink whose session script can refuse further rows or flip job state mid-write. */
    private static class ScriptedSink implements DataTaskSink {
        final List<SinkRequest> requests = new ArrayList<>();
        final List<List<Object>> received = new ArrayList<>();
        boolean proceedAfterWrite = true;
        boolean nullCompleteOutcome;
        volatile boolean failComplete;
        volatile boolean completeBeenCalled;
        boolean completed;
        Throwable abortedWith;
        Runnable onWrite;

        @Override
        public String type() {
            return "stub";
        }

        @Override
        public SinkSession openSession(SinkRequest request) {
            requests.add(request);
            return new SinkSession() {
                @Override
                public boolean writeRows(Iterable<List<Object>> batch) {
                    for (List<Object> row : batch) {
                        received.add(row);
                    }
                    if (null != onWrite) {
                        onWrite.run();
                    }
                    return proceedAfterWrite;
                }

                @Override
                public SinkOutcome complete() {
                    completeBeenCalled = true;
                    if (failComplete) {
                        throw new IllegalStateException("sink complete rejected the payload");
                    }
                    completed = true;
                    if (nullCompleteOutcome) {
                        return null;
                    }
                    return SinkOutcome.builder().artifactUri("stub://artifact").build();
                }

                @Override
                public void close() {
                }

                @Override
                public void abort(Throwable cause) {
                    abortedWith = cause;
                }
            };
        }
    }

    private DataTaskDefEntity h2Def(long datasourceId, String sql, Long maxRows) {
        DataTaskDefEntity def = DataTaskDefEntity.builder()
                .name("h2-task")
                .datasourceId(datasourceId)
                .sqlText(sql)
                .namingStrategy(NamingStrategyEnum.NONE)
                .columnAlias(Collections.emptyMap())
                .columnOrder(Collections.emptyList())
                .applyFormatToString(Boolean.FALSE)
                .dollarAllowed(Boolean.FALSE)
                .maxRows(maxRows)
                .sinkType("stub")
                .sinkConfig("{}")
                .enabled(Boolean.TRUE)
                .build();
        def.setResponseFormat(Collections.emptyMap());
        return def;
    }

    /** How the engine of one test obtains its datasource pool. */
    private interface PoolFactory {
        HikariDataSource open(DataSourceEntity entity) throws Exception;
    }

    /** Engine whose datasource seam returns a real H2 pool built through DataSourceUtils. */
    private DataTaskJobEngine realSqlEngine(RecordingJobDao jobDao, DataTaskSink sink,
                                            final DataSourceEntity entity) {
        return sqlEngine(jobDao, sink, dsEntity -> {
            HikariDataSource pool = DataSourceUtils.createDataSource(entity, h2DriverDir());
            openPools.add(pool);
            return pool;
        });
    }

    /** Engine wired like realSqlEngine, with the pool itself supplied by the test. */
    private DataTaskJobEngine sqlEngine(RecordingJobDao jobDao, DataTaskSink sink, final PoolFactory factory) {
        DataTaskJobEngine engineInstance = new DataTaskJobEngine() {
            @Override
            protected HikariDataSource loadDataSource(DataSourceEntity dsEntity) {
                try {
                    return factory.open(dsEntity);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        DataTaskTestSupport.setField(engineInstance, "dataTaskJobDao", jobDao);
        DataTaskTestSupport.setField(engineInstance, "dataSourceDao", dataSourceDao);
        DataTaskTestSupport.setField(engineInstance, "sinkRegistry", new DataTaskSinkRegistry(
                Collections.<DataTaskSink>singletonList(sink)));
        EventCollector collector = new EventCollector();
        DataTaskTestSupport.setField(engineInstance, "eventPublisher", collector);
        events = collector.events;
        DataTaskTestSupport.setField(engineInstance, "leaseSeconds", LEASE_SECONDS);
        return tracked(engineInstance);
    }

    @Test
    public void runStreamsBatchesWithProgressAndHeartbeats() throws Exception {
        String db = "dtRunBatches";
        DataSourceEntity entity = h2Entity(9101L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 1001);

        DataTaskDefEntity def = h2Def(9101L, "SELECT n AS raw_a, n AS raw_b FROM t_batch WHERE n >= #{x}", 5000L);
        DataTaskJobEntity job = jobFor(def);
        job.setParamsJson("{\"x\":1}");
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = job;
        final ScriptedSink sink = new ScriptedSink();
        DataTaskJobEngine localEngine = realSqlEngine(jobDao, sink, entity);
        DataTaskTestSupport.setField(localEngine, "flushIntervalMs", 0L); // progress on every tick

        localEngine.run(77L);

        // 1001 rows = one full 1000-row batch + the trailing partial batch
        Assert.assertEquals(1001, sink.received.size());
        Assert.assertEquals(Long.valueOf(1001L), jobDao.successRows);
        Assert.assertTrue(String.valueOf(jobDao.successInfoJson),
                jobDao.successInfoJson.contains("\"deliveredRows\":1001"));
        Assert.assertTrue(String.valueOf(jobDao.successInfoJson),
                jobDao.successInfoJson.contains("\"truncated\":false"));
        Assert.assertTrue("progress ticks must refresh the job row", jobDao.heartbeats >= 1);
        Assert.assertTrue(sink.completed);
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void runStopsReadingWhenTheSinkDeclinesMoreRows() throws Exception {
        String db = "dtRunStop";
        DataSourceEntity entity = h2Entity(9102L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 3);

        final RecordingJobDao jobDao = new RecordingJobDao();
        // the per-definition cap makes the refusal land on the in-loop batch flush, not the trailing one
        jobDao.current = jobFor(h2Def(9102L, "SELECT n AS raw_a FROM t_batch", 2L));
        final ScriptedSink sink = new ScriptedSink();
        sink.proceedAfterWrite = false;

        realSqlEngine(jobDao, sink, entity).run(77L);

        Assert.assertEquals(2, sink.received.size());
        Assert.assertTrue(sink.completed);
        Assert.assertEquals(Long.valueOf(2L), jobDao.successRows);
        Assert.assertTrue(String.valueOf(jobDao.successInfoJson),
                jobDao.successInfoJson.contains("\"sinkStopped\":true"));
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void runCancelsWhenTheFlagFlipsMidScan() throws Exception {
        String db = "dtRunCancel";
        DataSourceEntity entity = h2Entity(9103L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 3);

        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9103L, "SELECT n AS raw_a FROM t_batch", 100L));
        final ScriptedSink sink = new ScriptedSink();
        sink.onWrite = new Runnable() {
            @Override
            public void run() {
                jobDao.current.setCancelRequested(Boolean.TRUE);
            }
        };

        realSqlEngine(jobDao, sink, entity).run(77L);

        Assert.assertNotNull("the open session must be aborted on cooperative cancel",
                sink.abortedWith);
        Assert.assertFalse(sink.completed);
        Assert.assertTrue(String.valueOf(jobDao.failureMessage).toLowerCase().contains("cancel"));
        Assert.assertEquals(DataTaskStatus.CANCELED, events.get(0).getStatus());
        Assert.assertEquals("a cooperatively cancelled job is recorded as CANCELED, not FAILED",
                DataTaskStatus.CANCELED, jobDao.current.getStatus());
    }

    @Test
    public void runTruncatesAtTheEngineDefaultCap() throws Exception {
        String db = "dtRunCap";
        DataSourceEntity entity = h2Entity(9104L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 3);

        final RecordingJobDao jobDao = new RecordingJobDao();
        // no per-definition cap: the engine-wide default decides
        jobDao.current = jobFor(h2Def(9104L, "SELECT n AS raw_a FROM t_batch", null));
        final ScriptedSink sink = new ScriptedSink();
        DataTaskJobEngine localEngine = realSqlEngine(jobDao, sink, entity);
        DataTaskTestSupport.setField(localEngine, "maxRowsDefault", 2L);

        localEngine.run(77L);

        Assert.assertEquals(2, sink.received.size());
        Assert.assertEquals(Long.valueOf(2L), jobDao.successRows);
        Assert.assertTrue(String.valueOf(jobDao.successInfoJson),
                jobDao.successInfoJson.contains("\"truncated\":true")); // the third row was cut off
    }

    @Test
    public void runUsesTheProductionDatasourceSeam() throws Exception {
        String db = "dtRunSeam";
        final DataSourceEntity entity = h2Entity(9105L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 2);

        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9105L, "SELECT n AS raw_a FROM t_batch", 100L));
        final ScriptedSink sink = new ScriptedSink();
        previewPoolIds.add(entity.getId()); // the seam caches its pool in DataSourceUtils

        // no loadDataSource override: driver resolution and pooling run the production code path
        DataTaskJobEngine localEngine = tracked(new DataTaskJobEngine());
        DataTaskTestSupport.setField(localEngine, "dataTaskJobDao", jobDao);
        DataTaskTestSupport.setField(localEngine, "dataSourceDao", new DataSourceDao() {
            @Override
            public DataSourceEntity getById(Long id) {
                return entity;
            }
        });
        DataTaskTestSupport.setField(localEngine, "driverLoadService", new FixedDriverLoadService());
        DataTaskTestSupport.setField(localEngine, "sinkRegistry", new DataTaskSinkRegistry(
                Collections.<DataTaskSink>singletonList((DataTaskSink) sink)));
        EventCollector collector = new EventCollector();
        DataTaskTestSupport.setField(localEngine, "eventPublisher", collector);
        events = collector.events;

        localEngine.run(77L);

        Assert.assertEquals(2, sink.received.size());
        Assert.assertEquals(Long.valueOf(2L), jobDao.successRows);
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    // ------------------------------------------------------------- JDBC-level conversions (proxy doubles)

    private static class CaptureChannel implements DataTaskJobEngine.ResultChannel {
        List<String> columns;
        List<ColumnMetadata> metadata;
        final List<Object[]> rows = new ArrayList<>();

        @Override
        public void start(List<String> columns, List<ColumnMetadata> metadata) {
            this.columns = new ArrayList<>(columns);
            this.metadata = new ArrayList<>(metadata);
        }

        @Override
        public boolean batch(List<Object[]> batch) {
            rows.addAll(batch);
            return true;
        }
    }

    private static Object scalarDefault(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }

    private static Map<String, Object> script(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    /** Proxy whose methods answer from a name→result script; Callable results are invoked. */
    private static Object scriptedProxy(Class<?> type, final Map<String, Object> script) {
        return Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{type}, (p, m, a) -> {
                    String name = m.getName();
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(p);
                    }
                    if ("equals".equals(name)) {
                        return p == a[0];
                    }
                    Object result = script.get(name);
                    if (result instanceof Callable) {
                        return ((Callable<?>) result).call();
                    }
                    if (null != result || script.containsKey(name)) {
                        return result;
                    }
                    return scalarDefault(m.getReturnType());
                });
    }

    private static ResultSetMetaData metaProxy(final String[] labels,
                                               final java.util.function.IntFunction<Object> types,
                                               final java.util.function.IntFunction<Object> classNames) {
        return (ResultSetMetaData) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{ResultSetMetaData.class}, (p, m, a) -> {
                    String name = m.getName();
                    if ("getColumnCount".equals(name)) {
                        return labels.length;
                    }
                    int column = (Integer) a[0];
                    if ("getColumnLabel".equals(name)) {
                        return labels[column - 1];
                    }
                    if ("getColumnType".equals(name)) {
                        Object value = types.apply(column - 1);
                        return value instanceof Callable ? ((Callable<?>) value).call() : value;
                    }
                    if ("getColumnClassName".equals(name)) {
                        Object value = classNames.apply(column - 1);
                        return value instanceof Callable ? ((Callable<?>) value).call() : value;
                    }
                    return scalarDefault(m.getReturnType());
                });
    }

    private static ResultSet rowSetProxy(final int rows, final String[] labels,
                                         final java.util.function.IntFunction<Object> types,
                                         final java.util.function.IntFunction<Object> classNames,
                                         final java.util.function.IntFunction<Object> cells) {
        final int[] remaining = {rows};
        return (ResultSet) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class}, (p, m, a) -> {
                    String name = m.getName();
                    if ("next".equals(name)) {
                        return remaining[0]-- > 0;
                    }
                    if ("getObject".equals(name)) {
                        Object cell = cells.apply((Integer) a[0] - 1);
                        if (cell == READ_FAILURE) {
                            throw new SQLException("getObject failed");
                        }
                        return cell;
                    }
                    if ("getMetaData".equals(name)) {
                        return metaProxy(labels, types, classNames);
                    }
                    return scalarDefault(m.getReturnType());
                });
    }

    private static PreparedStatement statementProxy(final ResultSet rs, final List<Integer> fetchSizes) {
        return statementProxy(rs, fetchSizes, true);
    }

    private static PreparedStatement statementProxy(final ResultSet rs, final List<Integer> fetchSizes,
                                                    final boolean rowset) {
        return (PreparedStatement) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (p, m, a) -> {
                    String name = m.getName();
                    if ("setFetchSize".equals(name)) {
                        fetchSizes.add((Integer) a[0]);
                        return null;
                    }
                    if ("execute".equals(name)) {
                        return rowset;
                    }
                    if ("getResultSet".equals(name)) {
                        return rs;
                    }
                    return scalarDefault(m.getReturnType());
                });
    }

    private static Connection connectionProxy(final ResultSet rs, final List<Integer> fetchSizes,
                                              final String productName) {
        return connectionProxy(rs, fetchSizes, productName, false, null);
    }

    private static Connection connectionProxy(final ResultSet rs, final List<Integer> fetchSizes,
                                              final String productName, final boolean failOnRestore,
                                              final boolean[] closed) {
        final int[] autoCommitCalls = {0};
        return (Connection) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (p, m, a) -> {
                    String name = m.getName();
                    if ("getAutoCommit".equals(name)) {
                        return true;
                    }
                    if ("setAutoCommit".equals(name)) {
                        if (failOnRestore && ++autoCommitCalls[0] > 1) {
                            // the pool-bound restore fails; the engine must swallow it and still close
                            throw new SQLException("restore autocommit failed");
                        }
                        return null;
                    }
                    if ("close".equals(name)) {
                        if (null != closed) {
                            closed[0] = true;
                        }
                        return null;
                    }
                    if ("prepareStatement".equals(name)) {
                        return statementProxy(rs, fetchSizes, !failOnRestore);
                    }
                    if ("createStatement".equals(name)) {
                        // HIVE-family executeBeforeQuery runs "set ..." through a plain statement
                        return statementProxy(rs, fetchSizes);
                    }
                    if ("getMetaData".equals(name)) {
                        if (null == productName) {
                            throw new SQLException("metadata unavailable");
                        }
                        return scriptedProxy(DatabaseMetaData.class,
                                script("getDatabaseProductName", productName));
                    }
                    return scalarDefault(m.getReturnType());
                });
    }

    private static HikariDataSource pooled(final Connection connection) {
        return new HikariDataSource() {
            @Override
            public Connection getConnection() {
                return connection;
            }
        };
    }

    private DataTaskJobEngine.StreamSpec proxySpec(HikariDataSource dataSource, int fetchSize) {
        return DataTaskJobEngine.StreamSpec.builder()
                .dataSource(dataSource)
                .product(ProductTypeEnum.MYSQL)
                .sqlMeta(new com.cs.template.SqlMeta("SELECT c1 FROM t",
                        Collections.<Object>emptyList()))
                .naming(null) // exercises the identity converter branch
                .cancelSupplier(() -> false)
                .rowLimit(5L)
                .flushIntervalMs(5000L)
                .fetchSize(fetchSize)
                .timeoutSeconds(30)
                .progress(null)
                .build();
    }

    private static final Object READ_FAILURE = new Object();

    @Test
    public void cellConversionHandlesLobArrayStructAndReadErrors() throws Exception {
        Object clobOk = scriptedProxy(java.sql.Clob.class,
                script("length", 4L, "getSubString", "clob"));
        Object clobNegative = scriptedProxy(java.sql.Clob.class, script("length", -1L));
        Object clobBroken = scriptedProxy(java.sql.Clob.class,
                script("length", (Callable<Object>) () -> {
                    throw new SQLException("clob broken");
                }));
        Object blobOk = scriptedProxy(java.sql.Blob.class,
                script("length", 3L, "getBytes", new byte[]{1, 2, 3}));
        Object blobBroken = scriptedProxy(java.sql.Blob.class,
                script("length", (Callable<Object>) () -> {
                    throw new SQLException("blob broken");
                }));
        Object blobNegative = scriptedProxy(java.sql.Blob.class, script("length", -1L));
        final Object arrayJson = scriptedProxy(java.sql.Array.class,
                script("toString", "[1,2]", "getArray", new Object[]{1, 2}));
        // what a real driver hands out: PostgreSQL's PgArray prints the {1,2} literal from toString()
        final Object arrayPg = scriptedProxy(java.sql.Array.class,
                script("toString", "{1,2}", "getArray", new Integer[]{1, 2}));
        final Object arrayPrimitive = scriptedProxy(java.sql.Array.class,
                script("getArray", new int[]{3, 4}));
        final Object arrayBroken = scriptedProxy(java.sql.Array.class, script("getArray", (Callable<Object>) () -> {
            throw new SQLException("array broken");
        }));
        final Object structMap = scriptedProxy(java.sql.Struct.class, script("toString", "{\"k\":1}"));
        final Object structPg = scriptedProxy(java.sql.Struct.class,
                script("toString", "(1,abc)", "getAttributes", new Object[]{1, "abc"}));
        final Object structRaw = scriptedProxy(java.sql.Struct.class, script("toString", "no-json"));

        final Object[] cells = {clobOk, clobNegative, blobOk, blobBroken, arrayJson, arrayPg, arrayPrimitive,
                arrayBroken, structMap, structPg, structRaw, clobBroken, READ_FAILURE, blobNegative};
        final String[] labels = new String[cells.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = "c" + (i + 1);
        }

        ResultSet rs = rowSetProxy(1, labels,
                index -> index == 0 ? sqlFailure("type unavailable") : java.sql.Types.VARCHAR,
                index -> index == 1 ? sqlFailure("class unavailable") : "java.lang.String",
                index -> cells[index]);

        CaptureChannel channel = new CaptureChannel();
        List<Integer> fetchSizes = new ArrayList<>();
        HikariDataSource pool = pooled(connectionProxy(rs, fetchSizes, "H2"));

        DataTaskJobEngine.StreamResult result = new DataTaskJobEngine().streamQuery(
                proxySpec(pool, 55), channel);

        Assert.assertTrue(result.isRowset());
        Assert.assertEquals(1L, result.getRows());
        Object[] row = channel.rows.get(0);
        Assert.assertEquals("clob", row[0]);                       // Clob → String
        Assert.assertNull(row[1]);                                 // negative Clob length → null
        Assert.assertArrayEquals(new byte[]{1, 2, 3}, (byte[]) row[2]); // Blob → byte[]
        Assert.assertNull(row[3]);                                 // broken Blob → null
        Assert.assertEquals(Arrays.asList(1, 2), row[4]);          // Array → its elements
        Assert.assertEquals("a driver whose toString() is the {1,2} literal still yields the elements",
                Arrays.asList(1, 2), row[5]);
        Assert.assertEquals(Arrays.asList(3, 4), row[6]);          // primitive arrays box
        Assert.assertSame("an Array whose elements cannot be read stays the JDBC object", arrayBroken, row[7]);
        Assert.assertEquals(Collections.singletonMap("k", 1), row[8]); // Struct → parsed JSON map
        Assert.assertEquals(Arrays.asList(1, "abc"), row[9]);      // Struct → its attribute values
        Assert.assertSame("a Struct that yields nothing stays the JDBC object", structRaw, row[10]);
        Assert.assertNull(row[11]);                                // broken Clob → null
        Assert.assertNull("a failing getObject leaves the cell null", row[12]);
        Assert.assertNull("negative Blob length → null", row[13]);

        Assert.assertNull("failing getColumnType leaves jdbcType null",
                channel.metadata.get(0).getJdbcType());
        Assert.assertEquals("java.lang.String", channel.metadata.get(0).getClassName());
        Assert.assertEquals(Integer.valueOf(java.sql.Types.VARCHAR),
                channel.metadata.get(1).getJdbcType());
        Assert.assertNull("failing getColumnClassName leaves className null",
                channel.metadata.get(1).getClassName());
    }

    @Test
    public void leaseIsRenewedWhileAStatementBlocksBeforeItsFirstBatch() throws Exception {
        // The lease must not depend on rows arriving: a query that needs longer than the lease window
        // before its first batch — fewer than one batch of rows in total, even — was reaped as
        // "executor lost" while the worker was perfectly healthy
        final java.util.concurrent.atomic.AtomicInteger renewals = new java.util.concurrent.atomic.AtomicInteger();
        // the statement sits in its first next() until the keeper renewed the lease twice on its own schedule
        final CountDownLatch renewed = new CountDownLatch(2);
        final ResultSet rows = rowSetProxy(3, new String[]{"c1"},
                index -> java.sql.Types.VARCHAR, index -> "java.lang.String", index -> "v");
        final boolean[] blocked = {false};
        ResultSet slow = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ResultSet.class}, (p, m, a) -> {
                    if ("next".equals(m.getName()) && !blocked[0]) {
                        blocked[0] = true;
                        awaitOrFail(renewed, "the lease keeper did not renew the lease while the statement blocked");
                    }
                    return m.invoke(rows, a);
                });
        HikariDataSource pool = pooled(connectionProxy(slow, new ArrayList<>(), "H2"));
        DataTaskJobEngine.StreamSpec spec = DataTaskJobEngine.StreamSpec.builder()
                .dataSource(pool)
                .product(ProductTypeEnum.MYSQL)
                .sqlMeta(new com.cs.template.SqlMeta("SELECT c1 FROM t", Collections.<Object>emptyList()))
                .cancelSupplier(() -> false)
                .rowLimit(5L)
                .flushIntervalMs(5000L)
                .fetchSize(55)
                .timeoutSeconds(30)
                .leaseRefresher(() -> {
                    renewals.incrementAndGet();
                    renewed.countDown();
                })
                .leaseIntervalMs(1000L)
                .build();
        CaptureChannel channel = new CaptureChannel();

        DataTaskJobEngine.StreamResult result = tracked(new DataTaskJobEngine()).streamQuery(spec, channel);

        Assert.assertEquals(3L, result.getRows());
        Assert.assertTrue("the lease must be renewed while the statement blocks, saw " + renewals.get(),
                renewals.get() >= 2);
    }

    private static Object sqlFailure(String message) {
        // metadata lambdas may only return values, so failures travel as throwing Callables
        return (Callable<Object>) () -> {
            throw new SQLException(message);
        };
    }

    @Test
    public void mysqlConnectionsUseStreamingFetchAndBrokenMetaDataFallsBack() throws Exception {
        List<Integer> fetchSizes = new ArrayList<>();
        ResultSet rs = rowSetProxy(1, new String[]{"c1"},
                index -> java.sql.Types.VARCHAR,
                index -> "java.lang.String",
                index -> "v1");
        HikariDataSource mysql = pooled(connectionProxy(rs, fetchSizes, "MySQL"));
        new DataTaskJobEngine().streamQuery(proxySpec(mysql, 77), new CaptureChannel());
        Assert.assertEquals("MySQL/MariaDB stream row-by-row with Integer.MIN_VALUE",
                Collections.singletonList(Integer.MIN_VALUE), fetchSizes);

        List<Integer> fallback = new ArrayList<>();
        ResultSet rs2 = rowSetProxy(1, new String[]{"c1"},
                index -> java.sql.Types.VARCHAR,
                index -> "java.lang.String",
                index -> "v1");
        HikariDataSource brokenMeta = pooled(connectionProxy(rs2, fallback, null));
        new DataTaskJobEngine().streamQuery(proxySpec(brokenMeta, 77), new CaptureChannel());
        Assert.assertEquals("unusable metadata falls back to the configured fetch size",
                Collections.singletonList(Integer.valueOf(77)), fallback);
    }

    @Test
    public void failingAutocommitRestoreIsSwallowedAndTheConnectionStillCloses() throws Exception {
        List<Integer> fetchSizes = new ArrayList<>();
        ResultSet rs = rowSetProxy(1, new String[]{"c1"},
                index -> java.sql.Types.VARCHAR,
                index -> "java.lang.String",
                index -> "v1");
        final boolean[] closed = {false};
        // update-style execution (no rowset) with a restore that blows up on the way out
        HikariDataSource pool = pooled(connectionProxy(rs, fetchSizes, "H2", true, closed));

        DataTaskJobEngine.StreamResult result = new DataTaskJobEngine().streamQuery(
                proxySpec(pool, 50), new CaptureChannel());

        Assert.assertFalse(result.isRowset());
        Assert.assertTrue("the failing restore must not leak the connection", closed[0]);
    }

    // ------------------------------------------------------------- remaining branch corners

    @Test
    public void leaseKeeperIsCreatedOnceAndReusedAcrossInvocations() throws Exception {
        Method leaseKeeper = DataTaskJobEngine.class.getDeclaredMethod("leaseKeeper");
        leaseKeeper.setAccessible(true);
        DataTaskJobEngine engineInstance = engine(new RecordingJobDao(), new StubSink(), mustNotStream());

        Object first = leaseKeeper.invoke(engineInstance);
        Assert.assertNotNull(first);
        // the outer null check of the double-checked lock sees the cached keeper
        Object second = leaseKeeper.invoke(engineInstance);
        Assert.assertSame("the keeper must be a process-wide singleton per engine", first, second);

        java.util.concurrent.ScheduledExecutorService keeper =
                (java.util.concurrent.ScheduledExecutorService) first;
        keeper.shutdownNow();
    }

    @Test
    public void leaseKeeperSecondLockCheckReusesTheCachedKeeper() throws Exception {
        Method leaseKeeper = DataTaskJobEngine.class.getDeclaredMethod("leaseKeeper");
        leaseKeeper.setAccessible(true);
        final DataTaskJobEngine engineInstance = engine(new RecordingJobDao(), new StubSink(), mustNotStream());

        // a keeper built by a first caller: parked into the field from outside while the
        // worker is blocked on the engine monitor, so the inner null check must see it
        java.util.concurrent.ScheduledExecutorService preinstalled =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        setField(engineInstance, "leaseKeeper", null);

        final java.util.concurrent.atomic.AtomicReference<Object> seen = new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                seen.set(leaseKeeper.invoke(engineInstance));
            } catch (Throwable t) {
                seen.set(t);
            }
        }, "lease-keeper-dcl-worker");
        synchronized (engineInstance) {
            worker.start();
            long deadline = System.currentTimeMillis() + 5000L;
            while (worker.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            Assert.assertEquals("worker must be parked on the engine monitor",
                    Thread.State.BLOCKED, worker.getState());
            setField(engineInstance, "leaseKeeper", preinstalled);
        }
        worker.join(5000L);
        Assert.assertSame("the inner check must return the pre-cached keeper",
                preinstalled, seen.get());
        preinstalled.shutdownNow();
    }

    @Test
    public void declaredInliningWithoutBindParametersKeepsTheSingleConsultation() throws Exception {
        // the statement is fully inlined through ${}: nothing to re-render, no second judgement
        final StubStatementSink sink = new StubStatementSink();
        sink.inlineParameters = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());

        DataTaskJobEngine localEngine = engine(jobDao, sink, mustNotStream());

        localEngine.run(77L);

        Assert.assertEquals(1, sink.consulted.size());
        Assert.assertEquals(1, sink.executed.size());
        Assert.assertTrue(sink.executed.get(0).getSqlParameters().isEmpty());
        Assert.assertTrue(jobDao.successInfoJson.contains("\"statementDelegated\":true"));
        Assert.assertFalse("no rewrite happened, the inlining flag must not appear",
                jobDao.successInfoJson.contains("parameterInlining"));
    }

    @Test
    public void delegatedStatementWithoutOutcomeStillSucceedsWithoutAnArtifact() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.nullOutcome = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());

        engine(jobDao, sink, mustNotStream()).run(77L);

        Assert.assertNull(jobDao.successUri);
        Assert.assertTrue(jobDao.successInfoJson.contains("\"statementDelegated\":true"));
        Assert.assertFalse("no info map arrived from the sink",
                jobDao.successInfoJson.contains("location"));
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void delegatedStatementOutcomeWithoutInfoSkipsTheInfoMerge() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.outcomeWithoutInfo = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = statementJob(statementDefinition());

        engine(jobDao, sink, mustNotStream()).run(77L);

        Assert.assertEquals(ARTIFACT_LOCATION, jobDao.successUri);
        Assert.assertFalse(jobDao.successInfoJson.contains("location"));
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void runIgnoresTheJobWhenTheRowVanishesBeforeTheRunningCheck() {
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        jobDao.getByIdVanishesAfterFirst = true; // the pickup read succeeds, the check misses

        engine(jobDao, new StubSink(), mustNotStream()).run(77L);

        Assert.assertTrue("no event may be published for a vanished job", events.isEmpty());
        Assert.assertNull(jobDao.failureMessage);
        Assert.assertNull(jobDao.successRows);
    }

    @Test
    public void runWithoutAnEventPublisherStaysSilentButSucceeds() throws Exception {
        final StubSink sink = new StubSink();
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        cannedRows = 1;
        DataTaskJobEngine localEngine = engine(jobDao, sink, new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) throws Exception {
                channel.start(new ArrayList<>(Arrays.asList("raw_a")),
                        Collections.<ColumnMetadata>emptyList());
                List<Object[]> batch = new ArrayList<>();
                batch.add(new Object[]{"v"});
                channel.batch(batch);
            }
        });
        DataTaskTestSupport.setField(localEngine, "eventPublisher", null);

        localEngine.run(77L);

        Assert.assertEquals(Long.valueOf(1L), jobDao.successRows);
        Assert.assertTrue("no publisher wired: nothing may be published", events.isEmpty());
    }

    @Test
    public void messagelessFailuresRecordTheExceptionClassName() {
        RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        engine(jobDao, new StubSink(), new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) {
                throw new RuntimeException(); // no message at all
            }
        }).run(77L);

        Assert.assertEquals("RuntimeException", jobDao.failureMessage);
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    @Test
    public void runCancelsWhenTheJobRowVanishesMidScan() throws Exception {
        String db = "dtRunVanish";
        DataSourceEntity entity = h2Entity(9111L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 3);

        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9111L, "SELECT n AS raw_a FROM t_batch", 100L));
        final ScriptedSink sink = new ScriptedSink();
        sink.onWrite = new Runnable() {
            @Override
            public void run() {
                jobDao.current = null; // the row disappears while rows stream
            }
        };

        realSqlEngine(jobDao, sink, entity).run(77L);

        Assert.assertNotNull(sink.abortedWith);
        Assert.assertFalse(sink.completed);
        Assert.assertEquals(DataTaskStatus.CANCELED, events.get(0).getStatus());
    }

    @Test
    public void runCancelsWhenTheJobLeavesTheRunningStateMidScan() throws Exception {
        String db = "dtRunNotRunning";
        DataSourceEntity entity = h2Entity(9112L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 3);

        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9112L, "SELECT n AS raw_a FROM t_batch", 100L));
        final ScriptedSink sink = new ScriptedSink();
        sink.onWrite = new Runnable() {
            @Override
            public void run() {
                // the reaper failed the job while the scan is in flight
                jobDao.current.setStatus(DataTaskStatus.FAILED);
            }
        };

        realSqlEngine(jobDao, sink, entity).run(77L);

        Assert.assertNotNull(sink.abortedWith);
        Assert.assertEquals(DataTaskStatus.CANCELED, events.get(0).getStatus());
    }

    @Test
    public void snapshotWithoutANamingStrategyFallsBackToCamelCase() throws Exception {
        String db = "dtRunNaming";
        DataSourceEntity entity = h2Entity(9113L, db);
        h2Exec(entity, "CREATE TABLE t_naming (col_one INT)");
        h2Exec(entity, "INSERT INTO t_naming VALUES (1)");

        final RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskDefEntity def = h2Def(9113L, "SELECT col_one FROM t_naming", 100L);
        def.setNamingStrategy(null); // the defaulting branch of the stream spec
        jobDao.current = jobFor(def);
        final ScriptedSink sink = new ScriptedSink();

        realSqlEngine(jobDao, sink, entity).run(77L);

        Assert.assertEquals(Collections.singletonList("colOne"),
                sink.requests.get(0).getColumns());
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void nonPositiveConfiguredCapFallsBackToTheEngineDefault() throws Exception {
        String db = "dtRunZeroCap";
        DataSourceEntity entity = h2Entity(9114L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 3);

        final RecordingJobDao jobDao = new RecordingJobDao();
        // maxRows=0 is not a cap: the engine-wide default decides
        jobDao.current = jobFor(h2Def(9114L, "SELECT n AS raw_a FROM t_batch", 0L));
        final ScriptedSink sink = new ScriptedSink();
        DataTaskJobEngine localEngine = realSqlEngine(jobDao, sink, entity);
        DataTaskTestSupport.setField(localEngine, "maxRowsDefault", 2L);

        localEngine.run(77L);

        Assert.assertEquals(2, sink.received.size());
        Assert.assertTrue(jobDao.successInfoJson.contains("\"truncated\":true"));
    }

    @Test
    public void sinkRefusingTheTrailingPartialBatchStillCompletesTheSession() throws Exception {
        String db = "dtRunTrailRefuse";
        DataSourceEntity entity = h2Entity(9115L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 3);

        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9115L, "SELECT n AS raw_a FROM t_batch", 100L));
        final ScriptedSink sink = new ScriptedSink();
        sink.proceedAfterWrite = false; // the only batch is the trailing partial one

        realSqlEngine(jobDao, sink, entity).run(77L);

        // rows were written once, then the sink asked to stop: completion still runs
        Assert.assertEquals(3, sink.received.size());
        Assert.assertTrue(sink.completed);
        Assert.assertTrue(jobDao.successInfoJson.contains("\"sinkStopped\":true"));
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void rowPipelineCompleteWithoutOutcomeKeepsTheJobArtifactless() throws Exception {
        String db = "dtRunNoOutcome";
        DataSourceEntity entity = h2Entity(9116L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 1);

        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9116L, "SELECT n AS raw_a FROM t_batch", 100L));
        final ScriptedSink sink = new ScriptedSink();
        sink.nullCompleteOutcome = true; // complete() returns null: no artifact

        realSqlEngine(jobDao, sink, entity).run(77L);

        Assert.assertEquals(Long.valueOf(1L), jobDao.successRows);
        Assert.assertNull(jobDao.successUri);
        Assert.assertTrue(jobDao.successInfoJson.contains("\"deliveredRows\":1"));
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    @Test
    public void mariadbConnectionsAlsoUseTheStreamingFetchSize() throws Exception {
        List<Integer> fetchSizes = new ArrayList<>();
        ResultSet rs = rowSetProxy(1, new String[]{"c1"},
                index -> java.sql.Types.VARCHAR,
                index -> "java.lang.String",
                index -> "v1");
        HikariDataSource mariadb = pooled(connectionProxy(rs, fetchSizes, "MariaDB"));
        new DataTaskJobEngine().streamQuery(proxySpec(mariadb, 88), new CaptureChannel());
        Assert.assertEquals(Collections.singletonList(Integer.MIN_VALUE), fetchSizes);
    }

    @Test
    public void failingSessionCompletionAbortsTheOpenSession() throws Exception {
        String db = "dtRunCompleteThrows";
        DataSourceEntity entity = h2Entity(9117L, db);
        h2Exec(entity, "CREATE TABLE t_batch (n BIGINT PRIMARY KEY, raw_a VARCHAR(16), raw_b BIGINT)");
        h2InsertRows(entity, 1);

        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9117L, "SELECT n AS raw_a FROM t_batch", 100L));
        final ScriptedSink sink = new ScriptedSink();
        sink.onWrite = new Runnable() {
            @Override
            public void run() {
                // flip a switch so the session's complete() explodes after the last batch
                sink.failComplete = true;
            }
        };

        realSqlEngine(jobDao, sink, entity).run(77L);

        // the session variable is live when completion fails: abort runs instead of a leak
        Assert.assertNotNull(sink.abortedWith);
        Assert.assertTrue("complete() must have been attempted", sink.completeBeenCalled);
        Assert.assertFalse(sink.completed);
        Assert.assertNull(jobDao.successRows);
        Assert.assertNotNull(jobDao.failureMessage);
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
    }

    @Test
    public void failureAfterTheRowVanishesIsFailedNotCanceled() {
        // a plain failure while the job row is gone: the cancel probe finds nothing, so the
        // job must terminate FAILED (the CancelledException arm is not taken)
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(definition());
        engine(jobDao, new StubSink(), new ChannelScript() {
            @Override
            public void drive(DataTaskJobEngine.ResultChannel channel) {
                jobDao.current = null;
                throw new RuntimeException("boom with the row gone");
            }
        }).run(77L);

        Assert.assertEquals(DataTaskStatus.FAILED, events.get(0).getStatus());
        Assert.assertTrue(String.valueOf(jobDao.failureMessage), jobDao.failureMessage.contains("boom"));
    }

    @Test
    public void connectionAlreadyInManualModeNeedsNoAutocommitJuggling() throws Exception {
        List<Integer> fetchSizes = new ArrayList<>();
        ResultSet rs = rowSetProxy(1, new String[]{"c1"},
                index -> java.sql.Types.VARCHAR,
                index -> "java.lang.String",
                index -> "v1");
        final java.util.concurrent.atomic.AtomicInteger autoCommitSets =
                new java.util.concurrent.atomic.AtomicInteger();
        Connection manual = (Connection) Proxy.newProxyInstance(
                DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (p, m, a) -> {
                    String name = m.getName();
                    if ("getAutoCommit".equals(name)) {
                        return false; // already manual: no setAutoCommit calls expected
                    }
                    if ("setAutoCommit".equals(name)) {
                        autoCommitSets.incrementAndGet();
                        return null;
                    }
                    if ("prepareStatement".equals(name)) {
                        return statementProxy(rs, fetchSizes, true);
                    }
                    return scalarDefault(m.getReturnType());
                });

        DataTaskJobEngine.StreamResult result = new DataTaskJobEngine().streamQuery(
                proxySpec(pooled(manual), 50), new CaptureChannel());

        Assert.assertTrue(result.isRowset());
        Assert.assertEquals(1L, result.getRows());
        Assert.assertEquals("manual connections must not be toggled", 0, autoCommitSets.get());
    }

    @Test
    public void hiveFamilyRunsItsExecuteBeforeQueryHook() throws Exception {
        List<Integer> fetchSizes = new ArrayList<>();
        final List<String> statements = Collections.synchronizedList(new ArrayList<String>());
        ResultSet rs = rowSetProxy(1, new String[]{"c1"},
                index -> java.sql.Types.VARCHAR,
                index -> "java.lang.String",
                index -> "v1");
        // record the statement the HIVE pre-query hook executes, and where it lands in the JDBC call order
        final List<String> jdbcOrder = Collections.synchronizedList(new ArrayList<String>());
        Statement preQuery = (Statement) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{Statement.class}, (p, m, a) -> {
                    if ("execute".equals(m.getName())) {
                        jdbcOrder.add("hook.execute");
                        statements.add(String.valueOf(a[0]));
                        return true;
                    }
                    return scalarDefault(m.getReturnType());
                });
        Connection connection = (Connection) Proxy.newProxyInstance(
                DataTaskJobEngineTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (p, m, a) -> {
                    String name = m.getName();
                    if ("createStatement".equals(name)) {
                        jdbcOrder.add("createStatement");
                        return preQuery;
                    }
                    if ("prepareStatement".equals(name)) {
                        jdbcOrder.add("prepareStatement");
                        return statementProxy(rs, fetchSizes, true);
                    }
                    if ("getAutoCommit".equals(name)) {
                        return true;
                    }
                    return scalarDefault(m.getReturnType());
                });

        DataTaskJobEngine.StreamSpec spec = DataTaskJobEngine.StreamSpec.builder()
                .dataSource(pooled(connection))
                .product(ProductTypeEnum.HIVE)
                .sqlMeta(new com.cs.template.SqlMeta("SELECT c1 FROM t", Collections.emptyList()))
                .naming(null)
                .cancelSupplier(() -> false)
                .rowLimit(5L)
                .flushIntervalMs(5000L)
                .fetchSize(33)
                .timeoutSeconds(30)
                .progress(null)
                .build();
        DataTaskJobEngine.StreamResult result = new DataTaskJobEngine().streamQuery(spec, new CaptureChannel());

        Assert.assertTrue(result.isRowset());
        Assert.assertEquals(1L, result.getRows());
        // the hook runs on its own statement, before the query is even prepared
        Assert.assertEquals("the pre-query hook must run before the statement",
                Arrays.asList("createStatement", "hook.execute", "prepareStatement"),
                new ArrayList<>(jdbcOrder));
        Assert.assertEquals("set hive.resultset.use.unique.column.names=false", statements.get(0));
    }
    // ------------------------------- streamQuery over real H2: recovery, cooperative cancel, preview gate

    /** A row-pipeline spec exactly as run() builds it, for calling streamQuery directly. */
    private static DataTaskJobEngine.StreamSpec h2Spec(HikariDataSource dataSource, String sql, long rowLimit) {
        return DataTaskJobEngine.StreamSpec.builder()
                .dataSource(dataSource)
                .product(ProductTypeEnum.MYSQL)
                .sqlMeta(new com.cs.template.SqlMeta(sql, Collections.<Object>emptyList()))
                .naming(NamingStrategyEnum.NONE)
                .cancelSupplier(() -> false)
                .rowLimit(rowLimit)
                .flushIntervalMs(5000L)
                .fetchSize(1000)
                .timeoutSeconds(60)
                .progress(null)
                .build();
    }

    /**
     * Wraps the JDBC objects of one real pooled H2 connection and records, in call order, what the
     * engine did to them. The real driver still executes everything; the trace only watches — and
     * lets a test break things a healthy driver never does.
     */
    private static final class JdbcTrace {
        final List<String> calls = Collections.synchronizedList(new ArrayList<String>());
        /** The real pool behind the traced connections: it tells whether they were given back. */
        HikariDataSource pool;
        volatile boolean executeReturned;
        volatile boolean executeThrew;
        volatile int cancelCalls;
        volatile String cancelThread;
        volatile boolean cancelWhileInFlight;
        /** The n-th call of next() fails without reaching the driver; 0 never fails. */
        volatile int failOnNext;
        volatile int nextCalls;
        volatile Runnable beforeExecute;

        private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        }

        Connection connection(final Connection real) {
            return (Connection) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (p, m, a) -> {
                        String name = m.getName();
                        if ("prepareStatement".equals(name)) {
                            calls.add("conn.prepareStatement");
                            return statement((PreparedStatement) invoke(real, m, a));
                        }
                        if ("setAutoCommit".equals(name) || "close".equals(name) || "setReadOnly".equals(name)
                                || "commit".equals(name) || "rollback".equals(name)) {
                            calls.add("conn." + name);
                        }
                        return invoke(real, m, a);
                    });
        }

        private PreparedStatement statement(final PreparedStatement real) {
            return (PreparedStatement) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class}, (p, m, a) -> {
                        String name = m.getName();
                        if ("cancel".equals(name)) {
                            cancelCalls++;
                            cancelThread = Thread.currentThread().getName();
                            cancelWhileInFlight = !executeReturned && !executeThrew;
                            calls.add("stmt.cancel");
                            return invoke(real, m, a);
                        }
                        if ("execute".equals(name)) {
                            calls.add("stmt.execute");
                            Runnable hook = beforeExecute;
                            if (null != hook) {
                                hook.run();
                            }
                            try {
                                Object result = invoke(real, m, a);
                                executeReturned = true;
                                calls.add("stmt.execute:return");
                                return result;
                            } catch (SQLException e) {
                                executeThrew = true;
                                calls.add("stmt.execute:threw");
                                throw e;
                            }
                        }
                        if ("close".equals(name)) {
                            calls.add("stmt.close");
                        }
                        if ("getResultSet".equals(name)) {
                            return rows((ResultSet) invoke(real, m, a));
                        }
                        return invoke(real, m, a);
                    });
        }

        private ResultSet rows(final ResultSet real) {
            return (ResultSet) Proxy.newProxyInstance(DataTaskJobEngineTest.class.getClassLoader(),
                    new Class<?>[]{ResultSet.class}, (p, m, a) -> {
                        String name = m.getName();
                        if ("next".equals(name)) {
                            nextCalls++;
                            if (nextCalls == failOnNext) {
                                calls.add("rs.next:threw");
                                throw new SQLException("cursor lost mid-scan", "HY000");
                            }
                            calls.add("rs.next");
                        }
                        if ("close".equals(name)) {
                            calls.add("rs.close");
                        }
                        return invoke(real, m, a);
                    });
        }
    }

    /** A datasource handing out traced connections of one real H2 pool. */
    private HikariDataSource tracedPool(DataSourceEntity entity, JdbcTrace trace) throws Exception {
        final HikariDataSource real = DataSourceUtils.createDataSource(entity, h2DriverDir());
        openPools.add(real);
        trace.pool = real;
        return new HikariDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                return trace.connection(real.getConnection());
            }
        };
    }

    /** The calls appear in this relative order (others may lie between them). */
    private static void assertInOrder(List<String> calls, String... names) {
        int previous = -1;
        for (String name : names) {
            int at = calls.indexOf(name);
            Assert.assertTrue("the call " + name + " never happened; trace: " + calls, at >= 0);
            Assert.assertTrue(name + " at " + at + " must follow index " + previous + "; trace: " + calls,
                    at > previous);
            previous = at;
        }
    }

    private static int indexOfCall(List<String> calls, String name) {
        int index = calls.indexOf(name);
        Assert.assertTrue("the call " + name + " never happened; trace: " + calls, index >= 0);
        return index;
    }

    /**
     * What "released" means for one statement of the row pipeline: the statement is closed, auto-commit
     * is switched off before it and restored after it, the connection is the last thing touched — and
     * the pool holds it again as idle instead of still counting it as in use. A leak here is what
     * drains a connection pool over a day of scheduled runs.
     */
    private static void assertReleased(JdbcTrace trace) {
        int statementClosed = indexOfCall(trace.calls, "stmt.close");
        int restored = trace.calls.lastIndexOf("conn.setAutoCommit");
        Assert.assertTrue("the statement is closed before auto-commit is restored: " + trace.calls,
                statementClosed < restored);
        assertConnectionReturned(trace);
    }

    /**
     * The half of the contract that holds even when the driver refused to prepare the statement and
     * no statement object ever existed: the transaction is ended and the connection given back.
     */
    private static void assertConnectionReturned(JdbcTrace trace) {
        int switchedOff = indexOfCall(trace.calls, "conn.setAutoCommit");
        int prepared = indexOfCall(trace.calls, "conn.prepareStatement");
        int restored = trace.calls.lastIndexOf("conn.setAutoCommit");
        int connectionClosed = indexOfCall(trace.calls, "conn.close");
        Assert.assertTrue("auto-commit is switched off before the statement is prepared: " + trace.calls,
                switchedOff < prepared);
        Assert.assertEquals("exactly one restore", 2,
                Collections.frequency(trace.calls, "conn.setAutoCommit"));
        Assert.assertTrue(prepared < restored);
        Assert.assertTrue("the restore happens before the connection goes back to the pool", restored < connectionClosed);
        Assert.assertEquals("nothing touches the connection after it was given back: " + trace.calls,
                trace.calls.size() - 1, connectionClosed);
        Assert.assertNotNull(trace.pool.getHikariPoolMXBean());
        Assert.assertEquals("no connection of this statement is still in use", 0,
                trace.pool.getHikariPoolMXBean().getActiveConnections());
        Assert.assertTrue("the connection is back in the pool, not merely dropped",
                trace.pool.getHikariPoolMXBean().getIdleConnections() >= 1);
    }

    /**
     * A read-only stream (the preview) asks the connection for a read-only transaction before the
     * transaction opens, never commits, and rolls back before autocommit is restored — pgjdbc would
     * otherwise commit whatever ran when autocommit comes back on. The connection goes back to the
     * pool writable: the next borrower is not handed the preview's read-only one.
     */
    @Test
    public void aReadOnlyStreamRunsOnAReadOnlyConnectionAndRollsBackInsteadOfCommitting() throws Exception {
        DataSourceEntity entity = h2Entity(9421L, "dtReadOnly");
        h2Exec(entity, "CREATE TABLE t_ro (\"raw_a\" INT)", "INSERT INTO t_ro VALUES (1)");
        JdbcTrace trace = new JdbcTrace();
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = sqlEngine(jobDao, new ScriptedSink(), e -> tracedPool(entity, trace));
        HikariDataSource dataSource = localEngine.loadDataSource(entity);
        DataTaskJobEngine.StreamSpec spec = DataTaskJobEngine.StreamSpec.builder()
                .dataSource(dataSource)
                .product(ProductTypeEnum.MYSQL)
                .sqlMeta(new com.cs.template.SqlMeta("SELECT \"raw_a\" FROM t_ro", Collections.<Object>emptyList()))
                .naming(NamingStrategyEnum.NONE)
                .cancelSupplier(() -> false)
                .rowLimit(100L)
                .flushIntervalMs(5000L)
                .fetchSize(1000)
                .timeoutSeconds(60)
                .progress(null)
                .readOnly(true)
                .build();

        DataTaskJobEngine.StreamResult result = localEngine.streamQuery(spec, new CaptureChannel());

        Assert.assertTrue(result.isRowset());
        assertInOrder(trace.calls, "conn.setReadOnly", "conn.setAutoCommit", "conn.prepareStatement",
                "stmt.execute", "conn.rollback", "conn.close");
        Assert.assertTrue("the rollback precedes the restore of autocommit: " + trace.calls,
                trace.calls.indexOf("conn.rollback") < trace.calls.lastIndexOf("conn.setAutoCommit"));
        Assert.assertTrue("the restore of autocommit precedes the return to the pool: " + trace.calls,
                trace.calls.lastIndexOf("conn.setAutoCommit") < trace.calls.indexOf("conn.close"));
        Assert.assertFalse("a read-only stream never commits: " + trace.calls, trace.calls.contains("conn.commit"));
        Assert.assertEquals(1, Collections.frequency(trace.calls, "conn.rollback"));
        assertConnectionReturned(trace);

        // the pool hands the next borrower a writable connection again (HikariCP resets the flag on return)
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO t_ro VALUES (2)");
            try (java.sql.ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM t_ro")) {
                Assert.assertTrue(rows.next());
                Assert.assertEquals("the write through the returned connection landed", 2, rows.getInt(1));
            }
        }
    }

    @Test
    public void aFailingExecuteStillClosesTheStatementAndReturnsTheConnection() throws Exception {
        DataSourceEntity entity = h2Entity(9402L, "dtRecoverExecute");
        JdbcTrace trace = new JdbcTrace();
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = sqlEngine(jobDao, new ScriptedSink(), e -> tracedPool(entity, trace));
        HikariDataSource dataSource = localEngine.loadDataSource(entity);

        // a per-row evaluation error: H2 compiles a statement when it is prepared (an unknown table
        // fails right there, before any statement object exists), this one only once it runs
        try {
            localEngine.streamQuery(h2Spec(dataSource, "SELECT X / (X - X) AS raw_a FROM SYSTEM_RANGE(1, 5)", 100L),
                    new CaptureChannel());
            Assert.fail("expected the statement to fail");
        } catch (SQLException expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("Division by zero"));
        }

        // the failure is the driver's own; the cleanup around it is not optional
        assertInOrder(trace.calls, "conn.prepareStatement", "stmt.execute", "stmt.execute:threw", "stmt.close");
        assertReleased(trace);
    }

    @Test
    public void aStatementTheDriverRejectsWhilePreparingStillReturnsTheConnection() throws Exception {
        DataSourceEntity entity = h2Entity(9411L, "dtRecoverPrepare");
        JdbcTrace trace = new JdbcTrace();
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = sqlEngine(jobDao, new ScriptedSink(), e -> tracedPool(entity, trace));
        HikariDataSource dataSource = localEngine.loadDataSource(entity);

        try {
            localEngine.streamQuery(h2Spec(dataSource, "SELECT n AS raw_a FROM no_such_table", 100L),
                    new CaptureChannel());
            Assert.fail("expected the statement to fail");
        } catch (SQLException expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("NO_SUCH_TABLE"));
        }

        // no statement ever existed, so there is none to close: transaction and connection still are
        Assert.assertEquals(Arrays.asList("conn.setAutoCommit", "conn.prepareStatement", "conn.setAutoCommit", "conn.close"),
                new ArrayList<>(trace.calls));
        assertConnectionReturned(trace);
    }

    @Test
    public void aFailureWhileIteratingClosesTheResultSetToo() throws Exception {
        DataSourceEntity entity = h2Entity(9403L, "dtRecoverIterate");
        JdbcTrace trace = new JdbcTrace();
        trace.failOnNext = 2; // the first row is read, the cursor dies on the second
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = sqlEngine(jobDao, new ScriptedSink(), e -> tracedPool(entity, trace));
        HikariDataSource dataSource = localEngine.loadDataSource(entity);

        try {
            localEngine.streamQuery(h2Spec(dataSource, "SELECT X AS raw_a FROM SYSTEM_RANGE(1, 5)", 100L),
                    new CaptureChannel());
            Assert.fail("expected the iteration to fail");
        } catch (SQLException expected) {
            Assert.assertEquals("cursor lost mid-scan", expected.getMessage());
        }

        // result set first, then the statement it belongs to, then the transaction and the connection
        int cursorDied = indexOfCall(trace.calls, "rs.next:threw");
        Assert.assertEquals("trace " + trace.calls, Arrays.asList("rs.close", "stmt.close"),
                new ArrayList<>(trace.calls.subList(cursorDied + 1, cursorDied + 3)));
        assertReleased(trace);
    }

    @Test
    public void aSinkFailingMidScanReleasesEverythingUpToTheConnection() throws Exception {
        DataSourceEntity entity = h2Entity(9404L, "dtRecoverSink");
        JdbcTrace trace = new JdbcTrace();
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = sqlEngine(jobDao, new ScriptedSink(), e -> tracedPool(entity, trace));
        HikariDataSource dataSource = localEngine.loadDataSource(entity);
        DataTaskJobEngine.ResultChannel refusing = new DataTaskJobEngine.ResultChannel() {
            @Override
            public void start(List<String> columns, List<ColumnMetadata> metadata) {
            }

            @Override
            public boolean batch(List<Object[]> rows) {
                throw new IllegalStateException("delivery refused the batch");
            }
        };

        try {
            // row cap 2: the first batch is also the one the cap is reached on
            localEngine.streamQuery(h2Spec(dataSource, "SELECT X AS raw_a FROM SYSTEM_RANGE(1, 5)", 2L), refusing);
            Assert.fail("expected the sink failure to propagate");
        } catch (IllegalStateException expected) {
            Assert.assertEquals("delivery refused the batch", expected.getMessage());
        }

        Assert.assertTrue("the result set the sink failed on is closed", trace.calls.contains("rs.close"));
        assertReleased(trace);
    }

    /**
     * The cancel of a running job reaches a statement that is blocked in execute(): the lease task
     * sees the flag and cancels the statement from its own thread. H2 stops a cold aggregate within
     * about a millisecond of that call, where the statement on its own needs well over ten seconds
     * (H2 answers the very same statement again on one session almost instantly, which is why the
     * database here is created for this run alone and the statement is executed exactly once).
     */
    @Test
    public void aCancelStopsTheBlockedStatementFromTheLeaseKeeperAndEndsTheJobCanceled() throws Exception {
        final DataSourceEntity entity = h2Entity(9405L, "dtCancelBlocked");
        DataTaskDefEntity def = h2Def(9405L, "SELECT SUM(a.X * b.X * c.X) AS raw_a FROM SYSTEM_RANGE(1, 600) a,"
                + " SYSTEM_RANGE(1, 600) b, SYSTEM_RANGE(1, 600) c", 100L);
        final JdbcTrace trace = new JdbcTrace();
        // the cancel arrives while the statement is blocked, and is seen the way a fresh row read sees it
        final java.util.concurrent.atomic.AtomicBoolean cancelRequested = new java.util.concurrent.atomic.AtomicBoolean();
        final RecordingJobDao jobDao = new RecordingJobDao() {
            @Override
            public DataTaskJobEntity getById(Long id) {
                DataTaskJobEntity row = super.getById(id);
                if (null != row && cancelRequested.get()) {
                    row.setCancelRequested(Boolean.TRUE);
                }
                return row;
            }
        };
        jobDao.current = jobFor(def);
        trace.beforeExecute = () -> cancelRequested.set(true);
        final ScriptedSink sink = new ScriptedSink();
        final DataTaskJobEngine localEngine = sqlEngine(jobDao, sink, e -> tracedPool(entity, trace));

        final long started = System.nanoTime();
        final java.util.concurrent.atomic.AtomicReference<Throwable> runnerFailure =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread runner = new Thread(() -> {
            try {
                localEngine.run(77L);
            } catch (Throwable t) {
                runnerFailure.set(t);
            }
        }, "dt-cancel-runner");
        runner.setDaemon(true);
        runner.start();
        runner.join(TimeUnit.MINUTES.toMillis(3));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;

        Assert.assertFalse("the job did not end within three minutes", runner.isAlive());
        Assert.assertNull(String.valueOf(runnerFailure.get()), runnerFailure.get());
        Assert.assertTrue("cancelled after " + elapsedMs + " ms, far short of the statement's natural duration",
                elapsedMs < 10000L);

        // cancelled once, by the lease keeper, on the statement that was in flight
        Assert.assertTrue("cancelled at least once, status " + jobDao.current.getStatus() + ", message "
                + jobDao.failureMessage + ", elapsed " + elapsedMs + " ms, trace " + trace.calls,
                trace.cancelCalls >= 1);
        Assert.assertEquals(LEASE_KEEPER_THREAD_NAME, trace.cancelThread);
        Assert.assertTrue("the statement had neither returned nor failed when it was cancelled",
                trace.cancelWhileInFlight);
        Assert.assertTrue("the driver ended the statement with a failure of its own", trace.executeThrew);
        Assert.assertFalse(trace.executeReturned);
        Assert.assertTrue("the lease was still renewed alongside the cancel: " + jobDao.leaseRenewals,
                jobDao.leaseRenewals >= 1);

        // and the cancel path releases exactly what the normal path releases, in the same order
        int cancelled = indexOfCall(trace.calls, "stmt.cancel");
        int executeThrew = indexOfCall(trace.calls, "stmt.execute:threw");
        int statementClosed = indexOfCall(trace.calls, "stmt.close");
        int restored = trace.calls.lastIndexOf("conn.setAutoCommit");
        int connectionClosed = indexOfCall(trace.calls, "conn.close");
        Assert.assertTrue(cancelled < executeThrew);
        Assert.assertTrue(executeThrew < statementClosed);
        Assert.assertTrue(statementClosed < restored);
        Assert.assertTrue(restored < connectionClosed);
        Assert.assertEquals(connectionClosed, trace.calls.size() - 1);
        Assert.assertEquals("no connection stays in use", 0, trace.pool.getHikariPoolMXBean().getActiveConnections());

        // the job is CANCELED, not FAILED: the record and the event agree
        Assert.assertEquals(DataTaskStatus.CANCELED, jobDao.current.getStatus());
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataTaskStatus.CANCELED, events.get(0).getStatus());
        Assert.assertNull("nothing was delivered", jobDao.successRows);
        Assert.assertTrue("no delivery session was ever opened", sink.requests.isEmpty());
        Assert.assertTrue(String.valueOf(jobDao.failureMessage), jobDao.failureMessage.toLowerCase().contains("cancel"));
    }

    // ---------------------------------------------------- which literal spelling is inlined

    /** Definition with two #{} parameters, a number and a text, submitted as the given JSON values. */
    private DataTaskJobEntity inliningJob(String sqlText, Map<String, Object> values) {
        DataTaskDefEntity def = definition();
        def.setSqlText(sqlText);
        DataTaskJobEntity job = jobFor(def);
        job.setParamsJson(com.cs.persistence.util.JsonUtils.toJsonString(values));
        return job;
    }

    @Test
    public void inliningWritesThePortableQuoteForEveryEngineButMaxCompute() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.inlineParameters = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("x", 10);
        values.put("name", "O'Reilly");
        jobDao.current = inliningJob("SELECT raw_a, raw_b FROM demo WHERE name = #{name} AND x >= #{x}", values);

        // the datasource of this definition is not a MaxCompute one: the standard inliner applies
        engine(jobDao, sink, mustNotStream()).run(77L);

        Assert.assertEquals("SELECT raw_a, raw_b FROM demo WHERE name = 'O''Reilly' AND x >= 10",
                sink.executed.get(0).getSql());
        Assert.assertTrue(sink.executed.get(0).getSqlParameters().isEmpty());
        Assert.assertTrue(jobDao.successInfoJson.contains("\"parameterInlining\":true"));
    }

    @Test
    public void inliningKeepsTheBackslashEscapesForAMaxComputeDatasource() throws Exception {
        final StubStatementSink sink = new StubStatementSink();
        sink.inlineParameters = true;
        final RecordingJobDao jobDao = new RecordingJobDao();
        // the product type of the definition's datasource is what picks the spelling — nothing else
        dataSourceDao = new RecordingDataSourceDao() {
            @Override
            public DataSourceEntity getById(Long id) {
                DataSourceEntity entity = super.getById(id);
                entity.setType(ProductTypeEnum.ODPS);
                return entity;
            }
        };
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("x", 10);
        values.put("name", "O'Reilly");
        values.put("path", "C:\\dir");
        jobDao.current = inliningJob(
                "SELECT raw_a, raw_b FROM demo WHERE name = #{name} AND path = #{path} AND x >= #{x}", values);

        engine(jobDao, sink, mustNotStream()).run(77L);

        // byte for byte what this path produced before the standard inliner existed
        Assert.assertEquals("SELECT raw_a, raw_b FROM demo WHERE name = 'O\\'Reilly' AND path = 'C:\\\\dir' AND x >= 10", sink.executed.get(0).getSql());
        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
    }

    // ------------------------------------------------ terminal states recorded outside run()

    @Test
    public void announcingATerminalStatePublishesWhatTheRowSays() {
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = engine(jobDao, new StubSink(), mustNotStream());
        DataTaskJobEntity queued = jobFor(definition());
        queued.setTotalRows(0L);

        localEngine.announceTerminal(queued, DataTaskStatus.CANCELED);

        Assert.assertEquals(1, events.size());
        DataTaskEvent event = events.get(0);
        Assert.assertEquals(Long.valueOf(77L), event.getJobId());
        Assert.assertEquals(Long.valueOf(9L), event.getDefId());
        Assert.assertEquals("demo-task", event.getDefName());
        Assert.assertEquals(DataTaskStatus.CANCELED, event.getStatus());
        Assert.assertEquals(0L, event.getTotalRows());
        Assert.assertNull("nothing was delivered by a job that never ran", event.getArtifactUri());
        Assert.assertNull("a queued cancel records no error, and the event says the same", event.getErrorMessage());
        Assert.assertEquals("the sink type comes from the snapshot, as it does for a run", "stub", event.getSinkType());
    }

    @Test
    public void announcingSurvivesARowWithoutAReadableSnapshot() {
        RecordingJobDao jobDao = new RecordingJobDao();
        DataTaskJobEngine localEngine = engine(jobDao, new StubSink(), mustNotStream());

        DataTaskJobEntity noSnapshot = jobFor(definition());
        noSnapshot.setSnapshot(null);
        DataTaskJobEntity badSnapshot = jobFor(definition());
        badSnapshot.setSnapshot("{not json");

        localEngine.announceTerminal(noSnapshot, DataTaskStatus.CANCELED);
        localEngine.announceTerminal(badSnapshot, DataTaskStatus.FAILED);

        // the announcement is a courtesy that must never fail over a field it cannot read
        Assert.assertEquals(2, events.size());
        Assert.assertEquals("", events.get(0).getSinkType());
        Assert.assertEquals("", events.get(1).getSinkType());
        Assert.assertEquals(DataTaskStatus.FAILED, events.get(1).getStatus());
    }

    // ------------------------------------------------ the preview gate at the engine's entry

    private DataSourceEntity previewTable(long id, String db) throws Exception {
        DataSourceEntity entity = h2Entity(id, db);
        h2Exec(entity,
                "CREATE TABLE t_preview (\"raw_a\" VARCHAR(64), \"raw_b\" INT)",
                "INSERT INTO t_preview VALUES ('a1', 1), ('a2', 2), ('a3', 3)");
        return entity;
    }

    /** The raw_b values of t_preview as a later, allowed preview reads them back (aliased to B). */
    private List<Object> storedRawB(DataSourceEntity entity) throws Exception {
        Map<String, Object> view = previewEngine(entity).debugPreview(
                previewDefinition(entity.getId(), "SELECT \"raw_a\", \"raw_b\" FROM t_preview ORDER BY \"raw_b\""),
                Collections.emptyMap(), 10);
        List<Object> values = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) view.get("rows")) {
            values.add(row.get("B"));
        }
        return values;
    }

    private void expectPreviewRefused(DataSourceEntity entity, DataTaskDefEntity def, Map<String, Object> params) {
        try {
            previewEngine(entity).debugPreview(def, params, 10);
            Assert.fail("expected the preview to refuse: " + def.getSqlText());
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        } catch (Exception e) {
            Assert.fail("unexpected " + e);
        }
    }

    @Test
    public void thePreviewRefusesAnUpdateBeforeTheDatasourceIsEvenOpened() throws Exception {
        DataSourceEntity entity = previewTable(9406L, "dtPreviewRefused");

        expectPreviewRefused(entity, previewDefinition(9406L, "UPDATE t_preview SET \"raw_b\" = 99"),
                Collections.emptyMap());

        // the business database was not touched at all: no pool was opened, and the rows are as they were
        Assert.assertFalse("the datasource pool is opened only after the verdict",
                DataSourceUtils.getAllDataSourceIdSet().contains(9406L));
        Assert.assertEquals(Arrays.<Object>asList(1, 2, 3), storedRawB(entity));
    }

    @Test
    public void thePreviewRefusesEveryOtherStatementTypeAndStackedText() throws Exception {
        DataSourceEntity entity = previewTable(9407L, "dtPreviewWrites");
        String[] refused = {
            "DELETE FROM t_preview",
            "INSERT INTO t_preview VALUES ('x', 9)",
            "TRUNCATE TABLE t_preview",
            "DROP TABLE t_preview",
            "CREATE TABLE z (a INT)",
            "select 1; delete from t_preview",
            "select * from t_preview; -- nothing to see\n drop table t_preview",
            "select 'never closed",
        };
        for (String sql : refused) {
            expectPreviewRefused(entity, previewDefinition(9407L, sql), Collections.emptyMap());
        }

        // nothing of the business database changed through any of them
        Assert.assertEquals(Arrays.<Object>asList(1, 2, 3), storedRawB(entity));
    }

    @Test
    public void thePreviewLetsReadQueriesThroughInEveryAcceptedShape() throws Exception {
        DataSourceEntity entity = previewTable(9408L, "dtPreviewQueries");
        String[] accepted = {
            "SELECT \"raw_b\" FROM t_preview ORDER BY \"raw_b\"",
            "SeLeCt \"raw_b\" FROM t_preview",
            "WITH a AS (SELECT \"raw_b\" FROM t_preview) SELECT \"raw_b\" FROM a ORDER BY 1",
            "-- header\n/* and a block */ SELECT \"raw_b\" FROM t_preview ORDER BY \"raw_b\"",
            "(SELECT \"raw_b\" FROM t_preview ORDER BY \"raw_b\")",
            "SELECT 'a;b' AS \"raw_b\" FROM t_preview; -- a trailing semicolon and comment are fine",
        };
        for (String sql : accepted) {
            Map<String, Object> view = previewEngine(entity).debugPreview(
                    previewDefinition(9408L, sql), Collections.emptyMap(), 10);
            Assert.assertEquals("statement: " + sql, Boolean.FALSE, view.get("truncated"));
            Assert.assertEquals("statement: " + sql, 3L, view.get("totalPreviewed"));
        }
    }

    @Test
    public void thePreviewJudgesTheStatementAsRenderedNotAsAuthored() throws Exception {
        DataSourceEntity entity = previewTable(9409L, "dtPreviewRendered");
        // the authored text is a bare dollar substitution: only what it renders to can be judged
        DataTaskDefEntity injected = previewDefinition(9409L, "$" + "{stmt}");
        injected.setDollarAllowed(Boolean.TRUE);
        Map<String, Object> params = new HashMap<>();
        params.put("stmt", "UPDATE t_preview SET \"raw_b\" = 99");

        expectPreviewRefused(entity, injected, params);
        Assert.assertEquals(Arrays.<Object>asList(1, 2, 3), storedRawB(entity));

        // the same definition renders a query, and then it previews like any other
        DataTaskDefEntity stacked = previewDefinition(9409L, "SELECT 1 AS \"raw_b\"; " + "$" + "{more}");
        stacked.setDollarAllowed(Boolean.TRUE);
        Map<String, Object> tail = new HashMap<>();
        tail.put("more", "delete from t_preview");
        expectPreviewRefused(entity, stacked, tail);
    }

    /**
     * The gate is the preview's alone: a real run of the very definition the preview refuses still
     * executes its statement and commits it, with the affected count on the record.
     */
    @Test
    public void aRealRunStillExecutesAndCommitsNonQueryStatements() throws Exception {
        DataSourceEntity entity = previewTable(9410L, "dtRunNonQuery");
        final RecordingJobDao jobDao = new RecordingJobDao();
        jobDao.current = jobFor(h2Def(9410L, "UPDATE t_preview SET \"raw_b\" = 99", 100L));

        realSqlEngine(jobDao, new ScriptedSink(), entity).run(77L);

        Assert.assertEquals(DataTaskStatus.SUCCESS, events.get(0).getStatus());
        Assert.assertTrue(jobDao.successInfoJson.contains("\"updateCount\":3"));
        Assert.assertEquals(Long.valueOf(0L), jobDao.successRows);
        // committed by the run, and visible to the next connection
        Assert.assertEquals(Arrays.<Object>asList(99, 99, 99), storedRawB(entity));
    }
}
