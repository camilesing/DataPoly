// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.interceptor;

import com.cs.common.enums.ParamTypeEnum;
import com.cs.persistence.dao.SystemParamDao;
import com.cs.persistence.entity.SystemParamEntity;
import com.cs.testing.ServletTestSupport;
import org.junit.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.http.*;

public class ExecutorInterceptorTest {

    private static SystemParamDao daoReturning(final SystemParamEntity entity) {
        return new SystemParamDao() {
            @Override
            public SystemParamEntity getByParamKey(String paramKey) {
                if (null != entity) {
                    throwEntityIfBroken();
                }
                return entity;
            }

            private void throwEntityIfBroken() {
                if ("BROKEN".equals(entity.getParamValue())) {
                    throw new IllegalStateException("simulated dao failure");
                }
            }
        };
    }

    private static SystemParamEntity param(String value) {
        return SystemParamEntity.builder()
                .paramKey("apiDocOpen")
                .paramType(ParamTypeEnum.BOOLEAN)
                .paramValue(value)
                .build();
    }

    private static HttpServletRequest apidocRequest(String uri) {
        return apidocRequest(uri, "");
    }

    /** A request whose raw URI is {@code uri} and that the container mapped under {@code contextPath}. */
    private static HttpServletRequest apidocRequest(String uri, String contextPath) {
        MockHttpServletRequest request = ServletTestSupport.request("GET", uri);
        request.setContextPath(contextPath);
        return request;
    }

    /** A response nothing is read back from; the preHandle verdict is the only thing asserted. */
    private static HttpServletResponse silentResponse() {
        return ServletTestSupport.response();
    }

    @Test
    public void missingParamFailsClosed() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(null));
        Assert.assertFalse(interceptor.preHandle(apidocRequest("/apidoc/swagger.json"), silentResponse(), new Object()));
    }

    @Test
    public void daoFailureFailsClosed() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(param("BROKEN")));
        Assert.assertFalse(interceptor.preHandle(apidocRequest("/apidoc/swagger.json"), silentResponse(), new Object()));
    }

    @Test
    public void explicitTrueAllows() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(param("true")));
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/apidoc/swagger.json"), silentResponse(), new Object()));
    }

    @Test
    public void explicitFalseRejects() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(param("false")));
        Assert.assertFalse(interceptor.preHandle(apidocRequest("/apidoc/swagger.json"), silentResponse(), new Object()));
    }

    @Test
    public void nonApidocPathAlwaysPasses() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(null));
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/api/anything"), silentResponse(), new Object()));
    }

    @Test
    public void percentEncodedPrefixIsDecodedBeforeCheck() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(null));
        // "/%61pidoc" is "/apidoc" after decoding — the lockdown must not be bypassable
        Assert.assertFalse(interceptor.preHandle(apidocRequest("/%61pidoc/swagger.json"), silentResponse(), new Object()));
        Assert.assertFalse(interceptor.preHandle(apidocRequest("/apid%6Fc/swagger.json"), silentResponse(), new Object()));
    }

    @Test
    public void plusInPathStaysLiteral() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(param("true")));
        // '+' is a literal character in a path, not an encoded space; "/api+doc" is not apidoc
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/api+doc/whatever"), silentResponse(), new Object()));
    }

    /**
     * Regression: {@code getRequestURI()} starts with the context path, so under a non-root
     * deployment the check compared "/ctx/apidoc/..." with "/apidoc", never matched, and a closed
     * switch still served the docs.
     */
    @Test
    public void closedSwitchRejectsApidocBehindAContextPath() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(null));
        String[] uris = {"/ctx/apidoc/swagger.json", "/ctx/apidoc/knife4j/index.html",
                "/ctx/%61pidoc/swagger.json", "/%63tx/apidoc/swagger.json"};
        for (String uri : uris) {
            MockHttpServletResponse response = ServletTestSupport.response();
            Assert.assertFalse(uri, interceptor.preHandle(apidocRequest(uri, "/ctx"), response, new Object()));
            Assert.assertEquals(uri + " must be answered with a 403", HttpServletResponse.SC_FORBIDDEN,
                    response.getStatus());
        }
        // a path that only starts with the context path string is not a path inside the application
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/ctxapidoc/swagger.json", "/ctx"),
                silentResponse(), new Object()));
    }

    /**
     * Regression for the spellings the container serves from the apidoc handler but the check did not see.
     * Tomcat maps on a path that has no path parameters and is decoded, and answers {@code getContextPath()}
     * with the request's own spelling — {@code /ctx;x=1}, {@code /%63tx} — while a container may also report the
     * bare {@code /ctx}. Each pair is a raw request line with the context path that came with it, as observed
     * against embedded Tomcat 10.1 and Spring MVC 6.2.
     */
    @Test
    public void closedSwitchRejectsApidocBehindAContextPathWithParametersOrEncoding() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(null));
        String[][] requests = {
                // a path parameter in the context path, echoed by the container / reported canonical
                {"/ctx;x=1/apidoc/knife4j/swagger.json", "/ctx;x=1"},
                {"/ctx;x=1/apidoc/knife4j/swagger.json", "/ctx"},
                // a path parameter inside the lockdown prefix
                {"/ctx/apidoc;x=1/knife4j/swagger.json", "/ctx"},
                {"/ctx;x=1/apidoc;x=1/knife4j/swagger.json", "/ctx;x=1"},
                // a percent-encoded context path, echoed as requested
                {"/%63tx/apidoc/knife4j/swagger.json", "/%63tx"},
                {"/%63tx;x=1/apidoc/knife4j/swagger.json", "/%63tx;x=1"},
                {"/%63tx/apidoc;x=1/knife4j/swagger.json", "/%63tx"},
                // Tomcat strips the parameters before decoding, so this one is not routed to apidoc at all;
                // it is refused all the same — the check errs on the closed side
                {"/ctx%3Bx=1/apidoc/knife4j/swagger.json", "/ctx%3Bx=1"}};
        for (String[] request : requests) {
            MockHttpServletResponse response = ServletTestSupport.response();
            Assert.assertFalse(request[0] + " (context path " + request[1] + ")",
                    interceptor.preHandle(apidocRequest(request[0], request[1]), response, new Object()));
            Assert.assertEquals(request[0] + " must be answered with a 403", HttpServletResponse.SC_FORBIDDEN,
                    response.getStatus());
        }
    }

    /** Parameters and encoding elsewhere in the path do not turn an ordinary API call into an apidoc request. */
    @Test
    public void nonApidocPathsWithParametersOrEncodingBehindAContextPathPass() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(null));

        Assert.assertTrue(interceptor.preHandle(apidocRequest("/ctx;x=1/api/anything", "/ctx;x=1"),
                silentResponse(), new Object()));
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/ctx/api;x=1/anything", "/ctx"), silentResponse(), new Object()));
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/%63tx/api/anything", "/%63tx"), silentResponse(), new Object()));
        // the context path alone (with its parameter) is not apidoc either
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/ctx;x=1", "/ctx;x=1"), silentResponse(), new Object()));
    }

    @Test
    public void openSwitchStillServesApidocBehindAContextPath() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(param("true")));
        MockHttpServletResponse response = ServletTestSupport.response();

        Assert.assertTrue(interceptor.preHandle(apidocRequest("/ctx/apidoc/swagger.json", "/ctx"),
                response, new Object()));
        Assert.assertEquals("the response is left as it was when the switch is open", 200, response.getStatus());
        Assert.assertEquals("", response.getContentAsString());
    }

    @Test
    public void nonApidocPathsBehindAContextPathPassWithTheSwitchClosed() throws Exception {
        ExecutorInterceptor interceptor = new ExecutorInterceptor(daoReturning(null));

        Assert.assertTrue(interceptor.preHandle(apidocRequest("/ctx/api/anything", "/ctx"), silentResponse(), new Object()));
        Assert.assertTrue(interceptor.preHandle(apidocRequest("/ctx", "/ctx"), silentResponse(), new Object()));
    }

    @Test
    public void apiDocSwitchLookupIsCachedWithinTtl() throws Exception {
        final int[] calls = {0};
        SystemParamDao countingDao = new SystemParamDao() {
            @Override
            public SystemParamEntity getByParamKey(String paramKey) {
                calls[0]++;
                return null;
            }
        };
        ExecutorInterceptor interceptor = new ExecutorInterceptor(countingDao);
        for (int i = 0; i < 5; i++) {
            Assert.assertFalse(interceptor.preHandle(apidocRequest("/apidoc/swagger.json"), silentResponse(), new Object()));
        }
        Assert.assertEquals("closed-switch probes within the TTL must hit the DB once",
                1, calls[0]);
    }
}
