// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.service;

import com.cs.core.datatask.DataTaskEnumConfig;
import com.cs.core.datatask.DataTaskEnumService;
import com.cs.persistence.dao.DataTaskDefDao;
import com.cs.persistence.entity.DataTaskDefEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/**
 * Once-a-minute cron tick for enum refreshes. The tick only decides what is due and enqueues
 * it; the actual source reads run on a dedicated <em>single-threaded</em> executor, so the
 * statements of one tick (and of overlapping ticks) execute one after another instead of
 * hammering the source in parallel. Manager-only by construction: this class lives in
 * {@code com.cs.manager}, which the executor and gateway do not scan.
 */
@Slf4j
@Component
public class DataTaskEnumRefreshScheduler {

    private static final String EXECUTOR_NAME = "dataTaskEnumRefreshExecutor";

    @Resource
    private DataTaskDefDao dataTaskDefDao;
    @Resource
    private DataTaskEnumService dataTaskEnumService;
    @Resource(name = EXECUTOR_NAME)
    private ExecutorService executor;

    /** Definitions whose job is queued or running; one occurrence never doubles up. */
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    /** Last scheduled occurrence already consumed, per definition. */
    private final Map<Long, Instant> lastFired = new ConcurrentHashMap<>();
    private final Instant startedAt = Instant.now();

    @Scheduled(cron = "0 * * * * ?")
    public void tick() {
        Instant now = Instant.now();
        List<DataTaskDefEntity> defs;
        try {
            defs = dataTaskDefDao.searchAll(null);
        } catch (Exception e) {
            log.warn("Enum refresh tick skipped: {}", e.getMessage());
            return;
        }
        for (DataTaskDefEntity def : defs) {
            CronExpression cron = cronOf(def);
            if (null == cron) {
                continue;
            }
            Instant base = lastFired.getOrDefault(def.getId(), startedAt);
            Instant next = cron.next(base);
            if (null == next || next.isAfter(now)) {
                continue;
            }
            lastFired.put(def.getId(), next);
            enqueue(def.getId());
        }
    }

    private static CronExpression cronOf(DataTaskDefEntity def) {
        if (null == def.getEnumConfig() || def.getEnumConfig().trim().isEmpty()) {
            return null;
        }
        try {
            return DataTaskEnumConfig.parse(def.getEnumConfig()).getCronExpression();
        } catch (Exception e) {
            // save-time validation rejects malformed configurations; hand-edited rows land here
            log.debug("Ignore unreadable enum config of definition [{}]: {}",
                    def.getId(), e.getMessage());
            return null;
        }
    }

    private void enqueue(Long defId) {
        if (!inFlight.add(defId)) {
            log.debug("Enum refresh of definition [{}] already queued/running", defId);
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    int refreshed = dataTaskEnumService.refreshDefinition(defId);
                    if (refreshed > 0) {
                        log.info("Enum refresh of definition [{}] updated {} parameter(s)", defId, refreshed);
                    }
                } catch (Throwable t) {
                    log.warn("Enum refresh of definition [{}] failed: {}", defId, t.getMessage(), t);
                } finally {
                    inFlight.remove(defId);
                }
            });
        } catch (RuntimeException e) {
            inFlight.remove(defId);
            log.warn("Could not enqueue enum refresh of definition [{}]: {}", defId, e.getMessage());
        }
    }
}