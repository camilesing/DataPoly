// Use of this source code is governed by a BSD-style license
package com.cs.core.servlet;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.Assert.*;

/**
 * Request wrapper installed for authenticators that need the body. Besides replaying the cached
 * bytes for readers, a form body — which the container can no longer parse once the wrapper
 * drained it — is decoded lazily from those bytes and merged with the query string parameters.
 * The wrapped request is a hand-written proxy fake, like the other servlet tests of this package
 * (no spring-test on the classpath).
 */
public class CachedBodyHttpServletRequestTest {

    private static final String FORM = "application/x-www-form-urlencoded";

    private static class StubServletInputStream extends ServletInputStream {
        private final ByteArrayInputStream delegate;

        StubServletInputStream(byte[] body) {
            this.delegate = new ByteArrayInputStream(null == body ? new byte[0] : body);
        }

        @Override
        public int read() {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
            return delegate.read(b, off, len);
        }

        @Override
        public boolean isFinished() {
            return delegate.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
        }
    }

    /** Wrapped request answering from its query string only, exactly like a drained container request. */
    private static HttpServletRequest wrapped(String contentType, String encoding,
                                              Map<String, String[]> queryParameters, byte[] body) {
        return wrapped(contentType, () -> encoding, queryParameters, body);
    }

    /**
     * The charset is fetched lazily, on every form parse, so a test can turn that call into a meeting point.
     */
    private static HttpServletRequest wrapped(String contentType, Supplier<String> encoding,
                                              Map<String, String[]> queryParameters, byte[] body) {
        return (HttpServletRequest) Proxy.newProxyInstance(CachedBodyHttpServletRequestTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getContentType":
                            return contentType;
                        case "getCharacterEncoding":
                            return encoding.get();
                        case "getParameterMap": {
                            Map<String, String[]> copy = new LinkedHashMap<>();
                            queryParameters.forEach((name, values) -> copy.put(name, values.clone()));
                            return copy;
                        }
                        case "getParameterValues":
                            return queryParameters.get((String) args[0]);
                        case "getParameter": {
                            String[] values = queryParameters.get((String) args[0]);
                            return null == values || 0 == values.length ? null : values[0];
                        }
                        case "getParameterNames":
                            return Collections.enumeration(queryParameters.keySet());
                        case "getInputStream":
                            return new StubServletInputStream(body);
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "stubWrappedRequest";
                        default:
                            return null;
                    }
                });
    }

    private static CachedBodyHttpServletRequest wrap(String contentType, String encoding,
                                                     Map<String, String[]> query, String body) throws Exception {
        return new CachedBodyHttpServletRequest(wrapped(contentType, encoding, query,
                null == body ? new byte[0] : body.getBytes(StandardCharsets.UTF_8)), 1024);
    }

    /** Map equality would compare the String[] values by reference: compare keys and arrays. */
    private static void assertParameters(Map<String, String[]> actual, Map<String, String[]> expected) {
        assertNotNull(actual);
        assertEquals(expected.keySet(), actual.keySet());
        for (Map.Entry<String, String[]> entry : expected.entrySet()) {
            assertArrayEquals(entry.getKey(), entry.getValue(), actual.get(entry.getKey()));
        }
    }

    private static Map<String, String[]> parameters(Object... namesAndValues) {
        Map<String, String[]> expected = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            @SuppressWarnings("unchecked")
            List<String> values = (List<String>) namesAndValues[i + 1];
            expected.put((String) namesAndValues[i], values.toArray(new String[0]));
        }
        return expected;
    }

    @Test
    public void formBodyIsParsedFromTheCachedBytes() throws Exception {
        CachedBodyHttpServletRequest request = wrap(FORM, null, Collections.emptyMap(), "a=1&b=x%20y&c");

        assertParameters(request.getParameterMap(),
                parameters("a", Collections.singletonList("1"), "b", Collections.singletonList("x y"),
                        "c", Collections.singletonList("")));
        assertArrayEquals(new String[]{"x y"}, request.getParameterValues("b"));
        assertEquals("1", request.getParameter("a"));
        assertEquals("", request.getParameter("c"));
        assertNull("an unknown name has no values", request.getParameterValues("missing"));
        assertNull(request.getParameter("missing"));
        assertEquals(Arrays.asList("a", "b", "c"), Collections.list(request.getParameterNames()));
    }

    @Test
    public void formBodyMergesWithTheQueryStringKeepingQueryValuesFirst() throws Exception {
        Map<String, String[]> query = new HashMap<>();
        query.put("q", new String[]{"from-query"});
        query.put("a", new String[]{"query-a"});
        CachedBodyHttpServletRequest request = wrap(FORM + ";charset=UTF-8", "UTF-8", query,
                "a=body-a&a=body-b");

        assertArrayEquals(new String[]{"query-a", "body-a", "body-b"}, request.getParameterValues("a"));
        assertEquals("the first value is still the query string one", "query-a", request.getParameter("a"));
        assertEquals("from-query", request.getParameter("q"));
        assertParameters(request.getParameterMap(), parameters(
                "q", Collections.singletonList("from-query"),
                "a", Arrays.asList("query-a", "body-a", "body-b")));
    }

    @Test
    public void formContentTypeWithAnEmptyBodyLeavesTheQueryParametersAlone() throws Exception {
        Map<String, String[]> query = new HashMap<>();
        query.put("q", new String[]{"from-query"});
        assertParameters(wrap(FORM, null, query, null).getParameterMap(),
                parameters("q", Collections.singletonList("from-query")));
        assertParameters(wrap(FORM, null, query, "").getParameterMap(),
                parameters("q", Collections.singletonList("from-query")));
    }

    @Test
    public void nonFormContentTypesDelegateAndNeverReadTheBody() throws Exception {
        Map<String, String[]> query = new HashMap<>();
        query.put("a", new String[]{"from-query"});
        for (String contentType : new String[]{"application/json", "multipart/form-data; boundary=x",
                "text/plain", null}) {
            CachedBodyHttpServletRequest request = wrap(contentType, null, query, "a=from-body");
            assertParameters(request.getParameterMap(), parameters("a", Collections.singletonList("from-query")));
            assertArrayEquals("the body stays untouched for readers: " + contentType,
                    "a=from-body".getBytes(StandardCharsets.UTF_8), request.body());
        }
    }

    @Test
    public void bodyCharsetComesFromTheRequestAndDefaultsToUtf8() throws Exception {
        String encodedName = "%E5%90%8D"; // UTF-8 bytes of 名, percent-encoded
        assertEquals("名", wrap(FORM, null, Collections.emptyMap(), "n=" + encodedName).getParameter("n"));
        assertEquals("名", wrap(FORM, "UTF-8", Collections.emptyMap(), "n=" + encodedName).getParameter("n"));
        // a declared single-byte charset decodes the same three bytes into three characters
        assertEquals(3, wrap(FORM, "ISO-8859-1", Collections.emptyMap(), "n=" + encodedName)
                .getParameter("n").length());
    }

    /** {@code getCharacterEncoding()} may answer a name no charset has: the form body is still decoded as UTF-8. */
    @Test
    public void anUnknownCharsetNameStillDecodesTheFormBodyAsUtf8() throws Exception {
        String encodedName = "%E5%90%8D"; // UTF-8 bytes of 名, percent-encoded
        assertEquals("名", wrap(FORM, "not a charset", Collections.emptyMap(), "n=" + encodedName).getParameter("n"));
    }

    @Test
    public void brokenPairsAreDroppedAndRepeatedNamesKeepEveryValue() throws Exception {
        CachedBodyHttpServletRequest request = wrap(FORM, null, Collections.emptyMap(),
                "tag=x&tag=y&bad=%zz&k=v%zz&&empty=&plain");
        assertParameters(request.getParameterMap(), parameters(
                "tag", Arrays.asList("x", "y"), "empty", Collections.singletonList(""),
                "plain", Collections.singletonList("")));
    }

    /**
     * Concurrent first lookups all see the same parameters, and the cached body is parsed exactly once. The
     * parse asks the wrapped request for its charset; that call is made the meeting point: the first thread to
     * get there waits until every thread has arrived. Under the guard the others cannot arrive — the lock holds
     * them off until the parse is done — so the wait must time out and the count must stay 1. Without the
     * guard all eight threads reach the call and the body is parsed eight times.
     */
    @Test
    public void concurrentFirstLookupsParseTheCachedBodyOnce() throws Exception {
        final int threads = 8;
        final CountDownLatch arrived = new CountDownLatch(threads);
        Supplier<String> charsetGate = () -> {
            arrived.countDown();
            try {
                arrived.await(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "UTF-8";
        };
        final CachedBodyHttpServletRequest request = new CachedBodyHttpServletRequest(
                wrapped(FORM, charsetGate, Collections.emptyMap(), "a=1&b=2".getBytes(StandardCharsets.UTF_8)), 1024);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch start = new CountDownLatch(1);
        List<Future<Map<String, String[]>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return request.getParameterMap();
                }));
            }
            start.countDown();
            Map<String, String[]> expected = parameters("a", Collections.singletonList("1"),
                    "b", Collections.singletonList("2"));
            for (Future<Map<String, String[]>> future : futures) {
                assertParameters(future.get(5, TimeUnit.SECONDS), expected);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals("the cached body must be parsed once, not once per racing thread", 1, request.parseCount());
    }
}
