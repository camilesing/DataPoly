// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.model;

import com.cs.common.dto.ResultEntity;
import com.cs.common.enums.DataTypeFormatEnum;
import com.cs.core.exec.ApiAssignmentCache;
import com.cs.core.exec.ApiExecuteService;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.testing.ServletTestSupport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * HttpApiServlet dispatch for every supported HTTP method, response format selection
 * (full ResultEntity vs data-only) and the printSqlLog flag pass-through.
 */
public class HttpApiServletTest {

    private FakeApiExecuteService apiExecuteService;
    private ApiAssignmentEntity apiConfig;
    private MockHttpServletResponse response;

    @Before
    public void setUp() {
        apiExecuteService = new FakeApiExecuteService();
        apiConfig = new ApiAssignmentEntity();
        Map<DataTypeFormatEnum, String> responseFormat = new HashMap<>();
        responseFormat.put(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT, "true");
        apiConfig.setResponseFormat(responseFormat);
        ApiAssignmentCache.set(apiConfig);
        response = ServletTestSupport.response();
    }

    @After
    public void tearDown() {
        ApiAssignmentCache.remove();
    }

    @Test
    public void getReturnsFullResultEntityWhenSystemFormatEnabled() throws Exception {
        apiExecuteService.result = ResultEntity.success("payload-data");
        HttpApiServlet servlet = new HttpApiServlet(apiExecuteService, false);

        servlet.service(request("GET"), response);

        assertEquals(1, apiExecuteService.calls.size());
        assertSame(apiConfig, apiExecuteService.calls.get(0)[0]);
        String body = ServletTestSupport.body(response);
        assertTrue("system format must wrap the data in a ResultEntity, was: " + body,
                body.contains("\"code\"") && body.contains("\"success\"") && body.contains("payload-data"));
    }

    @Test
    public void allSupportedMethodsAreDispatchedToProcess() throws Exception {
        apiExecuteService.result = ResultEntity.success("m");
        HttpApiServlet servlet = new HttpApiServlet(apiExecuteService, false);
        for (String method : new String[]{"GET", "HEAD", "POST", "PUT", "DELETE"}) {
            response = ServletTestSupport.response();
            servlet.service(request(method), response);
            assertEquals("method " + method + " must be handled", 1, apiExecuteService.calls.size());
            assertEquals(method, apiExecuteService.lastMethod);
            apiExecuteService.calls.clear();
        }
    }

    @Test
    public void systemFormatDisabledReturnsOnlyDataPart() throws Exception {
        apiConfig.getResponseFormat().put(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT, "false");
        apiExecuteService.result = ResultEntity.success("only-data");
        HttpApiServlet servlet = new HttpApiServlet(apiExecuteService, false);

        servlet.service(request("POST"), response);

        String body = ServletTestSupport.body(response);
        assertEquals("\"only-data\"", body);
    }

    @Test
    public void systemFormatDefaultWhenEntryMissing() throws Exception {
        apiConfig.getResponseFormat().remove(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT);
        apiExecuteService.result = ResultEntity.success("d");
        HttpApiServlet servlet = new HttpApiServlet(apiExecuteService, false);

        servlet.service(request("GET"), response);
        // missing config defaults to the system format (only "false" disables it)
        assertTrue(ServletTestSupport.body(response).contains("\"code\""));
    }

    @Test
    public void printSqlLogFlagIsForwardedToExecuteService() throws Exception {
        apiExecuteService.result = ResultEntity.success("d");

        HttpApiServlet verbose = new HttpApiServlet(apiExecuteService, true);
        verbose.service(request("GET"), response);
        assertEquals(Boolean.TRUE, apiExecuteService.calls.get(0)[2]);

        apiExecuteService.calls.clear();
        HttpApiServlet quiet = new HttpApiServlet(apiExecuteService, false);
        quiet.service(request("GET"), response);
        assertEquals(Boolean.FALSE, apiExecuteService.calls.get(0)[2]);
    }

    /**
     * The serialized ResultEntity goes to the response writer verbatim. The servlet decides no
     * charset at all — the response encoding (UTF-8) is set by AuthenticationFilter in front of it,
     * which is where it is asserted — so the mock response here comes with UTF-8 set, as it would
     * be behind that filter.
     */
    @Test
    public void writesJsonToResponseWriter() throws Exception {
        apiExecuteService.result = ResultEntity.success("数据");
        HttpApiServlet servlet = new HttpApiServlet(apiExecuteService, false);
        servlet.service(request("GET"), response);
        String body = ServletTestSupport.body(response);
        assertTrue("body must carry the data as it was serialized, was: " + body, body.endsWith("\"data\":\"数据\"}"));
    }

    // ----------------------------------------------------------- the script's response override (resp module)

    private static ApiExecuteService.ExecutedResponse executed(ResultEntity<Object> entity,
                                                               com.cs.core.exec.module.ScriptResponseOverride override) {
        return ApiExecuteService.ExecutedResponse.of(entity, override);
    }

    @Test
    public void anExitAnswersTheScriptsEntityWithItsCodeAndStatus() throws Exception {
        com.cs.core.exec.module.ScriptResponseOverride override = new com.cs.core.exec.module.ScriptResponseOverride();
        override.status(200);
        override.exit(4001, "insufficient balance", java.util.Collections.singletonMap("due", 9));
        apiExecuteService.executed = executed(ResultEntity.of(4001, "insufficient balance",
                java.util.Collections.singletonMap("due", 9)), override);
        HttpServletRequest post = request("POST");
        new HttpApiServlet(apiExecuteService, false).service(post, response);

        assertEquals(200, response.getStatus());
        String body = ServletTestSupport.body(response);
        assertTrue(body, body.contains("\"code\":4001") && body.contains("insufficient balance") && body.contains("\"due\":9"));
        // the filter behind reads the decision off the request
        assertSame(override, post.getAttribute(com.cs.core.exec.module.ScriptResponseOverride.REQUEST_ATTRIBUTE));
    }

    @Test
    public void aStatusAndHeadersApplyOnTopOfTheSerializedResult() throws Exception {
        com.cs.core.exec.module.ScriptResponseOverride override = new com.cs.core.exec.module.ScriptResponseOverride();
        override.status(202);
        override.header("X-Trace-Id", "abc");
        override.header("Content-Length", "999");
        apiExecuteService.executed = executed(ResultEntity.success("d"), override);
        new HttpApiServlet(apiExecuteService, false).service(request("GET"), response);

        assertEquals(202, response.getStatus());
        assertEquals("abc", response.getHeader("X-Trace-Id"));
        assertNull("the container owns Content-Length", response.getHeader("Content-Length"));
        assertTrue(ServletTestSupport.body(response).contains("\"d\""));
    }

    @Test
    public void aTextBodyIsWrittenRawWithItsContentTypeInsteadOfTheResultEntity() throws Exception {
        com.cs.core.exec.module.ScriptResponseOverride override = new com.cs.core.exec.module.ScriptResponseOverride();
        override.text("<xml><a>1</a></xml>", "application/xml; charset=UTF-8");
        override.header("Cache-Control", "no-store");
        apiExecuteService.executed = executed(ResultEntity.success("never written"), override);
        new HttpApiServlet(apiExecuteService, false).service(request("GET"), response);

        assertEquals(200, response.getStatus());
        assertEquals("application/xml; charset=UTF-8", response.getContentType());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals("<xml><a>1</a></xml>", ServletTestSupport.body(response));
        assertFalse(ServletTestSupport.body(response).contains("code"));
    }

    /** A download: the safe Content-Disposition, the content type, the bytes whole — never the ResultEntity. */
    @Test
    public void aDownloadAnswersTheBytesWithASafeContentDisposition() throws Exception {
        com.cs.core.exec.module.ScriptResponseOverride override = new com.cs.core.exec.module.ScriptResponseOverride();
        override.download(new byte[]{1, 2, 3, (byte) 0xff}, "..\\x/rep\"ort.bin", "application/octet-stream");
        override.header("Cache-Control", "no-store");
        apiExecuteService.executed = executed(ResultEntity.success("never written"), override);
        new HttpApiServlet(apiExecuteService, false).service(request("POST"), response);

        assertEquals(200, response.getStatus());
        assertEquals("attachment; filename=\"report.bin\"", response.getHeader("Content-Disposition"));
        assertTrue("octet-stream, the mock appends the response's charset: " + response.getContentType(),
                response.getContentType().startsWith("application/octet-stream"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals(4, response.getContentLength());
        assertArrayEquals(new byte[]{1, 2, 3, (byte) 0xff}, response.getContentAsByteArray());

        // a download that named no content type: octet-stream
        com.cs.core.exec.module.ScriptResponseOverride plain = new com.cs.core.exec.module.ScriptResponseOverride();
        plain.download("x".getBytes(java.nio.charset.StandardCharsets.UTF_8), "x.txt", null);
        apiExecuteService.executed = executed(ResultEntity.success("never written"), plain);
        MockHttpServletResponse second = ServletTestSupport.response();
        new HttpApiServlet(apiExecuteService, false).service(request("POST"), second);
        assertTrue("octet-stream, the mock appends the response's charset: " + second.getContentType(),
                second.getContentType().startsWith("application/octet-stream"));
        assertEquals("attachment; filename=\"x.txt\"", second.getHeader("Content-Disposition"));
    }
    @Test
    public void aRedirectAnswersALocationAndNoBody() throws Exception {
        com.cs.core.exec.module.ScriptResponseOverride override = new com.cs.core.exec.module.ScriptResponseOverride();
        override.redirect("/login?next=%2Fx", 307);
        apiExecuteService.executed = executed(ResultEntity.success("never written"), override);
        new HttpApiServlet(apiExecuteService, false).service(request("GET"), response);

        assertEquals(307, response.getStatus());
        assertEquals("/login?next=%2Fx", response.getHeader("Location"));
        assertEquals("", ServletTestSupport.body(response));
    }

    /** Nothing decided: the servlet behaves as before and still publishes the (empty) override. */
    @Test
    public void anEngineThatDecidedNothingAnswersAsBefore() throws Exception {
        com.cs.core.exec.module.ScriptResponseOverride override = new com.cs.core.exec.module.ScriptResponseOverride();
        apiExecuteService.executed = executed(ResultEntity.success("plain"), override);
        HttpServletRequest get = request("GET");
        new HttpApiServlet(apiExecuteService, false).service(get, response);

        assertEquals(200, response.getStatus());
        assertTrue(ServletTestSupport.body(response).contains("\"plain\""));
        assertSame(override, get.getAttribute(com.cs.core.exec.module.ScriptResponseOverride.REQUEST_ATTRIBUTE));
    }

    /** A {@code method} request for /api/demo from the executor's own address. */
    private HttpServletRequest request(String method) {
        MockHttpServletRequest request = ServletTestSupport.request(method, "/api/demo");
        request.setRemoteAddr("10.0.0.1");
        return request;
    }

    private static class FakeApiExecuteService extends ApiExecuteService {
        ResultEntity<Object> result = ResultEntity.success("default");
        /** What the (stubbed) engine decided about the response; null = nothing, the plain entity is answered. */
        ApiExecuteService.ExecutedResponse executed;
        final List<Object[]> calls = new ArrayList<>();
        volatile String lastMethod;

        @Override
        public ResultEntity<Object> execute(ApiAssignmentEntity config, jakarta.servlet.http.HttpServletRequest request,
                                            boolean printSqlLog) {
            calls.add(new Object[]{config, request, printSqlLog});
            lastMethod = request.getMethod();
            return result;
        }

        @Override
        public ExecutedResponse executeWithResponse(ApiAssignmentEntity config, jakarta.servlet.http.HttpServletRequest request,
                                                    boolean printSqlLog) {
            calls.add(new Object[]{config, request, printSqlLog});
            lastMethod = request.getMethod();
            return null == executed ? executed(result, new com.cs.core.exec.module.ScriptResponseOverride()) : executed;
        }
    }
}
