// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cs.common.dto.IdWithName;
import com.cs.persistence.entity.*;
import com.cs.persistence.mapper.*;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.Resource;
import java.sql.Timestamp;
import java.util.*;
import java.util.stream.Collectors;

@Repository
public class AppClientDao {

    @Resource
    private AppClientMapper appClientMapper;
    @Resource
    private ClientGroupMapper clientAuthMapper;

    public void insert(AppClientEntity appClientEntity) {
        appClientMapper.insert(appClientEntity);
    }

    public List<AppClientEntity> listAll() {
        return listAll(null);
    }

    public List<AppClientEntity> listAll(String searchText, Long groupId) {
        if (null == groupId) {
            return listAll(searchText);
        }
        if (null != searchText) {
            searchText = "%" + searchText + "%";
        }
        return appClientMapper.searchAppClient(searchText, groupId);
    }

    public List<AppClientEntity> listAll(String searchText) {
        return appClientMapper.selectList(
                Wrappers.<AppClientEntity>lambdaQuery()
                        .like(StringUtils.isNotBlank(searchText), AppClientEntity::getName, searchText)
                        .orderByDesc(AppClientEntity::getCreateTime)
                        .orderByDesc(AppClientEntity::getId)
        );
    }

    public AppClientEntity getById(Long id) {
        return appClientMapper.selectById(id);
    }

    public AppClientEntity getByAppKey(String appKey) {
        QueryWrapper<AppClientEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(AppClientEntity::getAppKey, appKey);
        return appClientMapper.selectOne(queryWrapper);
    }

    public AppClientEntity getByAccessToken(String accessToken) {
        QueryWrapper<AppClientEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(AppClientEntity::getAccessToken, accessToken);
        return appClientMapper.selectOne(queryWrapper);
    }

    public List<AppClientEntity> getByName(String name) {
        QueryWrapper<AppClientEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(AppClientEntity::getName, name);
        return appClientMapper.selectList(queryWrapper);
    }

    public boolean existsAuthGroups(String appKey, Long groupId) {
        AppClientEntity appClientEntity = getByAppKey(appKey);
        if (null == appClientEntity) {
            return false;
        }
        QueryWrapper<ClientGroupEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda()
                .eq(ClientGroupEntity::getClientId, appClientEntity.getId())
                .eq(ClientGroupEntity::getGroupId, groupId);
        return clientAuthMapper.selectCount(queryWrapper) > 0;
    }

    public void updateTokenByAppKey(String appKey, String token) {
        // update_time is touched here on purpose, from the application clock: MySQL refreshes it by itself
        // (ON UPDATE CURRENT_TIMESTAMP) and PostgreSQL since V1_11_0 through a trigger that keeps an explicitly
        // assigned value; the ONLY_ONCE issuance check reads it, so it must not depend on either
        appClientMapper.update(null,
                Wrappers.<AppClientEntity>lambdaUpdate()
                        .eq(AppClientEntity::getAppKey, appKey)
                        .set(AppClientEntity::getAccessToken, token)
                        .set(AppClientEntity::getUpdateTime, new Timestamp(System.currentTimeMillis())));
    }

    public void clearTokenByAppKey(String appKey) {
        appClientMapper.update(null,
                Wrappers.<AppClientEntity>lambdaUpdate()
                        .eq(AppClientEntity::getAppKey, appKey)
                        .set(AppClientEntity::getAccessToken, null));
    }

    /**
     * Consumes one specific token: the row is cleared only while it still carries exactly that token,
     * and the answer is how many rows were — 1 for the request that consumed it, 0 for any request that
     * raced it (the token was already consumed, or the client holds another one). The unconditional
     * {@link #clearTokenByAppKey} cannot tell the two apart, which let two concurrent requests carrying a
     * one-shot token both pass.
     */
    public int consumeToken(String appKey, String token) {
        return appClientMapper.update(null,
                Wrappers.<AppClientEntity>lambdaUpdate()
                        .eq(AppClientEntity::getAppKey, appKey)
                        .eq(AppClientEntity::getAccessToken, token)
                        .set(AppClientEntity::getAccessToken, null));
    }

    public void deleteClientAuthByGroupId(Long groupId) {
        QueryWrapper<ClientGroupEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(ClientGroupEntity::getGroupId, groupId);
        clientAuthMapper.delete(queryWrapper);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteById(Long id) {
        appClientMapper.deleteById(id);

        QueryWrapper<ClientGroupEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(ClientGroupEntity::getClientId, id);
        clientAuthMapper.delete(queryWrapper);
    }

    @Transactional(rollbackFor = Exception.class)
    public void saveAuthGroup(Long id, List<Long> groupIds) {
        QueryWrapper<ClientGroupEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.lambda().eq(ClientGroupEntity::getClientId, id);
        clientAuthMapper.delete(queryWrapper);

        if (CollectionUtils.isNotEmpty(groupIds)) {
            List<ClientGroupEntity> insertLists = new ArrayList<>();
            for (Long groupId : groupIds.stream().distinct().collect(Collectors.toList())) {
                insertLists.add(ClientGroupEntity.builder().clientId(id).groupId(groupId).build());
            }
            clientAuthMapper.insertList(insertLists);
        }
    }

    public List<IdWithName> getGroupAuth(Long id) {
        return clientAuthMapper.getGroupAuth(id);
    }
}
