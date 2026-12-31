// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import jakarta.servlet.ServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

/**
 * Servlet request/response stand-ins on top of spring-test's mock web objects: a request is built by
 * setting what the test means (method, URI, headers, parameters, body, peer address) and answers every
 * other question like a real container would, instead of a proxy that only knows the handful of methods
 * its author anticipated and answers {@code null} to the rest.
 */
public final class ServletTestSupport {

    private ServletTestSupport() {
    }

    /** A {@code GET /} request with no headers, parameters or body. */
    public static MockHttpServletRequest request() {
        return request("GET", "/");
    }

    /** A {@code method} request for {@code uri}, as raw as given: no headers, parameters or body. */
    public static MockHttpServletRequest request(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }

    /** A {@link ServletInputStream} over {@code body}: what a request's {@code getInputStream} hands out. */
    public static ServletInputStream inputStream(byte[] body) {
        MockHttpServletRequest carrier = new MockHttpServletRequest();
        carrier.setContent(body);
        return carrier.getInputStream();
    }

    /** The stream of a request without a body: it reads to its end at once. */
    public static ServletInputStream emptyStream() {
        return inputStream(new byte[0]);
    }

    /**
     * A response that records the status and the headers it was given and collects whatever was
     * written to its writer or output stream, read back as UTF-8 — the encoding the services' filters
     * set in front of a servlet, which a servlet behind them relies on.
     */
    public static MockHttpServletResponse response() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return response;
    }

    /** What was written to {@code response}, as UTF-8 text. */
    public static String body(MockHttpServletResponse response) {
        try {
            return response.getContentAsString(StandardCharsets.UTF_8);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 is always available", e);
        }
    }
}
