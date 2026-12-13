// Use of this source code is governed by a BSD-style license
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.cs.common.enums.DataTaskStatus;
import com.cs.persistence.entity.DataTaskJobEntity;
import com.cs.persistence.mapper.DataTaskJobMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

import jakarta.annotation.Resource;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Repository
public class DataTaskJobDao {

    @Resource
    private DataTaskJobMapper dataTaskJobMapper;

    public DataTaskJobEntity getById(Long id) {
        return dataTaskJobMapper.selectById(id);
    }

    public void insert(DataTaskJobEntity entity) {
        dataTaskJobMapper.insert(entity);
    }

    /**
     * Claim up to {@code limit} PENDING jobs for one worker inside a single
     * transaction. Candidates from the plain scan are only a hint: each id is
     * flipped to RUNNING guarded by {@code status = PENDING}, and only the ids this
     * worker actually flipped are returned, so concurrent workers racing on the
     * same candidates resolve to a single claimant. Portable on MySQL 5.7, which
     * does not support SELECT ... FOR UPDATE SKIP LOCKED.
     */
    @Transactional(rollbackFor = Exception.class)
    public List<Long> claimPending(int limit, String workerAddr, Timestamp startTime, Timestamp leaseExpireAt) {
        List<Long> ids = dataTaskJobMapper.selectClaimableIds(limit);
        if (CollectionUtils.isEmpty(ids)) {
            return ids;
        }
        List<Long> claimed = new ArrayList<>();
        for (Long id : ids) {
            UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
            wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                    .eq(DataTaskJobEntity::getStatus, DataTaskStatus.PENDING);
            if (dataTaskJobMapper.update(newRunning(workerAddr, startTime, leaseExpireAt), wrapper) > 0) {
                claimed.add(id);
            }
        }
        return claimed;
    }

    private DataTaskJobEntity newRunning(String workerAddr, Timestamp startTime, Timestamp leaseExpireAt) {
        return DataTaskJobEntity.builder()
                .status(DataTaskStatus.RUNNING)
                .workerAddr(workerAddr)
                .startTime(startTime)
                .leaseExpireAt(leaseExpireAt)
                .build();
    }

    /** Progress + lease refresh while RUNNING; also picks up nothing when status moved on */
    public boolean heartbeat(Long id, long totalRows, Timestamp leaseExpireAt) {
        UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
        wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                .eq(DataTaskJobEntity::getStatus, DataTaskStatus.RUNNING);
        DataTaskJobEntity patch = DataTaskJobEntity.builder()
                .totalRows(totalRows)
                .leaseExpireAt(leaseExpireAt)
                .build();
        return dataTaskJobMapper.update(patch, wrapper) > 0;
    }

    public boolean finishSuccess(Long id, long totalRows, String artifactUri, String artifactInfo, Timestamp finishTime) {
        UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
        wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                .eq(DataTaskJobEntity::getStatus, DataTaskStatus.RUNNING);
        DataTaskJobEntity patch = DataTaskJobEntity.builder()
                .status(DataTaskStatus.SUCCESS)
                .totalRows(totalRows)
                .artifactUri(artifactUri)
                .artifactInfo(artifactInfo)
                .finishTime(finishTime)
                .leaseExpireAt(null)
                .build();
        // explicit null clear for the lease column needs set-sql, builder keeps it untouched
        wrapper.set("lease_expire_at", null);
        return dataTaskJobMapper.update(patch, wrapper) > 0;
    }

    public boolean finishFailure(Long id, String errorMessage, long totalRows, Timestamp finishTime) {
        UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
        wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                .eq(DataTaskJobEntity::getStatus, DataTaskStatus.RUNNING);
        wrapper.set("lease_expire_at", null);
        DataTaskJobEntity patch = DataTaskJobEntity.builder()
                .status(DataTaskStatus.FAILED)
                .errorMessage(errorMessage)
                .totalRows(totalRows)
                .finishTime(finishTime)
                .build();
        return dataTaskJobMapper.update(patch, wrapper) > 0;
    }

    /**
     * Extends the lease alone, leaving the row count as it is: for the stretches of a row-pipeline job where
     * no fresh count exists — a statement may block longer than the whole lease window before its first batch.
     */
    public boolean renewLease(Long id, Timestamp leaseExpireAt) {
        UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
        wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                .eq(DataTaskJobEntity::getStatus, DataTaskStatus.RUNNING);
        DataTaskJobEntity patch = DataTaskJobEntity.builder().leaseExpireAt(leaseExpireAt).build();
        return dataTaskJobMapper.update(patch, wrapper) > 0;
    }

    /** Terminal state of a job the worker aborted on a cooperative cancel; the record and the event must agree on it. */
    public boolean finishCanceled(Long id, String errorMessage, long totalRows, Timestamp finishTime) {
        UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
        wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                .eq(DataTaskJobEntity::getStatus, DataTaskStatus.RUNNING);
        wrapper.set("lease_expire_at", null);
        DataTaskJobEntity patch = DataTaskJobEntity.builder()
                .status(DataTaskStatus.CANCELED)
                .errorMessage(errorMessage)
                .totalRows(totalRows)
                .finishTime(finishTime)
                .build();
        return dataTaskJobMapper.update(patch, wrapper) > 0;
    }

    /** Cooperative cancel flag for a running job; false when not running anymore */
    public boolean markCancelRequested(Long id) {
        UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
        wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                .eq(DataTaskJobEntity::getStatus, DataTaskStatus.RUNNING);
        DataTaskJobEntity patch = DataTaskJobEntity.builder().cancelRequested(Boolean.TRUE).build();
        return dataTaskJobMapper.update(patch, wrapper) > 0;
    }

    /** Direct cancel still possible only for queued jobs */
    public boolean cancelIfPending(Long id) {
        UpdateWrapper<DataTaskJobEntity> wrapper = new UpdateWrapper<>();
        wrapper.lambda().eq(DataTaskJobEntity::getId, id)
                .eq(DataTaskJobEntity::getStatus, DataTaskStatus.PENDING);
        DataTaskJobEntity patch = DataTaskJobEntity.builder()
                .status(DataTaskStatus.CANCELED)
                .finishTime(new Timestamp(System.currentTimeMillis()))
                .cancelRequested(Boolean.FALSE)
                .build();
        return dataTaskJobMapper.update(patch, wrapper) > 0;
    }

    public int reapExpired(String message) {
        return dataTaskJobMapper.failExpiredLeases(message);
    }

    /**
     * Fails every RUNNING job whose lease expired and returns the jobs it actually reaped, as their rows
     * stand afterwards — the caller publishes one terminal event per job. Each job is flipped by its own
     * guarded statement, so a worker that renewed the lease in the meantime, or a second reaper racing
     * this one, never produces a second announcement: a job that was not reaped simply does not appear.
     */
    public List<DataTaskJobEntity> reapExpiredReturning(String message) {
        List<DataTaskJobEntity> reaped = new ArrayList<>();
        for (Long id : dataTaskJobMapper.selectExpiredLeaseIds()) {
            if (dataTaskJobMapper.failExpiredLease(id, message) > 0) {
                DataTaskJobEntity job = dataTaskJobMapper.selectById(id);
                if (null != job) {
                    reaped.add(job);
                }
            }
        }
        return reaped;
    }

    public boolean hasActiveByDef(Long defId) {
        QueryWrapper<DataTaskJobEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(DataTaskJobEntity::getDefId, defId)
                .in(DataTaskJobEntity::getStatus, Arrays.asList(DataTaskStatus.PENDING, DataTaskStatus.RUNNING));
        return dataTaskJobMapper.selectCount(queryWrapper) > 0;
    }

    /**
     * One page of job records for the management list, newest first. The paging is pushed down to
     * the database ({@code LIMIT/OFFSET}, the same syntax on MySQL and PostgreSQL): the former
     * unbounded {@code selectList} dragged every row — snapshot and params_json included — into
     * memory before the caller sliced a page out of it. Only the columns of the job view are read.
     */
    public List<DataTaskJobEntity> search(Long defId, DataTaskStatus status, long offset, int limit) {
        QueryWrapper<DataTaskJobEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.select("id", "def_id", "def_name", "status", "cancel_requested", "total_rows",
                        "artifact_uri", "artifact_info", "error_message", "worker_addr", "submitted_by",
                        "start_time", "finish_time", "create_time")
                .lambda()
                .eq(null != defId, DataTaskJobEntity::getDefId, defId)
                .eq(null != status, DataTaskJobEntity::getStatus, status)
                .orderByDesc(DataTaskJobEntity::getId)
                // numbers computed by the caller, never request text
                .last("LIMIT " + limit + " OFFSET " + offset);
        return dataTaskJobMapper.selectList(queryWrapper);
    }

    /** Number of job records matching the same filters {@link #search} pages through. */
    public long count(Long defId, DataTaskStatus status) {
        QueryWrapper<DataTaskJobEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda()
                .eq(null != defId, DataTaskJobEntity::getDefId, defId)
                .eq(null != status, DataTaskJobEntity::getStatus, status);
        Long total = dataTaskJobMapper.selectCount(queryWrapper);
        return null == total ? 0L : total;
    }
}
