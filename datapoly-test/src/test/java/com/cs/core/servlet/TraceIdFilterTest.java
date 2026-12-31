// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.consts.Constants;
import com.cs.common.util.TraceIdUtils;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.MDC;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * The servlet services' trace id binding without a container: the gateway's id (the header) is
 * what the MDC holds while the request is handled and what the answer carries back; a direct
 * caller without the header gets a fresh id; a value that must never reach a log line is replaced;
 * the binding never outlives the request, not even when the request fails. The registration is
 * pinned too: everything, first, and on the dispatches that run elsewhere or later.
 */
public class TraceIdFilterTest {

    private static final String UUID = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    private final TraceIdFilter filter = new TraceIdFilter();
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @Before
    public void setUp() {
        request = new MockHttpServletRequest("POST", "/api/demo");
        response = new MockHttpServletResponse();
        assertNull("a clean thread to begin with", MDC.get(Constants.TRACE_ID_MDC_KEY));
    }

    @After
    public void clearMdc() {
        MDC.clear();
    }

    /** A chain that records what the MDC holds the moment the request is being handled. */
    private static FilterChain recording(AtomicReference<String> seen) {
        return (req, res) -> seen.set(MDC.get(Constants.TRACE_ID_MDC_KEY));
    }

    @Test
    public void theGatewayIdIsBoundForTheRequestAndWrittenBack() throws Exception {
        String gatewayId = TraceIdUtils.generate();
        request.addHeader(Constants.REQUEST_HEADER_TRACE_ID, gatewayId);
        AtomicReference<String> seen = new AtomicReference<>();

        filter.doFilter(request, response, recording(seen));

        assertEquals("every line logged while the request is handled carries the gateway's id", gatewayId, seen.get());
        assertEquals("and the caller sees it on the answer", gatewayId, response.getHeader(Constants.REQUEST_HEADER_TRACE_ID));
        assertNull("cleared once the request is done", MDC.get(Constants.TRACE_ID_MDC_KEY));
    }

    @Test
    public void aDirectCallerWithoutTheHeaderGetsAFreshId() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();

        filter.doFilter(request, response, recording(seen));

        assertTrue("a canonical UUID: " + seen.get(), seen.get().matches(UUID));
        assertEquals(seen.get(), response.getHeader(Constants.REQUEST_HEADER_TRACE_ID));
        assertNull(MDC.get(Constants.TRACE_ID_MDC_KEY));
    }

    /** A line break, a bracket, a space, an over-long value, an empty one: replaced, never logged. */
    @Test
    public void aMalformedHeaderIsReplacedNotLogged() throws Exception {
        String[] malformed = {"abc\r\n[INFO ] [main] forged", "with space", "x".repeat(65), "", "[traceId]", "a\tb"};
        for (String value : malformed) {
            request = new MockHttpServletRequest("POST", "/api/demo");
            response = new MockHttpServletResponse();
            request.addHeader(Constants.REQUEST_HEADER_TRACE_ID, value);
            AtomicReference<String> seen = new AtomicReference<>();

            filter.doFilter(request, response, recording(seen));

            assertTrue(value + " was replaced by " + seen.get(), seen.get().matches(UUID));
            assertNotEquals(value, seen.get());
            assertEquals(seen.get(), response.getHeader(Constants.REQUEST_HEADER_TRACE_ID));
            assertNull(MDC.get(Constants.TRACE_ID_MDC_KEY));
        }
    }

    @Test
    public void theIdIsClearedEvenWhenTheChainFails() throws Exception {
        request.addHeader(Constants.REQUEST_HEADER_TRACE_ID, "gateway-id");
        IOException failure = new IOException("handler failed");
        try {
            filter.doFilter(request, response, (req, res) -> {
                throw failure;
            });
            fail("the failure must reach the container");
        } catch (IOException expected) {
            assertSame(failure, expected);
        }
        assertNull("the next request on this thread must not inherit the id", MDC.get(Constants.TRACE_ID_MDC_KEY));
    }

    /**
     * The one registration: everything, first, and on the dispatches that run elsewhere or later.
     * The dispatcher types have no getter, so the registration is started against a recording
     * servlet context and what it hands to the container is read back.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void registrationCoversEveryRequestFirstAndEveryDispatch() throws Exception {
        FilterRegistrationBean<TraceIdFilter> registration = TraceIdFilter.registration();
        assertEquals(Ordered.HIGHEST_PRECEDENCE, registration.getOrder());

        AtomicReference<Filter> registered = new AtomicReference<>();
        AtomicReference<EnumSet<DispatcherType>> dispatcherTypes = new AtomicReference<>();
        AtomicReference<List<String>> urlPatterns = new AtomicReference<>();
        FilterRegistration.Dynamic dynamic = (FilterRegistration.Dynamic) Proxy.newProxyInstance(
                FilterRegistration.Dynamic.class.getClassLoader(), new Class<?>[]{FilterRegistration.Dynamic.class},
                (proxy, method, args) -> {
                    if ("addMappingForUrlPatterns".equals(method.getName())) {
                        dispatcherTypes.set((EnumSet<DispatcherType>) args[0]);
                        urlPatterns.set(List.of((String[]) args[2]));
                    }
                    return null;
                });
        ServletContext servletContext = (ServletContext) Proxy.newProxyInstance(
                ServletContext.class.getClassLoader(), new Class<?>[]{ServletContext.class},
                (proxy, method, args) -> {
                    if ("addFilter".equals(method.getName()) && null != args && args.length == 2
                            && args[1] instanceof Filter) {
                        registered.set((Filter) args[1]);
                        return dynamic;
                    }
                    return null;
                });

        registration.onStartup(servletContext);

        assertTrue(String.valueOf(registered.get()), registered.get() instanceof TraceIdFilter);
        assertEquals(List.of("/*"), urlPatterns.get());
        assertEquals(EnumSet.of(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR),
                dispatcherTypes.get());
    }
}
