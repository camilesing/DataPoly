// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.cs.common.enums.OnOffEnum;
import com.cs.persistence.entity.UnifyAlarmEntity;
import com.cs.persistence.mapper.UnifyAlarmMapper;
import org.springframework.stereotype.Repository;

import jakarta.annotation.Resource;

@Repository
public class UnifyAlarmDao {

    private static final Long ID = 1L;

    @Resource
    private UnifyAlarmMapper unifyAlarmMapper;

    public UnifyAlarmEntity getUnifyAlarmConfig() {
        return unifyAlarmMapper.selectById(ID);
    }

    public void turnOn() {
        unifyAlarmMapper.updateStatus(ID, OnOffEnum.ON);
    }

    public void turnOff() {
        unifyAlarmMapper.updateStatus(ID, OnOffEnum.OFF);
    }

    public void update(OnOffEnum status, String endpoint, String contentType, String inputTemplate) {
        unifyAlarmMapper.updateById(
                UnifyAlarmEntity.builder()
                        .id(ID)
                        .status(status)
                        .endpoint(endpoint)
                        .contentType(contentType)
                        .inputTemplate(inputTemplate)
                        .build());
    }
}
