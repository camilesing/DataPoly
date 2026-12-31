// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import cn.hutool.extra.spring.SpringUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cs.common.dto.*;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.ApiAccessLogBasicResponse;
import com.cs.persistence.dao.AppClientDao;
import com.cs.persistence.entity.*;
import com.cs.persistence.mapper.*;
import com.cs.persistence.util.PageUtils;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OverviewService {

    @Resource
    private AccessRecordMapper accessRecordMapper;

    @Resource
    private DataSourceMapper dataSourceMapper;

    @Resource
    private ApiAssignmentMapper apiAssignmentMapper;

    public Map<String, Integer> count() {
        return accessRecordMapper.selectCount();
    }

    /**
     * Clamps the "last N days" selector (null → default, range [1, 365]) and converts the inclusive
     * UI value ("last 7 days") to the exclusive SQL offset (CURDATE - 6). Negative values previously
     * flowed straight into the SQL as "future interval".
     */
    private int toInclusiveDays(Integer days) {
        int value = null == days ? 7 : days;
        if (value < 1) {
            value = 1;
        }
        return Math.min(value, 365) - 1;
    }

    private int normalizeTopN(Integer n) {
        int value = null == n ? 6 : n;
        if (value < 1) {
            value = 1;
        }
        return Math.min(value, 100);
    }

    public List<DateCount> trend(Integer days) {
        return accessRecordMapper.getDailyTrend(toInclusiveDays(days));
    }

    public List<NameCount> httpStatus(Integer days) {
        return accessRecordMapper.getHttpStatusCount(toInclusiveDays(days));
    }

    public List<NameCount> topPath(Integer days, Integer n) {
        return accessRecordMapper.getTopPathAccess(toInclusiveDays(days), normalizeTopN(n));
    }

    public List<NameCount> topAddr(Integer days, Integer n) {
        return accessRecordMapper.getTopIpAddrAccess(toInclusiveDays(days), normalizeTopN(n));
    }

    public List<NameCount> topClient(Integer days, Integer n) {
        return accessRecordMapper.getTopAppClientAccess(toInclusiveDays(days), normalizeTopN(n));
    }

    public List<NameCount> datasourceTypeRatio() {
        return dataSourceMapper.getDatasourceTypeRatio();
    }

    public List<NameCount> engineRatio() {
        return apiAssignmentMapper.getEngineRatio();
    }

    public List<NameCount> datasourceApiCount() {
        return apiAssignmentMapper.getDatasourceApiCount();
    }

    public List<NameCount> methodRatio() {
        return apiAssignmentMapper.getMethodRatio();
    }

    public List<NameCount> moduleApiCount() {
        return apiAssignmentMapper.getModuleApiCount(15);
    }

    public List<NameCount> apiStatusRatio(Long apiId, Integer days) {
        return accessRecordMapper.getApiHttpStatusCount(apiId, toInclusiveDays(days));
    }

    public List<DateCount> apiDailyTrend(Long apiId, Integer days) {
        return accessRecordMapper.getApiDailyTrend(apiId, toInclusiveDays(days));
    }

    /**
     * The hourly trend takes one day as {@code yyyy-MM-dd}. The mapper casts the string to a timestamp,
     * which PostgreSQL refuses for anything else (an SQL error, not a parameter error) while MySQL quietly
     * answers nothing — so the day is parsed here and the normalized form is what reaches the SQL.
     */
    public List<HourCount> apiHourlyTrend(Long apiId, String date) {
        return accessRecordMapper.getApiHourlyTrend(apiId, parseDay(date));
    }

    private static String parseDay(String date) {
        if (null != date) {
            try {
                return LocalDate.parse(date).toString();
            } catch (DateTimeParseException e) {
                // falls through to the refusal below
            }
        }
        throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "common.time.format.invalid", date);
    }

    public PageResult<ApiAccessLogBasicResponse> pageByApiId(Long apiId, Integer page, Integer size,
                                                             Integer statusCode, String startTime, String endTime) {
        Map<String, String> map = SpringUtil.getBean(AppClientDao.class)
                .listAll().stream()
                .collect(
                        Collectors.toMap(
                                AppClientEntity::getAppKey,
                                one -> String.format("[%d]%s(%s)", one.getId(), one.getName(), one.getAppKey())));
        LambdaQueryWrapper<AccessRecordEntity> query = Wrappers.<AccessRecordEntity>lambdaQuery()
                .eq(AccessRecordEntity::getApiId, apiId);
        if (statusCode != null) {
            query.eq(AccessRecordEntity::getStatus, statusCode);
        }
        if (startTime != null && !startTime.isEmpty()) {
            query.ge(AccessRecordEntity::getCreateTime, parseTime(startTime));
        }
        if (endTime != null && !endTime.isEmpty()) {
            query.le(AccessRecordEntity::getCreateTime, parseTime(endTime));
        }
        query.orderByDesc(AccessRecordEntity::getId);
        return PageUtils.getPage(() ->
                        accessRecordMapper.selectList(query).stream().map(
                                record -> ApiAccessLogBasicResponse.builder()
                                        .id(record.getId())
                                        .status(record.getStatus())
                                        .duration(record.getDuration())
                                        .ipAddr(record.getIpAddr())
                                        .userAgent(record.getUserAgent())
                                        .clientApp(map.get(record.getClientKey()))
                                        .parameters(record.getParameters())
                                        .exception(record.getException())
                                        .createTime(record.getCreateTime())
                                        .executorAddr(record.getExecutorAddr())
                                        .gatewayAddr(record.getGatewayAddr())
                                        .build()
                        ).collect(Collectors.toList())
                , page, size);
    }

    /**
     * The access-log filters arrive as {@code yyyy-MM-dd HH:mm:ss} strings. MySQL coerced them against
     * its timestamp column implicitly, PostgreSQL rejected the query ("operator does not exist:
     * timestamp without time zone >= character varying"), so they are bound as real timestamps here.
     */
    private static Timestamp parseTime(String time) {
        try {
            return Timestamp.valueOf(time);
        } catch (IllegalArgumentException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "common.time.format.invalid", time);
        }
    }
}
