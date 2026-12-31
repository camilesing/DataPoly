// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.auth.ClientAccount;
import com.cs.common.auth.ClientAuthenticator;
import com.cs.core.exec.ExecutorMetadataCache;
import com.cs.persistence.dao.AppClientDao;
import com.cs.persistence.entity.AppClientEntity;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import jakarta.annotation.Resource;

/**
 * Maps a client row into the {@link ClientAccount} view exposed to authenticators. The lookup goes
 * through the executor metadata cache, so the per-request cost on a warm node is one cache hit;
 * deletions and edits become visible within the configured TTL, consistent with the auth-group and
 * API-metadata caches. Negative results are not cached.
 */
@Component
public class ClientAccountLookup {

    @Resource
    private AppClientDao appClientDao;

    @Resource
    private ExecutorMetadataCache executorMetadataCache;

    public ClientAccount findByAppKey(String appKey) {
        if (StringUtils.isBlank(appKey)) {
            return null;
        }
        AppClientEntity entity = executorMetadataCache.getClient(appKey, () -> appClientDao.getByAppKey(appKey));
        if (null == entity) {
            return null;
        }
        return ClientAccount.builder()
                .id(entity.getId())
                .name(entity.getName())
                .appKey(entity.getAppKey())
                .appSecret(entity.getAppSecret())
                .authType(ClientAuthenticator.normalizeType(entity.getAuthType()))
                .expireDuration(entity.getExpireDuration())
                .expireAt(entity.getExpireAt())
                .build();
    }
}