// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.date.DateUtil;
import com.cs.cache.CacheFactory;
import com.cs.common.auth.ClientAuthTypeInfo;
import com.cs.common.auth.ClientAuthenticator;
import com.cs.common.consts.Constants;
import com.cs.common.dto.*;
import com.cs.common.enums.*;
import com.cs.common.exception.*;
import com.cs.common.util.TokenUtils;
import com.cs.core.auth.ClientAuthenticators;
import com.cs.core.dto.*;
import com.cs.persistence.dao.AppClientDao;
import com.cs.persistence.entity.AppClientEntity;
import com.cs.persistence.util.PageUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class AppClientService {

    @Resource
    private AppClientDao appClientDao;
    @Resource
    private CacheFactory cacheFactory;
    @Autowired(required = false)
    private ClientAuthenticators clientAuthenticators = ClientAuthenticators.empty();

    public void create(AppClientSaveRequest request) {
        if (null != appClientDao.getByAppKey(request.getAppKey())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "Duplicate app key :" + request.getAppKey());
        }
        if (appClientDao.getByName(request.getName()).size() > 0) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "Duplicate Name :" + request.getName());
        }
        String authType = ClientAuthenticator.normalizeType(request.getAuthType());
        boolean registered = clientAuthenticators.availableTypes().stream()
                .anyMatch(type -> authType.equals(type.getType()));
        if (!registered) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "client.auth.type.unknown", authType);
        }
        if (null == request.getExpireTime() || ExpireTimeEnum.EXPIRE_UNKNOWN == request.getExpireTime()) {
            // EXPIRE_UNKNOWN is the sentinel ExpireTimeEnum.from() answers for an expiry it cannot map
            // (value Long.MAX_VALUE). Taken as a time value it overflowed into a negative expireAt, so the
            // client was expired the moment it was created
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "client.expire.time.invalid");
        }
        // A one-shot client is single-use because /token/generate issues exactly one token and the first request
        // consumes it; another algorithm has no such token, so the client would never be limited
        if (DurationTimeEnum.ONLY_ONCE.equals(request.getExpireTime().getDuration())
                && !ClientAuthenticator.DEFAULT_TYPE.equals(authType)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "client.auth.type.once.unsupported", authType);
        }

        AppClientEntity appClientEntity = new AppClientEntity();
        BeanUtil.copyProperties(request, appClientEntity);
        appClientEntity.setAuthType(authType);
        appClientEntity.setAppSecret(TokenUtils.generateValue());
        appClientEntity.setExpireDuration(request.getExpireTime().getDuration());
        if (DurationTimeEnum.TIME_VALUE.equals(request.getExpireTime().getDuration())) {
            appClientEntity.setExpireAt(request.getExpireTime().getValue() + (System.currentTimeMillis() / 1000));
        } else if (DurationTimeEnum.FOR_EVER.equals(request.getExpireTime().getDuration())) {
            appClientEntity.setExpireAt(-1L);
        } else {
            appClientEntity.setExpireAt(0L);
        }
        appClientEntity.setAccessToken(null);
        appClientEntity.setTokenAlive(request.getTokenAlive());
        appClientDao.insert(appClientEntity);
    }

    public void delete(Long id) {
        AppClientEntity entity = appClientDao.getById(id);
        if (null != entity) {
            String token = entity.getAccessToken();
            if (StringUtils.isNotBlank(token)) {
                Map<String, AccessToken> tokenClientMap = cacheFactory
                        .getCacheMap(Constants.CACHE_KEY_TOKEN_CLIENT, AccessToken.class);
                tokenClientMap.remove(token);
            }
            appClientDao.deleteById(id);
        }
    }

    public PageResult<AppClientDetailResponse> searchList(AppClientSearchRequest request) {
        Supplier<List<AppClientDetailResponse>> method = () -> {
            List<AppClientEntity> list = appClientDao.listAll(request.getSearchText(), request.getGroupId());
            return list.stream().map(appClientEntity -> {
                AppClientDetailResponse response = new AppClientDetailResponse();
                BeanUtil.copyProperties(appClientEntity, response);
                response.setAuthType(ClientAuthenticator.normalizeType(appClientEntity.getAuthType()));
                response.setAuthTypeName(clientAuthenticators.displayName(response.getAuthType()));
                ExpireTimeEnum expireTime = ExpireTimeEnum
                        .from(appClientEntity.getExpireDuration(), appClientEntity.getExpireAt());
                Boolean isExpired = (System.currentTimeMillis() / 1000) > response.getExpireAt();
                if (DurationTimeEnum.TIME_VALUE != appClientEntity.getExpireDuration()) {
                    isExpired = false;
                }
                response.setExpireType(expireTime.getDescription());
                response.setIsExpired(isExpired);
                if (response.getExpireAt() > 0) {
                    long expireAt = response.getExpireAt();
                    response.setExpireAtStr(DateUtil.format(new Date(expireAt * 1000), "yyyy-MM-dd HH:mm:ss"));
                }
                return response;
            }).collect(Collectors.toList());
        };

        return PageUtils.getPage(method, request.getPage(), request.getSize());
    }

    public String getSecret(Long id) {
        AppClientEntity entity = appClientDao.getById(id);
        if (null == entity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", id);
        }
        return entity.getAppSecret();
    }

    public void createGroupAuth(AppClientGroupRequest request) {
        appClientDao.saveAuthGroup(request.getId(), request.getGroupIds());
    }

    public List<EntityIdNameResponse> getGroupAuth(Long id) {
        return appClientDao.getGroupAuth(id).stream()
                .map(item -> new EntityIdNameResponse(item.getId(), item.getName()))
                .collect(Collectors.toList());
    }

    /** Selectable authentication algorithms: built-in token first, then registered extensions. */
    public List<ClientAuthTypeInfo> authTypes() {
        return clientAuthenticators.availableTypes();
    }

}
