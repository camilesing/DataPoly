// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.CellDecorator;
import com.cs.common.datatask.ColumnMetadata;
import com.cs.common.datatask.DataTaskSink;
import com.cs.common.datatask.DataTaskStatementRequest;
import com.cs.common.datatask.DataTaskStatementSink;
import com.cs.common.datatask.SinkOutcome;
import com.cs.common.datatask.SinkRequest;
import com.cs.common.datatask.SinkSession;
import com.cs.common.dto.BaseParam;
import com.cs.common.dto.ItemParam;
import com.cs.common.enums.DataTaskStatus;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.util.LambdaUtils;
import com.cs.core.driver.DriverLoadService;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.dao.DataTaskJobDao;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.entity.DataTaskDefEntity;
import com.cs.persistence.entity.DataTaskJobEntity;
import com.cs.persistence.util.JsonUtils;
import com.cs.template.SqlLiteralInliner;
import com.cs.template.SqlMeta;
import com.cs.template.XmlSqlTemplate;
import com.cs.core.util.DataSourceUtils;
import com.zaxxer.hikari.HikariDataSource;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.io.File;
import java.sql.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongConsumer;

/**
 * Executes claimed data task jobs against the definition snapshot stored on the job
 * record: loads the datasource through the same pool/driver infrastructure used by
 * synchronous API execution, renders the SQL template, streams rows in bounded
 * batches through the reshaping plan into the delivery provider session, refreshes
 * progress/lease while scanning and finalizes the job row together with a Spring
 * {@link DataTaskEvent} carrying the terminal state.
 *
 * <p>A sink that claims the definition as a
 * {@link DataTaskStatementSink statement sink} (server-side exports such as MaxCompute
 * {@code UNLOAD}) bypasses the row pipeline entirely: the statement is handed over, the
 * lease is refreshed from a background keeper while it blocks, and the returned outcome
 * is recorded on the job like any other artifact.</p>
 */
@Slf4j
@Service
public class DataTaskJobEngine {

    private static final int WRITE_BATCH_ROWS = 1000;
    private static final int MESSAGE_LIMIT = 2000;

    private static final com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>> PARAMS_TYPE =
            new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
            };

    @Resource
    private DataTaskJobDao dataTaskJobDao;
    @Resource
    private DataSourceDao dataSourceDao;
    @Resource
    private DriverLoadService driverLoadService;
    @Resource
    private DataTaskSinkRegistry sinkRegistry;

    @Setter
    @Autowired(required = false)
    private List<CellDecorator> cellDecorators = Collections.emptyList();

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    @Value("${datapoly.data-task.lease-seconds:600}")
    private int leaseSeconds;
    @Value("${datapoly.data-task.flush-interval-ms:5000}")
    private long flushIntervalMs;
    @Value("${datapoly.data-task.fetch-size:1000}")
    private int fetchSize;
    @Value("${datapoly.data-task.query-timeout-seconds:1800}")
    private int queryTimeoutSeconds;
    @Value("${datapoly.data-task.max-rows-default:1000000}")
    private long maxRowsDefault;

    /** Lazily started daemon keeping delegated statements' leases alive; see {@link #runDelegatedStatement}. */
    private volatile ScheduledExecutorService leaseKeeper;

    /** Claim exactly one PENDING job for this worker; null once the queue is drained. */
    public Long claimNext(String workerAddr) {
        long now = System.currentTimeMillis();
        List<Long> ids = dataTaskJobDao.claimPending(1, workerAddr,
                new Timestamp(now), new Timestamp(now + leaseSeconds * 1000L));
        return ids.isEmpty() ? null : ids.get(0);
    }

    /**
     * Reaper entry-point for jobs whose worker vanished; safe from any host instance. Every job it
     * really reaped gets its FAILED event — like a job that failed on a worker — so a listener is told
     * about the terminal state instead of having to reconcile the table. The per-job flip is what makes
     * the announcement exact: two reapers never both reap, and so never both announce, one job.
     */
    public void reapLost(String message) {
        List<DataTaskJobEntity> reaped = dataTaskJobDao.reapExpiredReturning(message);
        if (reaped.isEmpty()) {
            return;
        }
        log.warn("Reaped {} expired-lease data task jobs", reaped.size());
        for (DataTaskJobEntity job : reaped) {
            announceTerminal(job, DataTaskStatus.FAILED);
        }
    }

    /**
     * Announces a terminal state that was recorded outside {@link #run} — a queued job cancelled before
     * any worker picked it up — through the one publisher every terminal path uses, so a listener is
     * told about it instead of having to reconcile the table. The row is already final when this is
     * called: the event repeats what is stored, the same fields {@link #run} fills from its own record.
     *
     * <p>It is published on the node that wrote the row, which for a queued cancel is the manager: a
     * listener deployed on the executors alone does not receive it.</p>
     */
    public void announceTerminal(DataTaskJobEntity job, DataTaskStatus status) {
        publish(new DataTaskEvent(job.getId(), job.getDefId(), job.getDefName(), status,
                null == job.getTotalRows() ? 0L : job.getTotalRows(), job.getArtifactUri(),
                job.getErrorMessage(), snapshotSinkType(job.getSnapshot())));
    }

    /**
     * Datasource acquisition seam (shared pooled infrastructure from API execution);
     * overridable in tests to hand back an unconnected pool instance.
     */
    protected HikariDataSource loadDataSource(DataSourceEntity dsEntity) {
        File driverPath = driverLoadService.getVersionDriverFile(dsEntity.getType(), dsEntity.getVersion());
        return DataSourceUtils.getHikariDataSource(dsEntity, driverPath.getAbsolutePath());
    }

    /**
     * Runs one statement a {@link DataTaskStatementSink} claimed, refreshing the job lease
     * while it blocks: a server-side export routinely outlives the lease window, and the
     * reaper would otherwise fail a perfectly healthy job. Progress is not reported here —
     * the engine only sees the terminal outcome.
     */
    private SinkOutcome runDelegatedStatement(DataTaskStatementSink sink, DataTaskStatementRequest request,
                                              Long jobId) throws Exception {
        long intervalMs = Math.max(1000L, leaseSeconds * 1000L / 3);
        ScheduledFuture<?> lease = leaseKeeper().scheduleAtFixedRate(() -> refreshLease(jobId),
                intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        try {
            return sink.executeStatement(request);
        } finally {
            lease.cancel(false);
        }
    }

    private void refreshLease(Long jobId) {
        try {
            if (!dataTaskJobDao.heartbeat(jobId, 0L,
                    new Timestamp(System.currentTimeMillis() + leaseSeconds * 1000L))) {
                log.warn("Data task job {} is no longer RUNNING; the delegated statement is left to finish", jobId);
            }
        } catch (Exception e) {
            log.warn("Failed to refresh the lease of data task job {}: {}", jobId, e.getMessage());
        }
    }

    /**
     * Extends the lease of a row-pipeline job without touching its row count: the pipeline reports
     * progress itself, once per batch, and this only covers the time between those ticks.
     */
    private void renewLease(Long jobId) {
        try {
            if (!dataTaskJobDao.renewLease(jobId,
                    new Timestamp(System.currentTimeMillis() + leaseSeconds * 1000L))) {
                log.warn("Data task job {} is no longer RUNNING; the row pipeline notices on its next tick", jobId);
            }
        } catch (Exception e) {
            log.warn("Failed to renew the lease of data task job {}: {}", jobId, e.getMessage());
        }
    }

    private ScheduledExecutorService leaseKeeper() {
        ScheduledExecutorService keeper = leaseKeeper;
        if (null == keeper) {
            synchronized (this) {
                keeper = leaseKeeper;
                if (null == keeper) {
                    keeper = Executors.newSingleThreadScheduledExecutor(runnable -> {
                        Thread thread = new Thread(runnable, "data-task-lease-keeper");
                        thread.setDaemon(true);
                        return thread;
                    });
                    leaseKeeper = keeper;
                }
            }
        }
        return keeper;
    }

    @PreDestroy
    void shutdownLeaseKeeper() {
        ScheduledExecutorService keeper = leaseKeeper;
        if (null != keeper) {
            keeper.shutdownNow();
        }
    }

    /** Cooperative-cancel predicate shared by the row pipeline and delegated statements. */
    private boolean isJobCancelled(Long jobId) {
        DataTaskJobEntity current = dataTaskJobDao.getById(jobId);
        return null == current || !Objects.equals(current.getStatus(), DataTaskStatus.RUNNING)
                || Boolean.TRUE.equals(current.getCancelRequested());
    }

    public void run(Long jobId) {
        DataTaskJobEntity job = dataTaskJobDao.getById(jobId);
        if (null == job) {
            log.warn("Data task job {} disappeared before execution", jobId);
            return;
        }
        long delivered = 0L;
        SinkSession session = null;
        SessionChannel channel = null;
        DataTaskStatus terminal;
        String artifactUri = null;
        String failureMessage = null;
        String sinkType = null;
        Map<String, Object> artifactInfo = new LinkedHashMap<>();
        try {
            if (!isRunning(jobId)) {
                return; // canceled or reaped between claim and pickup
            }
            DataTaskDefEntity snapshot = normalize(parseSnapshot(job.getSnapshot()));
            sinkType = StringUtils.defaultString(snapshot.getSinkType());
            artifactInfo.put("sinkType", sinkType);

            DataSourceEntity dsEntity = dataSourceDao.getById(snapshot.getDatasourceId());
            if (null == dsEntity) {
                throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                        "common.datasource.not.found", snapshot.getDatasourceId());
            }
            HikariDataSource dataSource = loadDataSource(dsEntity);

            Map<String, Object> params = StringUtils.isBlank(job.getParamsJson())
                    ? Collections.emptyMap()
                    : JsonUtils.toBeanType(job.getParamsJson(), PARAMS_TYPE);
            XmlSqlTemplate template = new XmlSqlTemplate(snapshot.getSqlText());
            SqlMeta sqlMeta = template.process(params, Boolean.TRUE.equals(snapshot.getDollarAllowed()));

            Optional<DataTaskSink> sinkHolder = sinkRegistry.get(snapshot.getSinkType());
            if (!sinkHolder.isPresent()) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "datatask.sink.unknown", snapshot.getSinkType());
            }

            DataTaskSink resolved = sinkHolder.get();
            boolean delegated = false;
            if (resolved instanceof DataTaskStatementSink) {
                // server-side delivery: the sink runs the statement itself (the data never
                // travels through this process), so the row pipeline stays out of the way
                DataTaskStatementSink statementSink = (DataTaskStatementSink) resolved;
                DataTaskStatementRequest statementRequest = statementRequest(job, jobId, snapshot,
                        dsEntity, dataSource, sqlMeta, params);
                boolean claimed = statementSink.handlesStatement(statementRequest);
                if (claimed && statementSink.requiresInlinedParameters() && !sqlMeta.getParameter().isEmpty()) {
                    // the engine behind this sink takes no bind parameters: hand the same statement
                    // over with every #{} rendered as a literal, then let the sink judge again what
                    // it would actually execute (declining puts the definition back on the row
                    // pipeline, which still needs the bound rendering above)
                    SqlMeta inlined = template.processInlined(params,
                            Boolean.TRUE.equals(snapshot.getDollarAllowed()),
                            literalInliner(dsEntity.getType()));
                    DataTaskStatementRequest inlinedRequest = statementRequest(job, jobId, snapshot,
                            dsEntity, dataSource, inlined, params);
                    if (statementSink.handlesStatement(inlinedRequest)) {
                        statementRequest = inlinedRequest;
                        artifactInfo.put("parameterInlining", Boolean.TRUE);
                    } else {
                        claimed = false;
                    }
                }
                if (claimed) {
                    delegated = true;
                    SinkOutcome outcome = runDelegatedStatement(statementSink, statementRequest, jobId);
                    artifactInfo.put("statementDelegated", Boolean.TRUE);
                    if (null != outcome) {
                        artifactUri = outcome.getArtifactUri();
                        if (null != outcome.getInfo()) {
                            artifactInfo.putAll(outcome.getInfo());
                        }
                    }
                    if (isRunningAndCancelled(jobId)) {
                        // an accepted server-side export cannot be stopped: the payload is
                        // already in the target store, so the artifact is kept and the late
                        // cancel is recorded rather than dropped
                        artifactInfo.put("cancelRequested", Boolean.TRUE);
                    }
                }
            }

            if (!delegated) {
                channel = new SessionChannel(jobId, snapshot, resolved, job);
                StreamSpec streamSpec = StreamSpec.builder()
                        .dataSource(dataSource)
                        .product(dsEntity.getType())
                        .sqlMeta(sqlMeta)
                        .naming(null == snapshot.getNamingStrategy()
                                ? NamingStrategyEnum.CAMEL_CASE : snapshot.getNamingStrategy())
                        .cancelSupplier(channel::isJobCancelled)
                        .rowLimit(effectiveMaxRows(snapshot.getMaxRows()))
                    .flushIntervalMs(flushIntervalMs)
                    .fetchSize(fetchSize)
                    .timeoutSeconds(queryTimeoutSeconds)
                    .progress(rows -> onProgress(jobId, rows))
                    .leaseRefresher(() -> renewLease(jobId))
                    .leaseIntervalMs(Math.max(1000L, leaseSeconds * 1000L / 3))
                    .build();

                StreamResult result = streamQuery(streamSpec, channel);
                delivered = result.getRows();
                session = channel.session();
                artifactInfo.put("sinkStopped", channel.isSinkAskedStop());

                if (!result.isRowset()) {
                    artifactInfo.put("updateCount", result.getUpdateCount());
                } else {
                    SinkOutcome outcome = session.complete();
                    session = null; // ownership moved into complete(); nothing left to abort
                    if (null != outcome) {
                        artifactUri = outcome.getArtifactUri();
                        if (null != outcome.getInfo()) {
                            artifactInfo.putAll(outcome.getInfo());
                        }
                    }
                    artifactInfo.put("truncated", result.isTruncated());
                    artifactInfo.put("deliveredRows", delivered);
                }
            }
            terminal = agreedTerminal(jobId, DataTaskStatus.SUCCESS, dataTaskJobDao.finishSuccess(jobId,
                    delivered, artifactUri, JsonUtils.toJsonString(artifactInfo), now()));
        } catch (Throwable t) {
            SinkSession open = session;
            if (null == open && null != channel) {
                // an exception between session open and normal completion must not leak resources
                open = channel.session();
            }
            if (null != open) {
                try {
                    open.abort(t);
                } catch (Throwable abortFailure) {
                    // abort is best-effort cleanup written by an extension: letting it escape would
                    // skip the terminal state below, leaving the job RUNNING until the lease reaper
                    // rewrites it and dropping the real reason
                    log.warn("Data task job {} sink abort failed: {}", jobId, abortFailure.getMessage(), abortFailure);
                }
            }
            // read only after the abort above: a failing lookup must never be what keeps a session open
            boolean cancelled = t instanceof CancelledException || isRunningAndCancelled(jobId);
            if (!cancelled) {
                log.error("Data task job {} failed", jobId, t);
            } else if (!(t instanceof CancelledException)) {
                // the driver stopped a statement the lease keeper cancelled: expected, not a failure,
                // and the reason of the stop is what gets recorded on the job
                log.info("Data task job {} ended CANCELED after a cooperative cancel: {}", jobId, t.getMessage());
            }
            terminal = cancelled ? DataTaskStatus.CANCELED : DataTaskStatus.FAILED;
            failureMessage = null == t.getMessage() ? t.getClass().getSimpleName() : t.getMessage();
            // the record must reach the same terminal state as the event published below it
            terminal = agreedTerminal(jobId, terminal, cancelled
                    ? dataTaskJobDao.finishCanceled(jobId, truncate(failureMessage), delivered, now())
                    : dataTaskJobDao.finishFailure(jobId, truncate(failureMessage), delivered, now()));
            artifactUri = null;
        }
        publish(new DataTaskEvent(jobId, job.getDefId(), job.getDefName(), terminal,
                delivered, artifactUri, failureMessage, sinkType));
    }

    /**
     * Builds one statement request from a rendering; rebuilt after parameter inlining so the
     * sink is consulted about the exact statement it would execute.
     */
    private DataTaskStatementRequest statementRequest(DataTaskJobEntity job, Long jobId, DataTaskDefEntity snapshot,
                                                      DataSourceEntity dsEntity, HikariDataSource dataSource,
                                                      SqlMeta sqlMeta, Map<String, Object> params) {
        return DataTaskStatementRequest.builder()
                .jobId(jobId)
                .taskName(job.getDefName())
                .sinkType(snapshot.getSinkType())
                .sinkConfig(snapshot.getSinkConfig())
                .sql(sqlMeta.getSql())
                .sqlParameters(sqlMeta.getParameter())
                .query(sqlMeta.isQuerySQL())
                .params(params)
                .datasourceId(dsEntity.getId())
                .product(dsEntity.getType())
                .dataSource(dataSource)
                .submittedBy(job.getSubmittedBy())
                .cancelled(() -> isJobCancelled(jobId))
                .build();
    }

    /**
     * How an inlined {@code #{}} value is spelled, by the product type of the definition's datasource
     * (the same type the row pipeline's spec is built with): MaxCompute reads backslashes as escapes
     * and keeps that spelling, every other engine gets the portable one — a quote doubled, a backslash
     * left alone — which is the only form PostgreSQL, Oracle and DB2 parse.
     */
    private static SqlLiteralInliner literalInliner(ProductTypeEnum product) {
        return ProductTypeEnum.ODPS == product ? new SqlLiteralInliner.MaxCompute() : new SqlLiteralInliner();
    }

    /**
     * Manager-side synchronous preview: no job record, no sink involvement — and no write either: only
     * a single read-only query gets through {@link DataTaskPreviewGuard}, before the datasource pool is
     * even opened.
     */
    public Map<String, Object> debugPreview(DataTaskDefEntity def, Map<String, Object> boundParams, int limit)
            throws Exception {
        DataSourceEntity dsEntity = dataSourceDao.getById(def.getDatasourceId());
        if (null == dsEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "common.datasource.not.found", def.getDatasourceId());
        }

        // judged as rendered: the dynamic tags and ${} decide what the statement actually starts with
        XmlSqlTemplate template = new XmlSqlTemplate(def.getSqlText());
        SqlMeta sqlMeta = template.process(boundParams, Boolean.TRUE.equals(def.getDollarAllowed()));
        DataTaskPreviewGuard.requireReadOnlyQuery(sqlMeta.getSql());
        log.info("ExecuteSQL [data task preview {}]:{}\n{}", def.getName(), sqlMeta.getSql(), sqlMeta.getParameter());

        File driverPath = driverLoadService.getVersionDriverFile(dsEntity.getType(), dsEntity.getVersion());
        HikariDataSource dataSource = DataSourceUtils.getHikariDataSource(dsEntity, driverPath.getAbsolutePath());

        PreviewChannel channel = new PreviewChannel(def);
        StreamSpec spec = StreamSpec.builder()
                .dataSource(dataSource)
                .product(dsEntity.getType())
                .sqlMeta(sqlMeta)
                .naming(null == def.getNamingStrategy()
                        ? NamingStrategyEnum.CAMEL_CASE : def.getNamingStrategy())
                .cancelSupplier(() -> false)
                .rowLimit(Math.max(1, limit))
                .flushIntervalMs(flushIntervalMs)
                .fetchSize(Math.min(fetchSize, 200))
                .timeoutSeconds(queryTimeoutSeconds)
                .progress(null)
                .readOnly(true)
                .build();
        StreamResult result = streamQuery(spec, channel);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("columns", channel.outputColumns());
        view.put("rows", channel.rowsView());
        view.put("totalPreviewed", result.isRowset() ? result.getRows() : 0L);
        view.put("updateCount", result.isRowset() ? null : result.getUpdateCount());
        view.put("truncated", result.isRowset() && result.isTruncated());
        return view;
    }

    // ------------------------------------------------------------------ streaming

    /**
     * Drives one rendered statement and feeds rows to the two-phase channel: start()
     * receives naming-strategy-converted labels once, then positional value arrays in
     * bounded batches. Non-row statements short-circuit with update-count results.
     *
     * <p>While the driver blocks in {@code execute()} or {@code next()} the streaming thread cannot
     * notice a cancel, so the statement in flight is published to the periodic lease task, which
     * cancels it from its own thread once the cancel flag is set (see {@link #keepAlive}).</p>
     */
    protected StreamResult streamQuery(StreamSpec spec, ResultChannel channel) throws Exception {
        Connection connection = spec.getDataSource().getConnection();
        boolean autoCommitChanged = false;
        // The lease must not depend on rows arriving: a statement may block longer than the whole lease
        // window before its first batch (or hold fewer rows than one), and the reaper would then fail a
        // perfectly healthy job as "executor lost". The row pipeline's own ticks report progress on top.
        // The same periodic task is the only other thread this engine has on the job, so it also carries
        // a cooperative cancel to the statement the streaming thread is blocked on.
        AtomicReference<Statement> inFlight = new AtomicReference<>();
        ScheduledFuture<?> lease = null == spec.getLeaseRefresher() ? null
                : leaseKeeper().scheduleAtFixedRate(() -> keepAlive(spec, inFlight),
                        spec.getLeaseIntervalMs(), spec.getLeaseIntervalMs(), TimeUnit.MILLISECONDS);
        try {
            Consumer<Connection> executeBeforeQuery = spec.getProduct().getContext().getExecuteBeforeQuery();
            LambdaUtils.ifDo(null != executeBeforeQuery, () -> executeBeforeQuery.accept(connection));

            if (spec.isReadOnly()) {
                // Before the transaction opens: pgjdbc begins it as READ ONLY only when the flag is
                // already set, Connector/J switches the session. Drivers without the notion refuse the
                // call or ignore it; the rollback below is what covers them.
                try {
                    connection.setReadOnly(true);
                } catch (SQLException e) {
                    log.debug("Datasource driver does not support setReadOnly: {}", e.getMessage());
                }
            }

            // PostgreSQL-family drivers (including Hologres) ignore the ResultSet fetch
            // size while autocommit is on and buffer the whole result set in heap. Move
            // the single statement into an explicit transaction so setFetchSize below
            // bounds every network fetch to that many rows.
            if (connection.getAutoCommit()) {
                connection.setAutoCommit(false);
                autoCommitChanged = true;
            }

            PreparedStatement statement = connection.prepareStatement(spec.getSqlMeta().getSql());
            // published from here until the finally below: the first blocking call on it comes next
            inFlight.set(statement);
            try {
                statement.setQueryTimeout(spec.getTimeoutSeconds());
                statement.setFetchSize(isMySqlConnection(connection) ? Integer.MIN_VALUE : spec.getFetchSize());
                List<Object> paramValues = spec.getSqlMeta().getParameter();
                for (int i = 1; i <= paramValues.size(); i++) {
                    statement.setObject(i, paramValues.get(i - 1));
                }
                boolean hasResult = statement.execute();
                if (!hasResult) {
                    if (spec.isReadOnly()) {
                        // nothing a preview ran may be kept, whatever the driver made of the flag
                        connection.rollback();
                        return StreamResult.update(statement.getUpdateCount());
                    }
                    // DML ran outside autocommit: commit it, otherwise handing the
                    // connection back rolls the transaction (and the rows) away.
                    connection.commit();
                    return StreamResult.update(statement.getUpdateCount());
                }
                return drainResultSet(statement.getResultSet(), spec, channel);
            } finally {
                // withdrawn before the close: a cancel landing after it would reach whatever the pool
                // has made of the statement in the meantime
                inFlight.set(null);
                statement.close();
            }
        } finally {
            if (null != lease) {
                lease.cancel(false);
            }
            if (spec.isReadOnly()) {
                try {
                    // pgjdbc commits an open transaction when autocommit is switched back on: a preview
                    // undoes it first, so restoring autocommit cannot keep anything it ran
                    connection.rollback();
                } catch (SQLException e) {
                    // the connection is about to be closed; nothing left to salvage
                }
            }
            if (autoCommitChanged) {
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException e) {
                    // the connection is about to be closed; nothing left to salvage
                }
            }
            connection.close();
        }
    }

    /**
     * One tick of the periodic task of the row pipeline: the cancel flag first, then the lease. The
     * cancel check is guarded on its own because an exception escaping a scheduled task silences every
     * later tick — the lease would then expire unnoticed and the reaper would fail a job that is merely
     * slow.
     */
    private void keepAlive(StreamSpec spec, AtomicReference<Statement> inFlight) {
        try {
            cancelInFlightStatement(spec, inFlight);
        } catch (Throwable t) {
            log.warn("Cancel check of a data task statement failed, lease renewal continues: {}", t.getMessage());
        }
        spec.getLeaseRefresher().run();
    }

    /**
     * Asks the driver to stop the statement the streaming thread is blocked on, for the same predicate
     * the batch boundary uses. Best effort by design: a driver without a working {@code cancel()} throws
     * or closes the connection, and neither fails the job here — the cancel is then noticed at the next
     * batch boundary, or through the failure the closed connection causes, which {@link #run} records
     * as CANCELED because the flag is set. Attempted again on every tick while the flag stays set: a
     * cancel that lands before the driver started the statement is a no-op for most drivers.
     */
    private void cancelInFlightStatement(StreamSpec spec, AtomicReference<Statement> inFlight) {
        if (!spec.getCancelSupplier().getAsBoolean()) {
            return;
        }
        Statement statement = inFlight.get();
        if (null == statement) {
            return;
        }
        try {
            statement.cancel();
        } catch (Throwable t) {
            log.warn("Data task statement did not accept a cooperative cancel ({}); it is honored at the"
                    + " next batch boundary or by the statement timeout", t.getMessage());
        }
    }

    private StreamResult drainResultSet(ResultSet rs, StreamSpec spec, ResultChannel channel) throws Exception {
        try {
            ResultSetMetaData meta = rs.getMetaData();
            int columnCount = meta.getColumnCount();
            Function<String, String> converter =
                    Objects.isNull(spec.getNaming()) ? Function.identity() : spec.getNaming().getFunction();
            List<String> columns = new ArrayList<>(columnCount);
            List<ColumnMetadata> metadata = new ArrayList<>(columnCount);
            for (int i = 1; i <= columnCount; i++) {
                columns.add(converter.apply(meta.getColumnLabel(i)));
                metadata.add(readColumnMetadata(meta, i));
            }
            channel.start(columns, metadata);

            List<Object[]> buffer = new ArrayList<>(WRITE_BATCH_ROWS);
            long total = 0L;
            boolean truncated = false;
            boolean stoppedByChannel = false;
            boolean reachedEnd = false;
            long lastFlush = System.currentTimeMillis();
            while (!reachedEnd && !stoppedByChannel && !truncated) {
                if (!rs.next()) {
                    reachedEnd = true;
                    break;
                }
                buffer.add(readCells(rs, columnCount));
                total++;
                boolean capHit = total >= spec.getRowLimit();
                if (buffer.size() >= WRITE_BATCH_ROWS || capHit) {
                    if (!channel.batch(buffer)) {
                        stoppedByChannel = true;
                        break;
                    }
                    buffer.clear();
                    lastFlush = tickProgress(spec, total, lastFlush);
                    if (capHit) {
                        // one extra scan decides whether the cap actually cut data off
                        if (rs.next()) {
                            truncated = true;
                        } else {
                            reachedEnd = true;
                        }
                        break;
                    }
                }
            }
            if (!stoppedByChannel && !truncated && !buffer.isEmpty()) {
                // trailing partial batch smaller than WRITE_BATCH_ROWS: this also fires
                // when the result set ends normally, otherwise the final rows < batch
                // size are silently dropped from the delivery
                if (channel.batch(buffer)) {
                    tickProgress(spec, total, lastFlush);
                }
                buffer.clear();
            }
            return StreamResult.rows(total, truncated);
        } finally {
            rs.close();
        }
    }

    private long tickProgress(StreamSpec spec, long total, long lastFlush) throws Exception {
        if (spec.getCancelSupplier().getAsBoolean()) {
            throw new CancelledException();
        }
        long now = System.currentTimeMillis();
        if (now - lastFlush >= spec.getFlushIntervalMs()) {
            if (null != spec.getProgress()) {
                spec.getProgress().accept(total);
            }
            return now;
        }
        return lastFlush;
    }

    private Object[] readCells(ResultSet rs, int columnCount) throws SQLException {
        Object[] cells = new Object[columnCount];
        for (int i = 0; i < columnCount; i++) {
            try {
                Object value = rs.getObject(i + 1);
                if (value instanceof java.sql.Clob) {
                    value = convertClob((java.sql.Clob) value);
                } else if (value instanceof java.sql.Blob) {
                    value = convertBlob((java.sql.Blob) value);
                } else if (value instanceof java.sql.Array) {
                    value = convertArray((java.sql.Array) value);
                } else if (value instanceof java.sql.Struct) {
                    value = convertStruct((java.sql.Struct) value);
                }
                cells[i] = value;
            } catch (SQLException se) {
                log.warn("Failed to call jdbc ResultSet::getObject(): {}", se.getMessage(), se);
                cells[i] = null;
            }
        }
        return cells;
    }

    private static ColumnMetadata readColumnMetadata(ResultSetMetaData meta, int column) {
        Integer jdbcType = null;
        String className = null;
        try {
            jdbcType = meta.getColumnType(column);
        } catch (SQLException ignore) {
            // driver-dependent metadata access may throw; the slot stays null instead of failing the job
        }
        try {
            className = meta.getColumnClassName(column);
        } catch (SQLException ignore) {
        }
        return ColumnMetadata.builder().jdbcType(jdbcType).className(className).build();
    }

    // ------------------------------------------------------------- collaborators

    public interface ResultChannel {
        void start(List<String> columns, List<ColumnMetadata> metadata) throws Exception;

        /** @return false to ask the reader to stop (sink request, capacity, cancellation) */
        boolean batch(List<Object[]> rows) throws Exception;
    }

    public static class CancelledException extends RuntimeException {
        public CancelledException() {
            super("data task cancelled");
        }
    }

    @Getter
    public static class StreamResult {
        private final boolean rowset;
        private final long rows;
        private final boolean truncated;
        private final int updateCount;

        private StreamResult(boolean rowset, long rows, boolean truncated, int updateCount) {
            this.rowset = rowset;
            this.rows = rows;
            this.truncated = truncated;
            this.updateCount = updateCount;
        }

        static StreamResult rows(long rows, boolean truncated) {
            return new StreamResult(true, rows, truncated, 0);
        }

        static StreamResult update(int updateCount) {
            return new StreamResult(false, 0, false, updateCount);
        }
    }

    @Builder
    @Getter
    public static class StreamSpec {
        private final HikariDataSource dataSource;
        private final ProductTypeEnum product;
        private final SqlMeta sqlMeta;
        private final NamingStrategyEnum naming;
        private final BooleanSupplier cancelSupplier;
        private final long rowLimit;
        private final long flushIntervalMs;
        private final int fetchSize;
        private final int timeoutSeconds;
        /** coarse progress callback; null for synchronous previews */
        private final LongConsumer progress;
        /**
         * Keeps the job lease alive while the statement runs, independently of row flow; null for
         * synchronous previews, which also switches off the cancel check riding on the same task.
         */
        private final Runnable leaseRefresher;
        private final long leaseIntervalMs;
        /**
         * The synchronous preview: the connection is asked for a read-only transaction and nothing it
         * ran is kept. The guard admits SELECT and WITH only; this is the driver-side second line behind
         * it (a data-modifying CTE on PostgreSQL, an executable comment on MySQL) and the rollback in
         * front of the pool for drivers that take the flag as a hint only.
         */
        @Builder.Default
        private final boolean readOnly = false;
    }

    private class SessionChannel implements ResultChannel {
        private final Long jobId;
        private final DataTaskDefEntity spec;
        private final DataTaskSink sink;
        private final DataTaskJobEntity job;
        private volatile DataTaskOutputPlan plan;
        private volatile SinkSession sessionRef;
        private volatile boolean sinkAskedStop;

        SessionChannel(Long jobId, DataTaskDefEntity spec, DataTaskSink sink, DataTaskJobEntity job) {
            this.jobId = jobId;
            this.spec = spec;
            this.sink = sink;
            this.job = job;
        }

        SinkSession session() {
            return sessionRef;
        }

        boolean isSinkAskedStop() {
            return sinkAskedStop;
        }

        boolean isJobCancelled() {
            return DataTaskJobEngine.this.isJobCancelled(jobId);
        }

        @Override
        public void start(List<String> columns, List<ColumnMetadata> metadata) throws Exception {
            plan = buildPlan(spec, columns);
            SinkRequest request = SinkRequest.builder()
                    .jobId(jobId)
                    .taskName(job.getDefName())
                    .sinkType(spec.getSinkType())
                    .sinkConfig(spec.getSinkConfig())
                    .columns(new ArrayList<>(plan.getOutputColumns()))
                    .columnMetadata(new ArrayList<>(plan.select(metadata)))
                    .outputFormats(spec.getResponseFormat())
                    .submittedBy(job.getSubmittedBy())
                    .build();
            sessionRef = sink.openSession(request);
        }

        @Override
        public boolean batch(List<Object[]> rows) throws Exception {
            if (null == plan || null == sessionRef) {
                return false;
            }
            List<List<Object>> shaped = new ArrayList<>(rows.size());
            for (Object[] raw : rows) {
                shaped.add(Arrays.asList(projectWithDecorators(raw)));
            }
            SinkSession active = sessionRef;
            Iterator<List<Object>> iterator = shaped.iterator();
            boolean proceed = active.writeRows(() -> iterator);
            if (!proceed) {
                sinkAskedStop = true;
            }
            return proceed;
        }

        private Object[] projectWithDecorators(Object[] raw) {
            Object[] shaped = plan.project(raw);
            if (cellDecorators.isEmpty()) {
                return shaped;
            }
            List<String> headers = plan.getOutputColumns();
            for (CellDecorator decorator : cellDecorators) {
                for (int i = 0; i < shaped.length; i++) {
                    String header = i < headers.size() ? headers.get(i) : "";
                    shaped[i] = decorator.decorate(header, i, shaped[i]);
                }
            }
            return shaped;
        }
    }

    private class PreviewChannel implements ResultChannel {
        private final DataTaskDefEntity def;
        private volatile DataTaskOutputPlan plan;
        private final List<Map<String, Object>> collected = new ArrayList<>();

        PreviewChannel(DataTaskDefEntity def) {
            this.def = def;
        }

        List<Object> outputColumns() {
            return null == plan ? Collections.emptyList() : new ArrayList<>(plan.getOutputColumns());
        }

        List<Map<String, Object>> rowsView() {
            return collected;
        }

        @Override
        public void start(List<String> columns, List<ColumnMetadata> metadata) {
            plan = buildPlan(def, columns);
        }

        @Override
        public boolean batch(List<Object[]> rows) {
            if (null == plan) {
                return false;
            }
            List<String> headers = plan.getOutputColumns();
            for (Object[] raw : rows) {
                Object[] shaped = plan.project(raw);
                Map<String, Object> view = new LinkedHashMap<>();
                for (int i = 0; i < headers.size() && i < shaped.length; i++) {
                    view.put(headers.get(i), shaped[i]);
                }
                collected.add(view);
            }
            // the reader enforces the preview cap via StreamSpec.rowLimit
            return true;
        }
    }

    // ------------------------------------------------------------------- helpers

    private DataTaskOutputPlan buildPlan(DataTaskDefEntity spec, List<String> sourceColumns) {
        return DataTaskOutputPlan.resolve(
                sourceColumns,
                spec.getColumnAlias(),
                spec.getColumnOrder(),
                Boolean.TRUE.equals(spec.getApplyFormatToString()),
                spec.getResponseFormat());
    }

    private boolean isRunning(Long jobId) {
        DataTaskJobEntity current = dataTaskJobDao.getById(jobId);
        return null != current && DataTaskStatus.RUNNING == current.getStatus();
    }

    private boolean isRunningAndCancelled(Long jobId) {
        DataTaskJobEntity current = dataTaskJobDao.getById(jobId);
        return null != current && Boolean.TRUE.equals(current.getCancelRequested());
    }

    protected void onProgress(Long jobId, long totalRead) {
        dataTaskJobDao.heartbeat(jobId, totalRead,
                new Timestamp(System.currentTimeMillis() + leaseSeconds * 1000L));
    }

    private static DataTaskDefEntity parseSnapshot(String snapshotJson) {
        DataTaskDefEntity entity = JsonUtils.toBeanObject(snapshotJson, DataTaskDefEntity.class);
        if (null == entity) {
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "datatask.snapshot.invalid");
        }
        return entity;
    }

    /**
     * Deserialized snapshots carry children erased to LinkedHashMap by Jackson;
     * restore concrete BaseParam instances so parameter binding stays type-safe.
     */
    static DataTaskDefEntity normalize(DataTaskDefEntity entity) {
        if (null == entity.getParams()) {
            return entity;
        }
            for (ItemParam param : entity.getParams()) {
                List<BaseParam> children = param.getChildren();
                if (null == children || children.isEmpty()) {
                    continue;
                }
                List<BaseParam> fixed = new ArrayList<>(children.size());
                for (BaseParam child : children) {
                    if (child instanceof BaseParam && !(child instanceof Map)) {
                        fixed.add(child);
                    } else {
                        BaseParam restored = new BaseParam();
                        cn.hutool.core.bean.BeanUtil.copyProperties(child, restored);
                        fixed.add(restored);
                    }
                }
                param.setChildren(fixed);
            }
        return entity;
    }

    private long effectiveMaxRows(Long configured) {
        if (null != configured && configured > 0) {
            return configured;
        }
        return maxRowsDefault;
    }

    /**
     * The record and the event must tell the same story. finish* only flip a RUNNING row; when it
     * returns false somebody else reached the row first (the lease reaper failing an expired
     * job), and the event then carries the state actually stored instead of the one this worker
     * computed but never recorded. A row that is gone or still not final leaves the computed value.
     */
    private DataTaskStatus agreedTerminal(Long jobId, DataTaskStatus computed, boolean recorded) {
        if (recorded) {
            return computed;
        }
        DataTaskJobEntity current;
        try {
            current = dataTaskJobDao.getById(jobId);
        } catch (Exception e) {
            log.warn("Data task job {} final state could not be read back: {}", jobId, e.getMessage(), e);
            return computed;
        }
        return null != current && null != current.getStatus() && current.getStatus().isFinal()
                ? current.getStatus() : computed;
    }

    private void publish(DataTaskEvent event) {
        if (null != eventPublisher) {
            try {
                eventPublisher.publishEvent(event);
            } catch (Exception e) {
                log.warn("Failed to publish DataTaskEvent for job {}: {}", event.getJobId(), e.getMessage());
            }
        }
    }

    /**
     * The sink type a job was submitted with, read from its snapshot the way {@link #run} reads it.
     * Unknown — empty — when the snapshot cannot be parsed: an announcement must not fail over it.
     */
    private static String snapshotSinkType(String snapshotJson) {
        try {
            DataTaskDefEntity snapshot = JsonUtils.toBeanObject(snapshotJson, DataTaskDefEntity.class);
            return null == snapshot ? "" : StringUtils.defaultString(snapshot.getSinkType());
        } catch (Exception e) {
            log.warn("Sink type of a data task job could not be read from its snapshot: {}", e.getMessage());
            return "";
        }
    }

    private static Timestamp now() {
        return new Timestamp(System.currentTimeMillis());
    }

    private static String truncate(String message) {
        String base = StringUtils.isBlank(message) ? "unknown error" : message;
        return base.length() > MESSAGE_LIMIT ? base.substring(0, MESSAGE_LIMIT) : base;
    }

    private static boolean isMySqlConnection(Connection connection) {
        try {
            String productName = connection.getMetaData().getDatabaseProductName();
            return productName.contains("MySQL") || productName.contains("MariaDB");
        } catch (Exception e) {
            return false;
        }
    }

    private static Object convertClob(java.sql.Clob clob) {
        try {
            long length = clob.length();
            if (length < 0) {
                return null;
            }
            return clob.getSubString(1, (int) Math.min(length, Integer.MAX_VALUE));
        } catch (Exception e) {
            log.warn("Failed to convert Clob to String: {}", e.getMessage(), e);
            return null;
        }
    }

    private static Object convertBlob(java.sql.Blob blob) {
        try {
            long length = blob.length();
            if (length < 0) {
                return null;
            }
            return blob.getBytes(1, (int) Math.min(length, Integer.MAX_VALUE));
        } catch (Exception e) {
            log.warn("Failed to convert Blob to byte[]: {}", e.getMessage(), e);
            return null;
        }
    }

    private static Object convertArray(java.sql.Array array) {
        try {
            // JDBC's own contract carries the elements; toString() is whatever the driver prints
            // (PostgreSQL: the {1,2,3} literal, which is not JSON and never parses)
            return toList(array.getArray());
        } catch (Exception e) {
            Object parsed = null;
            try {
                // a driver that hands out no elements may at least print them
                String printed = array.toString();
                if (null != printed && !printed.trim().isEmpty()) {
                    parsed = JsonUtils.toBeanList(printed, Object.class);
                }
            } catch (Exception notJsonEither) {
                parsed = null;
            }
            return null != parsed ? parsed : array;
        }
    }

    /** Any Java array — object or primitive, nested included — as a plain list of its elements. */
    private static Object toList(Object elements) {
        if (null == elements || !elements.getClass().isArray()) {
            return elements;
        }
        int length = java.lang.reflect.Array.getLength(elements);
        List<Object> values = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            Object element = java.lang.reflect.Array.get(elements, i);
            values.add(null != element && element.getClass().isArray() ? toList(element) : element);
        }
        return values;
    }

    private static Object convertStruct(java.sql.Struct struct) {
        try {
            Object[] attributes = struct.getAttributes();
            if (null != attributes) {
                return toList(attributes);
            }
        } catch (Exception e) {
            // a driver that hands out nothing usable: read the text below instead
        }
        try {
            return JsonUtils.toBeanObject(struct.toString(), Map.class);
        } catch (Exception e) {
            return struct;
        }
    }
}
