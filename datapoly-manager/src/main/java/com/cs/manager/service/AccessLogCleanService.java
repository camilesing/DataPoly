// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.service;

import com.cs.persistence.mapper.AccessRecordMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;

@Slf4j
@Service
public class AccessLogCleanService {

    /** Rows per delete statement when the configured batch size is unusable (missing, zero, negative). */
    static final int DEFAULT_BATCH_SIZE = 5000;

    @Value("${access.log.clean.days:30}")
    private Integer cleanJobLogDays;

    /**
     * Rows removed per statement. The access record is the largest table and a single unbounded
     * delete held its locks and grew the undo log for the whole first sweep; bounded batches keep
     * each statement short, and a sweep interrupted halfway keeps what it already removed.
     */
    @Value("${access.log.clean.batch-size:5000}")
    private Integer cleanBatchSize;

    @Resource
    private AccessRecordMapper accessRecordMapper;

    @EventListener(ApplicationReadyEvent.class)
    public void cleanOnceAfterRestart() {
        doCleanHistoryLog();
    }

    @Scheduled(cron = "0 0 0 * * ? ")
    public void cleanSchedule() {
        doCleanHistoryLog();
    }

    private void doCleanHistoryLog() {
        try {
            long removed = sweepInBatches();
            log.info("Success to clean history access log for {} days, {} rows removed", cleanJobLogDays, removed);
        } catch (Throwable t) {
            log.error("Failed to clean history access log,", t);
        }
    }

    /**
     * Deletes batch after batch until one removes fewer rows than the limit: nothing inserts rows
     * older than the cutoff, so a short batch means the matching set is empty. Each statement is
     * its own committed unit — a failure after a few batches leaves the table smaller, not locked.
     */
    long sweepInBatches() {
        int batchSize = (null == cleanBatchSize || cleanBatchSize <= 0) ? DEFAULT_BATCH_SIZE : cleanBatchSize;
        if (null == cleanJobLogDays || cleanJobLogDays <= 0) {
            // the cutoff is "now minus days": 0 or less puts it at or past the present, and the sweep would
            // delete the whole access record — a mistyped property must not empty the audit table
            log.error("access.log.clean.days is {}: not a positive number, the sweep is skipped", cleanJobLogDays);
            return 0L;
        }
        long removed = 0L;
        while (true) {
            int deleted = accessRecordMapper.deleteHistoryBatch(cleanJobLogDays, batchSize);
            if (deleted <= 0) {
                return removed;
            }
            removed += deleted;
            if (deleted < batchSize) {
                return removed;
            }
        }
    }
}
