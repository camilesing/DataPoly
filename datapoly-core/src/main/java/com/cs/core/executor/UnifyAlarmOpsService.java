// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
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
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.text.StrSubstitutor;
import org.springframework.beans.BeanUtils;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.Resource;
import java.net.URI;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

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

    /**
     * The configuration for a reader who is not an administrator: a copy whose endpoint keeps only the
     * address, the query string (where the webhook's own credential lives) is cut by
     * {@link AlarmEndpointGuard#maskQuery}. The stored row is never touched.
     */
    public UnifyAlarmEntity getUnifyAlarmConfig(boolean maskEndpointQuery) {
        UnifyAlarmEntity config = getUnifyAlarmConfig();
        if (!maskEndpointQuery || null == config) {
            return config;
        }
        UnifyAlarmEntity masked = new UnifyAlarmEntity();
        BeanUtils.copyProperties(config, masked);
        masked.setEndpoint(AlarmEndpointGuard.maskQuery(config.getEndpoint()));
        return masked;
    }

    /**
     * The endpoint a write or a test-send should really use. A non-administrator only ever sees the masked
     * address, so the page hands the masked value back: when it is exactly the masked form of the stored
     * address the stored one is meant and is used. Any other masked value names no real webhook and is
     * refused — it must not be stored or called.
     */
    private String endpointToUse(String submitted) {
        if (!AlarmEndpointGuard.isMasked(submitted)) {
            return submitted;
        }
        UnifyAlarmEntity current = unifyAlarmDao.getUnifyAlarmConfig();
        if (null != current && submitted.equals(AlarmEndpointGuard.maskQuery(current.getEndpoint()))) {
            return current.getEndpoint();
        }
        throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "alarm.endpoint.masked");
    }

    public List<NameValueBaseResponse> getExampleDataModel() {
        Map<String, String> dataModel = AlarmModelUtils.getExampleModel();
        List<NameValueBaseResponse> lists = new ArrayList<>();
        dataModel.forEach((k, v) -> lists.add(NameValueBaseResponse.builder().key(k).value(v).build()));
        return lists;
    }

    public void updateUnifyAlarmConfig(UpdateAlarmConfigRequest request) {
        String endpoint = endpointToUse(request.getEndpoint());
        AlarmEndpointGuard.checkEndpointAllowed(endpoint);
        unifyAlarmDao.update(
                request.getStatus(),
                endpoint,
                request.getContentType(),
                request.getInputTemplate());
    }

    public void testUnifyAlarmConfig(TestAlarmConfigRequest request) {
        UnifyAlarmEntity config = UnifyAlarmEntity.builder()
                .status(OnOffEnum.ON)
                .endpoint(endpointToUse(request.getEndpoint()))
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

    /** One failure alarm per API path within this window; the next failure after it opens a new window. */
    static final long ALARM_COOLDOWN_MILLIS = 60 * 1000L;

    /** Past this many tracked paths the expired windows are pruned (the key space is the API paths). */
    private static final int ALARM_TRACK_MAX_SIZE = 10000;

    private final ConcurrentHashMap<String, AlarmWindow> alarmWindows = new ConcurrentHashMap<>();

    /** Wall clock of the cooldown windows; a field so a test can move time instead of waiting a minute. */
    private LongSupplier clock = System::currentTimeMillis;

    /**
     * Sends the failure alarm of one failed request. Throttled per API path: while an API keeps
     * failing, the webhook is posted once per {@link #ALARM_COOLDOWN_MILLIS} instead of once per
     * request — a failing API under load otherwise buried the webhook target and, with a slow
     * target (60 s response timeout), the alarm executor itself. In-memory, so each executor holds
     * its own window and a restart forgets it; failures suppressed inside a window are not delivered
     * later.
     */
    public void triggerAlarm(Map<String, String> dataModel) {
        if (!acquireAlarmSlot(null == dataModel ? null : dataModel.get("path"))) {
            return;
        }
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

    /** Whether this call may send the alarm of {@code path}: the first failure of a window may, the rest wait. */
    private boolean acquireAlarmSlot(String path) {
        final long now = clock.getAsLong();
        final String key = StringUtils.defaultString(path);
        pruneAlarmWindows(now);
        final boolean[] acquired = {false};
        alarmWindows.compute(key, (k, window) -> {
            if (null == window || now - window.sentAt >= ALARM_COOLDOWN_MILLIS) {
                acquired[0] = true;
                return new AlarmWindow(now);
            }
            if (0 == window.suppressed++) {
                // once per window, not once per suppressed request: the log stays readable under load
                log.warn("Failure alarm for path [{}] was sent less than {} s ago; further alarms of this path are suppressed until the window closes",
                        key, ALARM_COOLDOWN_MILLIS / 1000);
            }
            return window;
        });
        return acquired[0];
    }

    private void pruneAlarmWindows(long now) {
        if (alarmWindows.size() <= ALARM_TRACK_MAX_SIZE) {
            return;
        }
        for (Iterator<Map.Entry<String, AlarmWindow>> it = alarmWindows.entrySet().iterator(); it.hasNext(); ) {
            if (now - it.next().getValue().sentAt >= ALARM_COOLDOWN_MILLIS) {
                it.remove();
            }
        }
    }

    private static final class AlarmWindow {

        private final long sentAt;
        private int suppressed;

        private AlarmWindow(long sentAt) {
            this.sentAt = sentAt;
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
