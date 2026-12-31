// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.service;

import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.mapper.AccessRecordMapper;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

/**
 * The housekeeping job must run the delete on both entry points (startup + nightly cron)
 * with the configured retention, in bounded batches until the table holds no more expired
 * rows, and a failing delete is logged, never propagated — a broken sweep must not kill
 * the application or the schedule.
 */
public class AccessLogCleanServiceTest {

    private RecordingMapper recorder;
    private AccessLogCleanService service;

    /**
     * Proxy mapper that records deleteHistoryBatch calls and answers with a scripted sequence of
     * per-batch row counts (the last entry repeats); it can also be told to fail.
     */
    private static class RecordingMapper {
        final List<Integer> daysArguments = new ArrayList<>();
        final List<Integer> batchSizeArguments = new ArrayList<>();
        final Deque<Integer> deletedPerBatch = new ArrayDeque<>();
        Throwable failure;

        AccessRecordMapper create() {
            return (AccessRecordMapper) Proxy.newProxyInstance(AccessRecordMapper.class.getClassLoader(),
                    new Class<?>[]{AccessRecordMapper.class},
                    (p, m, a) -> {
                        if ("deleteHistoryBatch".equals(m.getName())) {
                            if (failure != null) {
                                throw failure;
                            }
                            daysArguments.add((Integer) a[0]);
                            batchSizeArguments.add((Integer) a[1]);
                            Integer deleted = deletedPerBatch.poll();
                            return null == deleted ? 0 : deleted;
                        }
                        Class<?> rt = m.getReturnType();
                        if (rt == boolean.class) {
                            return false;
                        }
                        if (rt == int.class) {
                            return 0;
                        }
                        return null;
                    });
        }
    }

    @Before
    public void setUp() {
        recorder = new RecordingMapper();
        service = new AccessLogCleanService();
        DataTaskTestSupport.setField(service, "cleanJobLogDays", 30);
        DataTaskTestSupport.setField(service, "cleanBatchSize", 5000);
        DataTaskTestSupport.setField(service, "accessRecordMapper", recorder.create());
    }

    @Test
    public void restartSweepDeletesWithConfiguredRetention() {
        recorder.deletedPerBatch.add(120);
        service.cleanOnceAfterRestart();
        assertEquals(Collections.singletonList(Integer.valueOf(30)), recorder.daysArguments);
        assertEquals(Collections.singletonList(Integer.valueOf(5000)), recorder.batchSizeArguments);
    }

    @Test
    public void scheduledSweepAlsoRunsTheDelete() {
        recorder.deletedPerBatch.add(7);
        service.cleanSchedule();
        assertEquals(1, recorder.daysArguments.size());
        assertEquals(Integer.valueOf(30), recorder.daysArguments.get(0));
    }

    @Test
    public void retentionComesFromConfigurationNotHardcoded() {
        DataTaskTestSupport.setField(service, "cleanJobLogDays", 90);
        recorder.deletedPerBatch.add(1);
        service.cleanSchedule();
        assertEquals(Integer.valueOf(90), recorder.daysArguments.get(0));
    }

    /** A large table is drained by repeated bounded statements, never by one unbounded delete. */
    /** 0 or fewer days puts the cutoff at or past the present: the sweep would delete the whole table. */
    @Test
    public void nonPositiveRetentionSkipsTheSweep() {
        for (int days : new int[]{0, -1}) {
            DataTaskTestSupport.setField(service, "cleanJobLogDays", days);
            assertEquals(0L, service.sweepInBatches());
        }
        DataTaskTestSupport.setField(service, "cleanJobLogDays", null);
        assertEquals(0L, service.sweepInBatches());
        assertTrue("nothing was deleted", recorder.daysArguments.isEmpty());
    }

    @Test
    public void sweepLoopsUntilABatchComesBackShort() {
        recorder.deletedPerBatch.addAll(Arrays.asList(5000, 5000, 5000, 1200));

        long removed = service.sweepInBatches();

        assertEquals(16200L, removed);
        // three full batches plus the short one that proves the matching set is empty
        assertEquals(4, recorder.daysArguments.size());
        for (Integer batchSize : recorder.batchSizeArguments) {
            assertEquals(Integer.valueOf(5000), batchSize);
        }
    }

    /** An exactly divisible table ends with an empty batch instead of looping forever. */
    @Test
    public void aTableThatIsAnExactMultipleEndsWithAnEmptyBatch() {
        recorder.deletedPerBatch.addAll(Arrays.asList(5000, 5000, 0));

        assertEquals(10000L, service.sweepInBatches());
        assertEquals(3, recorder.daysArguments.size());
    }

    @Test
    public void anEmptyTableCostsOneStatement() {
        assertEquals(0L, service.sweepInBatches());
        assertEquals(1, recorder.daysArguments.size());
    }

    @Test
    public void batchSizeComesFromConfigurationAndBadValuesFallBackToTheDefault() {
        recorder.deletedPerBatch.add(10);
        DataTaskTestSupport.setField(service, "cleanBatchSize", 200);
        service.cleanSchedule();
        assertEquals(Integer.valueOf(200), recorder.batchSizeArguments.get(0));

        for (Integer bad : Arrays.asList(0, -5, null)) {
            recorder.batchSizeArguments.clear();
            DataTaskTestSupport.setField(service, "cleanBatchSize", bad);
            service.cleanSchedule();
            assertEquals("batch size " + bad + " must fall back, or LIMIT 0 would loop forever",
                    Integer.valueOf(AccessLogCleanService.DEFAULT_BATCH_SIZE), recorder.batchSizeArguments.get(0));
        }
    }

    @Test
    public void aFailingDeleteIsSwallowed() {
        recorder.failure = new RuntimeException("table missing");
        service.cleanOnceAfterRestart(); // must not throw
        assertTrue(recorder.daysArguments.isEmpty());

        recorder.failure = null;
        recorder.deletedPerBatch.add(3);
        service.cleanSchedule(); // recovered once the failure is gone
        assertEquals(Integer.valueOf(30), recorder.daysArguments.get(0));
    }

    /** A failure after a few batches keeps what they removed and is still only logged. */
    @Test
    public void aFailureHalfwayIsSwallowedAndKeepsEarlierBatches() {
        final int[] calls = {0};
        DataTaskTestSupport.setField(service, "accessRecordMapper", Proxy.newProxyInstance(
                AccessRecordMapper.class.getClassLoader(), new Class<?>[]{AccessRecordMapper.class},
                (p, m, a) -> {
                    if ("deleteHistoryBatch".equals(m.getName()) && ++calls[0] > 1) {
                        throw new IllegalStateException("connection lost");
                    }
                    return "deleteHistoryBatch".equals(m.getName()) ? 5000 : null;
                }));
        service.cleanSchedule(); // must not throw
        assertEquals(2, calls[0]);
    }

    @Test
    public void legacyThrowableAlsoSwallowed() {
        recorder.failure = new Error("database vanished");
        service.cleanSchedule(); // catch (Throwable) covers Errors too
        assertTrue(recorder.daysArguments.isEmpty());
    }
}
