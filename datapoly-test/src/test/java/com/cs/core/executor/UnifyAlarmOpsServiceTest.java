// Use of this source code is governed by a BSD-style license
package com.cs.core.executor;

import com.cs.common.enums.OnOffEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.NameValueBaseResponse;
import com.cs.core.dto.TestAlarmConfigRequest;
import com.cs.core.dto.UpdateAlarmConfigRequest;
import com.cs.persistence.dao.UnifyAlarmDao;
import com.cs.manager.EnglishMessages;
import com.cs.persistence.entity.UnifyAlarmEntity;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import static org.junit.Assert.*;

/**
 * Drives the unified alarm webhook service with a fake dao (subclass) and a recording
 * RestTemplate swapped in through reflection: template substitution with JSON escaping,
 * the SSRF endpoint guard, the send-failure swallow and the disabled shortcut.
 */
public class UnifyAlarmOpsServiceTest {

    private static class FakeUnifyAlarmDao extends UnifyAlarmDao {
        UnifyAlarmEntity config;
        int configReads;
        int updateCount;
        OnOffEnum updatedStatus;
        String updatedEndpoint;
        String updatedContentType;
        String updatedTemplate;

        @Override
        public UnifyAlarmEntity getUnifyAlarmConfig() {
            configReads++;
            return config;
        }

        @Override
        public void update(OnOffEnum status, String endpoint, String contentType, String inputTemplate) {
            this.updateCount++;
            this.updatedStatus = status;
            this.updatedEndpoint = endpoint;
            this.updatedContentType = contentType;
            this.updatedTemplate = inputTemplate;
        }
    }

    private static class RecordingRestTemplate extends RestTemplate {
        String url;
        HttpMethod method;
        HttpEntity<?> entity;
        ResponseEntity<String> answer = ResponseEntity.ok("delivered");
        int sends;

        @Override
        @SuppressWarnings("unchecked")
        public <T> ResponseEntity<T> exchange(String url, HttpMethod method, HttpEntity<?> requestEntity,
                                              Class<T> responseType, Object... uriVariables) {
            sends++;
            this.url = url;
            this.method = method;
            this.entity = requestEntity;
            // The contract of RestTemplate with its default error handler: a 4xx/5xx answer is never handed
            // back as a ResponseEntity, it is thrown before the call returns
            HttpStatusCode status = answer.getStatusCode();
            if (status.is5xxServerError()) {
                throw HttpServerErrorException.create(status, status.toString(), answer.getHeaders(),
                        bodyBytes(), StandardCharsets.UTF_8);
            }
            if (status.is4xxClientError()) {
                throw HttpClientErrorException.create(status, status.toString(), answer.getHeaders(),
                        bodyBytes(), StandardCharsets.UTF_8);
            }
            return (ResponseEntity<T>) answer;
        }

        private byte[] bodyBytes() {
            return null == answer.getBody() ? new byte[0] : answer.getBody().getBytes(StandardCharsets.UTF_8);
        }
    }

    private FakeUnifyAlarmDao dao;
    private RecordingRestTemplate restTemplate;
    private UnifyAlarmOpsService service;

    @Before
    public void setUp() throws Exception {
        dao = new FakeUnifyAlarmDao();
        restTemplate = new RecordingRestTemplate();
        service = new UnifyAlarmOpsService();
        inject("unifyAlarmDao", dao);
        inject("restTemplate", restTemplate);
    }

    private void inject(String name, Object value) throws Exception {
        Field field = UnifyAlarmOpsService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private static UnifyAlarmEntity config(OnOffEnum status, String endpoint, String template) {
        return UnifyAlarmEntity.builder()
                .status(status)
                .endpoint(endpoint)
                .contentType("application/json")
                .inputTemplate(template)
                .build();
    }

    // ------------------------------------------------------------------
    // read paths
    // ------------------------------------------------------------------

    @Test
    public void getUnifyAlarmConfigReturnsDaoRow() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${name}");
        assertSame(dao.config, service.getUnifyAlarmConfig());
    }

    @Test
    public void getExampleDataModelMirrorsTheExampleModel() {
        List<NameValueBaseResponse> model = service.getExampleDataModel();

        assertFalse(model.isEmpty());
        Map<String, String> asMap = new java.util.HashMap<>();
        model.forEach(item -> asMap.put(item.getKey(), item.getValue()));
        assertEquals("/api/test/create", asMap.get("path"));
        assertEquals("POST", asMap.get("method"));
        assertEquals("this is test alarm message", asMap.get("exception"));
    }

    // ------------------------------------------------------------------
    // config update
    // ------------------------------------------------------------------

    @Test
    public void updateUnifyAlarmConfigPersistsValidatedRow() {
        UpdateAlarmConfigRequest request = new UpdateAlarmConfigRequest();
        request.setStatus(OnOffEnum.ON);
        request.setEndpoint("https://hooks.example.com/alarm");
        request.setContentType("application/json");
        request.setInputTemplate("{\"text\": \"${name}\"}");

        service.updateUnifyAlarmConfig(request);

        assertEquals(1, dao.updateCount);
        assertEquals(OnOffEnum.ON, dao.updatedStatus);
        assertEquals("https://hooks.example.com/alarm", dao.updatedEndpoint);
        assertEquals("application/json", dao.updatedContentType);
        assertEquals("{\"text\": \"${name}\"}", dao.updatedTemplate);
    }

    @Test
    public void updateUnifyAlarmConfigRejectsPrivateEndpointWithoutPersisting() {
        UpdateAlarmConfigRequest request = new UpdateAlarmConfigRequest();
        request.setStatus(OnOffEnum.ON);
        request.setEndpoint("http://127.0.0.1:8080/hook");
        request.setContentType("application/json");
        request.setInputTemplate("t");

        try {
            service.updateUnifyAlarmConfig(request);
            fail("loopback endpoint must be rejected");
        } catch (CommonException expected) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, expected.getCode());
        }
        assertEquals(0, dao.updateCount);
    }

    // ------------------------------------------------------------------
    // test send
    // ------------------------------------------------------------------

    @Test
    public void testUnifyAlarmConfigSendsEscapedTemplatedBodyAsPost() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("http://alarm.example.test/hook");
        request.setContentType("application/json");
        request.setInputTemplate("{\"text\": \"${name} said\"}");
        NameValueBaseResponse pair = new NameValueBaseResponse();
        pair.setKey("name");
        pair.setValue("line1\nline2");
        request.setDataModel(new java.util.ArrayList<>(Collections.singletonList(pair)));

        service.testUnifyAlarmConfig(request);

        assertEquals("http://alarm.example.test/hook", restTemplate.url);
        assertEquals(HttpMethod.POST, restTemplate.method);
        assertNotNull(restTemplate.entity);
        // control characters in the model value are escaped before substitution
        assertEquals("{\"text\": \"line1\\nline2 said\"}", restTemplate.entity.getBody());
        assertEquals("application/json;charset=UTF-8",
                restTemplate.entity.getHeaders().getContentType().toString());
        assertEquals("*/*", restTemplate.entity.getHeaders().getFirst("Accept"));
    }

    private static TestAlarmConfigRequest alarmRequest() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("http://alarm.example.test/hook");
        request.setContentType("application/json");
        request.setInputTemplate("static");
        request.setDataModel(new java.util.ArrayList<>());
        return request;
    }

    /** What the test endpoint raises; null when it reported a working webhook. */
    private CommonException testOutcome(TestAlarmConfigRequest request) {
        try {
            service.testUnifyAlarmConfig(request);
            return null;
        } catch (CommonException e) {
            return e;
        }
    }

    /**
     * The fake follows RestTemplate's real contract and throws for a 4xx/5xx answer, so the service never sees
     * the failed webhook as a ResponseEntity: the status it threw is what the operator must be told.
     */
    @Test
    public void testUnifyAlarmConfigNamesTheStatusOfAFailedWebhook() {
        restTemplate.answer = ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("upstream down");
        CommonException failure = EnglishMessages.in(() -> testOutcome(alarmRequest()));
        assertNotNull("a 502 webhook must not read as a working one", failure);
        assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, failure.getCode());
        assertEquals("Alarm webhook answered HTTP 502", failure.getMessage());
        assertNotNull("the verdict comes after the request was sent", restTemplate.url);

        restTemplate.answer = ResponseEntity.status(HttpStatus.NOT_FOUND).body("gone");
        failure = EnglishMessages.in(() -> testOutcome(alarmRequest()));
        assertNotNull("a 404 webhook must not read as a working one", failure);
        assertEquals("Alarm webhook answered HTTP 404", failure.getMessage());

        // outside a container I18nUtils falls back to the key itself: that is what CommonException carries
        restTemplate.answer = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("down");
        assertEquals("alarm.test.failed", testOutcome(alarmRequest()).getMessage());
    }

    /** A 3xx that is not followed comes back as a plain ResponseEntity: not a 2xx, so still a failure. */
    @Test
    public void testUnifyAlarmConfigNamesARedirectThatWasNotFollowed() {
        restTemplate.answer = ResponseEntity.status(HttpStatus.MOVED_PERMANENTLY)
                .location(java.net.URI.create("http://alarm.example.test/elsewhere")).body((String) null);

        CommonException failure = EnglishMessages.in(() -> testOutcome(alarmRequest()));

        assertNotNull("a redirect is not a working webhook", failure);
        assertEquals("Alarm webhook answered HTTP 301", failure.getMessage());
    }

    @Test
    public void testUnifyAlarmConfigAcceptsANoContentAnswer() {
        // 204 is a 2xx like 200: only the exact-200 check used to question it, no body is required
        restTemplate.answer = ResponseEntity.noContent().build();
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("http://alarm.example.test/hook");
        request.setContentType("application/json");
        request.setInputTemplate("static");
        request.setDataModel(new java.util.ArrayList<>());

        service.testUnifyAlarmConfig(request);

        assertNotNull(restTemplate.url);
    }

    @Test
    public void testUnifyAlarmConfigToleratesNullValuesAndEntriesInTheDataModel() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("http://alarm.example.test/hook");
        request.setContentType("text/plain");
        request.setInputTemplate("k=${k} name=[${name}]");
        NameValueBaseResponse withNullValue = new NameValueBaseResponse();
        withNullValue.setKey("name");
        NameValueBaseResponse plain = new NameValueBaseResponse();
        plain.setKey("k");
        plain.setValue("v");
        List<NameValueBaseResponse> model = new java.util.ArrayList<>();
        model.add(null);
        model.add(withNullValue);
        model.add(plain);
        request.setDataModel(model);

        service.testUnifyAlarmConfig(request);

        // a placeholder without a value is simply left unresolved, as the trigger path treats it too
        assertEquals("k=v name=[${name}]", restTemplate.entity.getBody());
    }

    @Test
    public void duplicateDataModelKeysKeepTheLastValue() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("http://alarm.example.test/hook");
        request.setContentType("application/json");
        request.setInputTemplate("${k}");
        List<NameValueBaseResponse> model = new java.util.ArrayList<>();
        NameValueBaseResponse first = new NameValueBaseResponse();
        first.setKey("k");
        first.setValue("first");
        NameValueBaseResponse second = new NameValueBaseResponse();
        second.setKey("k");
        second.setValue("second");
        model.add(first);
        model.add(second);
        request.setDataModel(model);

        service.testUnifyAlarmConfig(request);

        assertEquals("second", restTemplate.entity.getBody());
    }

    @Test
    public void debugLoggingRendersTheAlarmBody() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "body-${name}");

        List<ILoggingEvent> debugs = captureLog(Level.DEBUG,
                () -> service.triggerAlarm(Collections.singletonMap("name", "x")));

        assertEquals("the request was sent", "https://hooks.example.com/a", restTemplate.url);
        assertEquals("body-x", restTemplate.entity.getBody());
        // the debug line carries the body after substitution, exactly as it went out
        assertEquals("one debug line for the rendered body", 1, debugs.size());
        assertTrue(debugs.get(0).getFormattedMessage(), debugs.get(0).getFormattedMessage()
                .startsWith("Send alarm message body:"));
        assertTrue(debugs.get(0).getFormattedMessage(), debugs.get(0).getFormattedMessage().endsWith("body-x"));
    }

    /**
     * What the service's logger prints at {@code level} while {@code block} runs. The level is
     * only lent for the block and the appender always comes off again.
     */
    private static List<ILoggingEvent> captureLog(Level level, Runnable block) {
        Logger logger = (Logger) LoggerFactory.getLogger(UnifyAlarmOpsService.class);
        Level original = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(level);
        try {
            block.run();
        } finally {
            logger.setLevel(original);
            logger.detachAppender(appender);
            appender.stop();
        }
        List<ILoggingEvent> events = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            if (level.equals(event.getLevel())) {
                events.add(event);
            }
        }
        return events;
    }

    @Test
    public void testUnifyAlarmConfigTreatsNullDataModelAsEmpty() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("http://alarm.example.test/hook");
        request.setContentType("text/plain");
        request.setInputTemplate("static body");
        request.setDataModel(null);

        service.testUnifyAlarmConfig(request);

        assertEquals("static body", restTemplate.entity.getBody());
        assertEquals("text/plain;charset=UTF-8",
                restTemplate.entity.getHeaders().getContentType().toString());
    }

    @Test
    public void testUnifyAlarmConfigRejectsNonHttpSchemeBeforeSending() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("ftp://alarm.example.test/hook");
        request.setContentType("application/json");
        request.setInputTemplate("t");
        request.setDataModel(new java.util.ArrayList<>());

        try {
            service.testUnifyAlarmConfig(request);
            fail("non-http scheme must be rejected");
        } catch (CommonException expected) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, expected.getCode());
        }
        assertNull("no request must hit the wire", restTemplate.url);
    }

    @Test
    public void testUnifyAlarmConfigRejectsNullEndpointBeforeSending() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint(null);
        request.setContentType("application/json");
        request.setInputTemplate("t");
        request.setDataModel(new java.util.ArrayList<>());

        try {
            service.testUnifyAlarmConfig(request);
            fail("null endpoint must be rejected");
        } catch (CommonException expected) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, expected.getCode());
        }
        assertNull(restTemplate.url);
    }

    // ------------------------------------------------------------------
    // masked endpoint (ordinary readers never see the webhook's query string)
    // ------------------------------------------------------------------

    /**
     * DingTalk/Feishu webhooks carry their credential in the query string. A reader who is not an
     * administrator gets a COPY with the query cut; the stored row and the unmasked read are untouched.
     */
    @Test
    public void maskedReadCutsTheQueryStringOfACopyOnly() {
        dao.config = config(OnOffEnum.ON, "https://oapi.dingtalk.com/robot/send?access_token=SECRET", "tpl");

        UnifyAlarmEntity masked = service.getUnifyAlarmConfig(true);

        assertEquals("https://oapi.dingtalk.com/robot/send?***", masked.getEndpoint());
        assertEquals("tpl", masked.getInputTemplate());
        assertEquals(OnOffEnum.ON, masked.getStatus());
        assertEquals("the stored row keeps its credential",
                "https://oapi.dingtalk.com/robot/send?access_token=SECRET", dao.config.getEndpoint());
        assertEquals("the unmasked read still answers the stored address", dao.config, service.getUnifyAlarmConfig(false));
        assertEquals("the plain read still answers the stored address", dao.config, service.getUnifyAlarmConfig());
        dao.config = null;
        assertNull(service.getUnifyAlarmConfig(true));
    }

    /**
     * The alarm page hands back what it was shown. For an ordinary account that is the masked address:
     * saving the form must keep the stored webhook instead of writing the mask, and the test button must
     * post to the stored webhook. A masked value that matches nothing stored names no real address.
     */
    @Test
    public void aSaveOrTestWithTheMaskedAddressMeansTheStoredOne() {
        dao.config = config(OnOffEnum.ON, "https://oapi.dingtalk.com/robot/send?access_token=SECRET", "tpl");
        UpdateAlarmConfigRequest save = new UpdateAlarmConfigRequest();
        save.setEndpoint("https://oapi.dingtalk.com/robot/send?***");
        save.setStatus(OnOffEnum.OFF);
        save.setContentType("application/json");
        save.setInputTemplate("new template");

        service.updateUnifyAlarmConfig(save);

        assertEquals(OnOffEnum.OFF, dao.updatedStatus);
        assertEquals("the mask is never stored", "https://oapi.dingtalk.com/robot/send?access_token=SECRET",
                dao.updatedEndpoint);
        assertEquals("new template", dao.updatedTemplate);

        TestAlarmConfigRequest test = new TestAlarmConfigRequest();
        test.setEndpoint("https://oapi.dingtalk.com/robot/send?***");
        test.setContentType("application/json");
        test.setInputTemplate("hi");
        service.testUnifyAlarmConfig(test);
        assertEquals("the test post goes to the stored webhook",
                "https://oapi.dingtalk.com/robot/send?access_token=SECRET", restTemplate.url);

        // a mask that is not the masked form of the stored address must be neither stored nor called
        TestAlarmConfigRequest stranger = new TestAlarmConfigRequest();
        stranger.setEndpoint("https://evil.example/hook?***");
        stranger.setContentType("application/json");
        stranger.setInputTemplate("hi");
        try {
            service.testUnifyAlarmConfig(stranger);
            fail("a masked value that matches nothing stored must be refused");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        UpdateAlarmConfigRequest strangerSave = new UpdateAlarmConfigRequest();
        strangerSave.setEndpoint("https://evil.example/hook?***");
        strangerSave.setStatus(OnOffEnum.ON);
        strangerSave.setContentType("application/json");
        strangerSave.setInputTemplate("x");
        try {
            service.updateUnifyAlarmConfig(strangerSave);
            fail("a masked value that matches nothing stored must be refused on save too");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        assertEquals("refused before anything was written", 1, dao.updateCount);
    }

    @Test
    public void maskingHandlesFragmentsPlainAddressesAndItsOwnOutput() {
        assertEquals("https://hooks.example.com/a", com.cs.core.util.AlarmEndpointGuard.maskQuery("https://hooks.example.com/a"));
        assertEquals("https://hooks.example.com/a?***", com.cs.core.util.AlarmEndpointGuard.maskQuery(
                "https://hooks.example.com/a?access_token=x"));
        assertEquals("https://hooks.example.com/a#***", com.cs.core.util.AlarmEndpointGuard.maskQuery(
                "https://hooks.example.com/a#token=x"));
        assertEquals("https://hooks.example.com/a?***", com.cs.core.util.AlarmEndpointGuard.maskQuery(
                "https://hooks.example.com/a?access_token=x#frag"));
        String once = com.cs.core.util.AlarmEndpointGuard.maskQuery("https://hooks.example.com/a?access_token=x");
        assertEquals("masking is idempotent", once, com.cs.core.util.AlarmEndpointGuard.maskQuery(once));
        assertFalse(com.cs.core.util.AlarmEndpointGuard.isMasked("https://hooks.example.com/a"));
        assertTrue(com.cs.core.util.AlarmEndpointGuard.isMasked(once));
        assertNull(com.cs.core.util.AlarmEndpointGuard.maskQuery(null));
    }

    // ------------------------------------------------------------------
    // trigger path
    // ------------------------------------------------------------------

    @Test
    public void triggerAlarmWithoutConfigRowIsSkipped() {
        // the unified alarm was never configured: there is no row to read the switch from
        dao.config = null;

        service.triggerAlarm(Collections.singletonMap("name", "x"));

        assertNull("nothing can be sent without a configured webhook", restTemplate.url);
    }

    @Test
    public void triggerAlarmSkipsSendWhenDisabled() {
        dao.config = config(OnOffEnum.OFF, "https://hooks.example.com/a", "${name}");

        service.triggerAlarm(Collections.singletonMap("name", "x"));

        assertNull(restTemplate.url);
    }

    @Test
    public void triggerAlarmSendsWhenEnabled() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "alert ${name}");

        service.triggerAlarm(Collections.singletonMap("name", "boom"));

        assertEquals("https://hooks.example.com/a", restTemplate.url);
        assertEquals("alert boom", restTemplate.entity.getBody());
    }

    @Test
    public void triggerAlarmSwallowsSendFailure() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${name}");
        RestTemplate failing = new RestTemplate() {
            @Override
            public <T> ResponseEntity<T> exchange(String url, HttpMethod method, HttpEntity<?> requestEntity,
                                                  Class<T> responseType, Object... uriVariables) {
                throw new org.springframework.web.client.ResourceAccessException("connection refused");
            }
        };
        try {
            Field field = UnifyAlarmOpsService.class.getDeclaredField("restTemplate");
            field.setAccessible(true);
            field.set(service, failing);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }

        // failure is caught and logged: the alert path must never break the API call
        service.triggerAlarm(Collections.singletonMap("name", "x"));
    }

    @Test
    public void triggerAlarmSwallowsGuardRejection() {
        dao.config = config(OnOffEnum.ON, "http://192.168.1.5/hook", "${name}");

        List<ILoggingEvent> errors = captureLog(Level.ERROR,
                () -> service.triggerAlarm(Collections.singletonMap("name", "x")));

        // guard rejects the private endpoint before any wire traffic; nothing propagates
        assertNull("no request must hit the wire", restTemplate.url);
        // and it is the guard that said no — logged like every swallowed delivery failure —
        // not a delivery skipped without a trace
        assertEquals("one error line for the rejected delivery", 1, errors.size());
        assertTrue(errors.get(0).getFormattedMessage(), errors.get(0).getFormattedMessage()
                .startsWith("Send alarm message failed,"));
        assertEquals(CommonException.class.getName(), errors.get(0).getThrowableProxy().getClassName());
        assertTrue(String.valueOf(errors.get(0).getThrowableProxy().getMessage()),
                errors.get(0).getThrowableProxy().getMessage().contains("alarm endpoint host is not allowed"));
    }

    /** The delivery path never breaks the API call: a thrown 5xx is swallowed, and logged with its stack trace. */
    @Test
    public void triggerAlarmSwallowsAWebhookServerErrorAndLogsIt() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${name}");
        restTemplate.answer = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("down");

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(UnifyAlarmOpsService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            service.triggerAlarm(Collections.singletonMap("name", "x"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertEquals("the request was sent", "https://hooks.example.com/a", restTemplate.url);
        List<ch.qos.logback.classic.spi.ILoggingEvent> errors = new java.util.ArrayList<>();
        for (ch.qos.logback.classic.spi.ILoggingEvent event : appender.list) {
            if (ch.qos.logback.classic.Level.ERROR.equals(event.getLevel())) {
                errors.add(event);
            }
        }
        assertEquals("one error line for the failed delivery", 1, errors.size());
        assertTrue(errors.get(0).getFormattedMessage(),
                errors.get(0).getFormattedMessage().contains("Send alarm message failed"));
        assertNotNull("the stack trace is logged", errors.get(0).getThrowableProxy());
        // create(...) answers a per-status subclass such as HttpServerErrorException$ServiceUnavailable
        assertTrue(String.valueOf(errors.get(0).getThrowableProxy().getClassName()),
                errors.get(0).getThrowableProxy().getClassName().startsWith(HttpServerErrorException.class.getName()));
    }

    /**
     * A failing API under load used to post one webhook per failed request — burying the webhook
     * target and, with a slow target, the alarm executor itself. One alarm per path per window now.
     */
    @Test
    public void triggerAlarmIsThrottledPerPathWithinTheWindow() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "alert ${path}");
        Map<String, String> pathA = Collections.singletonMap("path", "/api/a");
        Map<String, String> pathB = Collections.singletonMap("path", "/api/b");

        for (int i = 0; i < 50; i++) {
            service.triggerAlarm(pathA);
        }
        assertEquals("one alarm for the path inside the window", 1, restTemplate.sends);
        assertEquals("alert /api/a", restTemplate.entity.getBody());
        // the throttle sits in front of the meta-store lookup: a flood must not cost a query per request
        assertEquals(1, dao.configReads);

        service.triggerAlarm(pathB);
        assertEquals("another path has a window of its own", 2, restTemplate.sends);
        assertEquals(2, dao.configReads);
    }

    @Test
    public void aNewWindowOpensOnceTheCooldownIsOver() throws Exception {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${path}");
        final long[] now = {1_000_000L};
        inject("clock", (java.util.function.LongSupplier) () -> now[0]);
        Map<String, String> path = Collections.singletonMap("path", "/api/a");

        service.triggerAlarm(path);
        now[0] += UnifyAlarmOpsService.ALARM_COOLDOWN_MILLIS - 1;
        service.triggerAlarm(path);
        assertEquals("still inside the window", 1, restTemplate.sends);
        now[0] += 1;
        service.triggerAlarm(path);
        assertEquals("the window closed: the next failure is delivered", 2, restTemplate.sends);
    }

    /** A failed delivery holds the window too: a webhook that is down must not be hammered once per request. */
    @Test
    public void aFailedDeliveryAlsoHoldsTheWindow() throws Exception {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${path}");
        final int[] attempts = {0};
        RestTemplate failing = new RestTemplate() {
            @Override
            public <T> ResponseEntity<T> exchange(String url, HttpMethod method, HttpEntity<?> requestEntity,
                                                  Class<T> responseType, Object... uriVariables) {
                attempts[0]++;
                throw new org.springframework.web.client.ResourceAccessException("connection refused");
            }
        };
        UnifyAlarmOpsService target = new UnifyAlarmOpsService();
        Field restTemplateField = UnifyAlarmOpsService.class.getDeclaredField("restTemplate");
        restTemplateField.setAccessible(true);
        restTemplateField.set(target, failing);
        Field daoField = UnifyAlarmOpsService.class.getDeclaredField("unifyAlarmDao");
        daoField.setAccessible(true);
        daoField.set(target, dao);

        for (int i = 0; i < 20; i++) {
            target.triggerAlarm(Collections.singletonMap("path", "/api/a")); // failures are only logged
        }

        assertEquals(1, attempts[0]);
    }

    /** Sixteen requests of the same path racing for the first slot: exactly one is delivered. */
    @Test
    public void concurrentFailuresOfOnePathDeliverOnce() throws Exception {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${path}");
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            Thread thread = new Thread(() -> {
                try {
                    go.await();
                    // only the thread that wins the slot reaches the (single-threaded) recording template
                    service.triggerAlarm(Collections.singletonMap("path", "/api/a"));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            thread.start();
            threads.add(thread);
        }
        go.countDown();
        for (Thread thread : threads) {
            thread.join(10_000);
        }

        assertEquals(1, restTemplate.sends);
    }

    @Test
    public void testUnifyAlarmConfigIsNotThrottled() {
        // the "test" button exists to tell the operator whether the webhook works: every click sends
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${name}");
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        request.setEndpoint("https://hooks.example.com/a");
        request.setContentType("application/json");
        request.setInputTemplate("hi");
        service.testUnifyAlarmConfig(request);
        service.testUnifyAlarmConfig(request);

        assertEquals(2, restTemplate.sends);
    }

    @Test
    public void triggerAlarmSupportsSemicolonStrippedContentType() {
        dao.config = UnifyAlarmEntity.builder()
                .status(OnOffEnum.ON)
                .endpoint("https://hooks.example.com/a")
                .contentType("application/json;")
                .inputTemplate("${name}")
                .build();

        service.triggerAlarm(Collections.singletonMap("name", "v"));

        assertEquals("application/json;charset=UTF-8",
                restTemplate.entity.getHeaders().getContentType().toString());
        assertEquals("v", restTemplate.entity.getBody());
    }

    @Test
    public void templateWithoutPlaceholdersIsSentVerbatim() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "plain");

        service.triggerAlarm(Collections.emptyMap());

        assertEquals("plain", restTemplate.entity.getBody());
    }

    @Test
    public void dataModelValuesAreControlCharacterEscapedBeforeSubstitution() {
        dao.config = config(OnOffEnum.ON, "https://hooks.example.com/a", "${a}/${b}");

        service.triggerAlarm(new java.util.LinkedHashMap<String, String>() {{
            put("a", "x\ty");
            put("b", "plain");
        }});

        // tab escaped, plain value untouched
        assertEquals("x\\ty/plain", restTemplate.entity.getBody());
    }
}
