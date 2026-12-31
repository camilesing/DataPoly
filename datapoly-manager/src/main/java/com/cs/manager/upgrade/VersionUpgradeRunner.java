// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.upgrade;

import cn.hutool.extra.spring.SpringUtil;
import com.cs.persistence.dao.*;
import com.cs.persistence.entity.*;
import com.cs.persistence.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StopWatch;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;

/**
 * Upgrades VCS data automatically
 *
 * @author suntang
 */
@Slf4j
@Component
public class VersionUpgradeRunner implements ApplicationRunner {

    private static final String COMMIT_INIT_DESC = "First Commit By Upgrade.";

    @Resource
    private ApiAssignmentDao apiAssignmentDao;
    @Resource
    private VersionCommitDao versionCommitDao;
    @Resource
    private ApiOnlineDao apiOnlineDao;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        VersionUpgradeRunner runner = SpringUtil.getBean(VersionUpgradeRunner.class);
        log.info("Startup upgrade version control now.");
        StopWatch stopWatch = new StopWatch();
        stopWatch.start("UpgradeVersion");
        List<Long> idList = apiAssignmentDao.getUpgradeOnlineAssignments();
        List<Long> upgradedIds = new ArrayList<>(idList.size());
        for (Long id : idList) {
            // one poison record must not abort manager startup: failures keep their upgrade
            // flag and are retried on the next startup
            try {
                // Idempotency is the online row — the thing the upgrade exists to create. The version
                // commit is written first and on its own, so judging by the commit skipped (and
                // unflagged) an API whose online row had failed to be written, leaving it offline for good
                if (null == apiOnlineDao.getByApiId(id)) {
                    ApiAssignmentEntity assignment = apiAssignmentDao.getById(id, true);
                    if (null == assignment) {
                        log.warn("API assignment {} disappeared before upgrade, skip it.", id);
                    } else {
                        runner.upgradeApiAssignment(assignment);
                    }
                }
                upgradedIds.add(id);
            } catch (Exception e) {
                log.error("Upgrade version control failed for API assignment {}, keep flag for next startup.", id, e);
            }
        }
        apiAssignmentDao.resetUpgradeOnlineAssignments(upgradedIds);
        stopWatch.stop();
        log.info("Success upgrade version control for {} APIs ({} kept for retry), total cost {} ms .",
                upgradedIds.size(), idList.size() - upgradedIds.size(), stopWatch.getTotalTimeMillis());
    }

    @Transactional(rollbackFor = Exception.class)
    public void upgradeApiAssignment(ApiAssignmentEntity assignment) {
        Long bizId = assignment.getId();
        // A previous attempt may have committed the first version before the online row could be
        // written (createVersion commits on its own): reuse it rather than add a second "first" commit
        VersionCommitEntity commitEntity = versionCommitDao.getLatestVersion(bizId);
        if (null == commitEntity) {
            commitEntity = versionCommitDao.createVersion(bizId, COMMIT_INIT_DESC,
                    JsonUtils.toJsonString(assignment));
        }
        // the online row is the snapshot of the version it points at, as on the deploy path
        ApiOnlineEntity onlineEntity = ApiOnlineEntity.builder()
                .name(assignment.getName())
                .method(assignment.getMethod())
                .path(assignment.getPath())
                .apiId(assignment.getId())
                .groupId(assignment.getGroupId())
                .moduleId(assignment.getModuleId())
                .datasourceId(assignment.getDatasourceId())
                .open(assignment.getOpen())
                .alarm(assignment.getAlarm())
                .flowStatus(assignment.getFlowStatus())
                .commitId(commitEntity.getId())
                .version(commitEntity.getVersion())
                .content(commitEntity.getContent())
                .build();
        apiOnlineDao.upsert(onlineEntity);
    }
}
