// Copyright tang.  All rights reserved.
// Use of this source code is governed by a BSD-style license
package com.cs.core.executor;

import cn.hutool.json.JSONUtil;
import com.cs.common.enums.OnOffEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.*;
import com.cs.core.util.AlarmEndpointGuard;
import com.cs.core.util.AlarmModelUtils;
import com.cs.persistence.dao.UnifyAlarmDao;
import com.cs.persistence.entity.UnifyAlarmEntity;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.text.StrSubstitutor;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.Resource;
import java.net.URI;
import java.util.*;

@Slf4j
@Service
public class UnifyAlarmOpsService {

    @Resource
    private UnifyAlarmDao unifyAlarmDao;
    private final RestTemplate restTemplate;

    public UnifyAlarmOpsService() {
        // forWebhook(): the endpoint guard also judges the addresses the webhook host resolves to
        this.restTemplate = new RestTemplate(AlarmHttpRequestFactory.forWebhook());
    }

    public UnifyAlarmEntity getUnifyAlarmConfig() {
        return unifyAlarmDao.getUnifyAlarmConfig();
    }

    public List<NameValueBaseResponse> getExampleDataModel() {
        Map<String, String> dataModel = AlarmModelUtils.getExampleModel();
        List<NameValueBaseResponse> lists = new ArrayList<>();
        dataModel.forEach((k, v) -> lists.add(NameValueBaseResponse.builder().key(k).value(v).build()));
        return lists;
    }

    public void updateUnifyAlarmConfig(UpdateAlarmConfigRequest request) {
        AlarmEndpointGuard.checkEndpointAllowed(request.getEndpoint());
        unifyAlarmDao.update(
                request.getStatus(),
                request.getEndpoint(),
                request.getContentType(),
                request.getInputTemplate());
    }

    public void testUnifyAlarmConfig(TestAlarmConfigRequest request) {
        UnifyAlarmEntity config = UnifyAlarmEntity.builder()
                .status(OnOffEnum.ON)
                .endpoint(request.getEndpoint())
                .contentType(request.getContentType())
                .inputTemplate(request.getInputTemplate())
                .build();
        // Collected by hand instead of Collectors.toMap: that rejects a null value (and a null entry
        // fails on the key lookup), while a placeholder the operator left empty is a legitimate input
        Map<String, String> dataModel = new HashMap<>();
        if (null != request.getDataModel()) {
            for (NameValueBaseResponse item : request.getDataModel()) {
                if (null != item && null != item.getKey()) {
                    dataModel.put(item.getKey(), item.getValue());
                }
            }
        }
        AlarmModelUtils.setBeforeTestAlarm(dataModel);
        ResponseEntity<String> ret;
        try {
            ret = handleAlarm(config, dataModel);
        } catch (HttpStatusCodeException e) {
            // RestTemplate's default error handler throws for a 4xx/5xx answer instead of returning it, so a
            // failed webhook never reaches the check below as a ResponseEntity: report it just the same. Left
            // alone, the exception fell through to the generic handler as an anonymous internal error.
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "alarm.test.failed",
                    e.getStatusCode().value());
        }
        // The trigger path only logs a failed delivery, but the test button exists to tell the operator
        // whether the webhook works: a non-2xx answer must not read as "test succeeded" (a 3xx that is not
        // followed comes back as a plain ResponseEntity rather than as an exception)
        if (!ret.getStatusCode().is2xxSuccessful()) {
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "alarm.test.failed",
                    ret.getStatusCode().value());
        }
    }

    public void triggerAlarm(Map<String, String> dataModel) {
        UnifyAlarmEntity config = unifyAlarmDao.getUnifyAlarmConfig();
        if (null == config) {
            // Never configured: there is nothing to send. This runs on the request's own thread, where the
            // NPE of dereferencing the missing row would disappear into the Future without a trace
            log.warn("Unified alarm is not configured, alarm message is not sent");
            return;
        }
        if (OnOffEnum.OFF == config.getStatus()) {
            return;
        }

        try {
            handleAlarm(config, dataModel);
        } catch (Exception e) {
            log.error("Send alarm message failed,{}", e.getMessage(), e);
        }
    }

    private ResponseEntity<String> handleAlarm(UnifyAlarmEntity config, Map<String, String> dataModel) {
        StrSubstitutor strSubstitutor = new StrSubstitutor(escape(dataModel));
        String bodyStr = strSubstitutor.replace(config.getInputTemplate());
        if (log.isDebugEnabled()) {
            log.debug("Send alarm message body:\n{}", bodyStr);
        }
        ResponseEntity<String> ret = sentAlarm(config, bodyStr);
        if (ret.getStatusCodeValue() != HttpStatus.OK.value()) {
            log.warn("Error when send alarm message http status: {} ,body: {}", ret.getStatusCode(), ret.getBody());
        } else {
            log.info("Send alarm message http status: {} ,body: {}", ret.getStatusCode(), ret.getBody());
        }
        return ret;
    }

    private ResponseEntity<String> sentAlarm(UnifyAlarmEntity config, String bodyStr) {
        // Defense in depth for config rows written before the DTO scheme validation existed
        String scheme = null == config.getEndpoint() ? null : URI.create(config.getEndpoint()).getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "alarm endpoint must be an http(s) URL: " + config.getEndpoint());
        }
        AlarmEndpointGuard.checkEndpointAllowed(config.getEndpoint());
        HttpHeaders headers = new HttpHeaders();
        MediaType type = MediaType.parseMediaType(config.getContentType().replace(";", "") + "; charset=UTF-8");
        headers.setContentType(type);
        headers.add("Accept", MediaType.ALL_VALUE);
        HttpEntity<String> httpEntity = new HttpEntity<>(bodyStr, headers);
        return restTemplate.exchange(config.getEndpoint(), HttpMethod.POST, httpEntity, String.class);
    }

    private Map<String, String> escape(Map<String, String> dataModel) {
        Map<String, String> newDataModel = new HashMap<>(dataModel.size());
        for (Map.Entry<String, String> entry : dataModel.entrySet()) {
            newDataModel.put(entry.getKey(), JSONUtil.escape(entry.getValue()));
        }
        return newDataModel;
    }
}
