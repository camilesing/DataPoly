// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.consts.Constants;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the {@code req} module shows a script of the request it serves: the method, the content type,
 * the headers (name to its list of values, the names as the servlet spells them), the peer address and
 * the client address the gateway wrote. An immutable copy taken once per execution — the script never
 * holds the servlet request itself, so it can neither read the body stream twice nor touch the response.
 * A debug run (the manager's {@code POST /assignment/debug}) has no request: {@link #EMPTY}.
 */
public final class RequestView {

    /** The view of a run without a request: no method, no headers, no addresses. */
    public static final RequestView EMPTY = new RequestView(null, null, Collections.emptyMap(), null, null);

    private final String method;
    private final String contentType;
    private final Map<String, List<String>> headers;
    private final String remoteAddr;
    /** The client address the gateway's {@code ClientAddressFilter} decided on, or null when the request did not come through it. */
    private final String clientIp;

    private RequestView(String method, String contentType, Map<String, List<String>> headers,
                        String remoteAddr, String clientIp) {
        this.method = method;
        this.contentType = contentType;
        this.headers = headers;
        this.remoteAddr = remoteAddr;
        this.clientIp = clientIp;
    }

    /** Copies what the view shows of the request; the headers are a snapshot, later changes are not seen. */
    public static RequestView of(HttpServletRequest request) {
        if (null == request) {
            return EMPTY;
        }
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            if (null == name) {
                continue;
            }
            headers.put(name, Collections.unmodifiableList(new ArrayList<>(Collections.list(request.getHeaders(name)))));
        }
        return new RequestView(request.getMethod(), request.getContentType(), Collections.unmodifiableMap(headers),
                request.getRemoteAddr(), request.getHeader(Constants.REQUEST_HEADER_CLIENT_IP));
    }

    /** A view built from parts, for the debug path and the tests. */
    public static RequestView of(String method, String contentType, Map<String, List<String>> headers,
                                String remoteAddr, String clientIp) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        if (null != headers) {
            headers.forEach((name, values) -> copy.put(name,
                    Collections.unmodifiableList(new ArrayList<>(null == values ? Collections.emptyList() : values))));
        }
        return new RequestView(method, contentType, Collections.unmodifiableMap(copy), remoteAddr, clientIp);
    }

    public String getMethod() {
        return method;
    }

    public String getContentType() {
        return contentType;
    }

    /** The header names as the servlet spelled them, in the order they came. */
    public List<String> getHeaderNames() {
        return new ArrayList<>(headers.keySet());
    }

    /** Every value of the header under the name (case-insensitive like the servlet), empty when the request did not carry it. */
    public List<String> getHeaderValues(String name) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return Collections.emptyList();
    }

    /** The first value of the header, null when the request did not carry it. */
    public String getHeader(String name) {
        List<String> values = getHeaderValues(name);
        return values.isEmpty() ? null : values.get(0);
    }

    public boolean hasHeader(String name) {
        return !getHeaderValues(name).isEmpty();
    }

    /** The address of the peer the executor answered; behind the gateway that is the gateway itself. */
    public String getRemoteAddr() {
        return remoteAddr;
    }

    /** The client address the gateway wrote into {@value Constants#REQUEST_HEADER_CLIENT_IP}; null without the gateway. */
    public String getClientIpHeader() {
        return clientIp;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof RequestView)) {
            return false;
        }
        RequestView that = (RequestView) o;
        return Objects.equals(method, that.method) && Objects.equals(contentType, that.contentType)
                && Objects.equals(headers, that.headers) && Objects.equals(remoteAddr, that.remoteAddr)
                && Objects.equals(clientIp, that.clientIp);
    }

    @Override
    public int hashCode() {
        return Objects.hash(method, contentType, headers, remoteAddr, clientIp);
    }

    @Override
    public String toString() {
        // no header values: the view is printed into the debug panel and the server log
        return "RequestView{method=" + method + ", contentType=" + contentType + ", headers=" + headers.keySet()
                + ", remoteAddr=" + remoteAddr + "}";
    }
}
