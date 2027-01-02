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
 * the headers (name to its list of values, the names as the servlet spells them), the peer address, the
 * client address the gateway wrote, and the files a {@code multipart/form-data} body carried (F3, name to the
 * files under it). An immutable copy taken once per execution — the script never holds the servlet request
 * itself, so it can neither read the body stream twice nor touch the response. A debug run (the manager's
 * {@code POST /assignment/debug}) has no request: {@link #EMPTY}.
 */
public final class RequestView {

    /** The view of a run without a request: no method, no headers, no addresses, no files. */
    public static final RequestView EMPTY = new RequestView(null, null, Collections.emptyMap(), null, null,
            Collections.emptyMap());

    private final String method;
    private final String contentType;
    private final Map<String, List<String>> headers;
    private final String remoteAddr;
    /** The client address the gateway's {@code ClientAddressFilter} decided on, or null when the request did not come through it. */
    private final String clientIp;
    /** The files of a multipart body, part name to the files under it; empty for every other request and for a debug run. */
    private final Map<String, List<ScriptUploadedFile>> files;

    private RequestView(String method, String contentType, Map<String, List<String>> headers,
                        String remoteAddr, String clientIp, Map<String, List<ScriptUploadedFile>> files) {
        this.method = method;
        this.contentType = contentType;
        this.headers = headers;
        this.remoteAddr = remoteAddr;
        this.clientIp = clientIp;
        this.files = files;
    }

    /** Copies what the view shows of the request; the headers are a snapshot, later changes are not seen. No files. */
    public static RequestView of(HttpServletRequest request) {
        return of(request, Collections.emptyMap());
    }

    /**
     * Same, with the files of a multipart body as {@code MultipartRequestBody} read them (a copy; later changes to
     * the given map are not seen).
     */
    public static RequestView of(HttpServletRequest request, Map<String, List<ScriptUploadedFile>> files) {
        if (null == request) {
            return EMPTY;
        }
        Map<String, List<ScriptUploadedFile>> filesCopy = new LinkedHashMap<>();
        if (null != files) {
            files.forEach((name, listed) -> filesCopy.put(name,
                    Collections.unmodifiableList(new ArrayList<>(null == listed ? Collections.emptyList() : listed))));
        }
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            if (null == name) {
                continue;
            }
            headers.put(name, Collections.unmodifiableList(new ArrayList<>(Collections.list(request.getHeaders(name)))));
        }
        return new RequestView(request.getMethod(), request.getContentType(), Collections.unmodifiableMap(headers),
                request.getRemoteAddr(), request.getHeader(Constants.REQUEST_HEADER_CLIENT_IP),
                Collections.unmodifiableMap(filesCopy));
    }

    /** A view built from parts, for the debug path and the tests; no files. */
    public static RequestView of(String method, String contentType, Map<String, List<String>> headers,
                                String remoteAddr, String clientIp) {
        return of(method, contentType, headers, remoteAddr, clientIp, Collections.emptyMap());
    }

    /** A view built from parts, files included, for the tests. */
    public static RequestView of(String method, String contentType, Map<String, List<String>> headers,
                                String remoteAddr, String clientIp, Map<String, List<ScriptUploadedFile>> files) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        if (null != headers) {
            headers.forEach((name, values) -> copy.put(name,
                    Collections.unmodifiableList(new ArrayList<>(null == values ? Collections.emptyList() : values))));
        }
        Map<String, List<ScriptUploadedFile>> filesCopy = new LinkedHashMap<>();
        if (null != files) {
            files.forEach((name, listed) -> filesCopy.put(name,
                    Collections.unmodifiableList(new ArrayList<>(null == listed ? Collections.emptyList() : listed))));
        }
        return new RequestView(method, contentType, Collections.unmodifiableMap(copy), remoteAddr, clientIp,
                Collections.unmodifiableMap(filesCopy));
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

    /** The names of the parts a file came under, in the order they came; empty for a request without files. */
    public List<String> getFileNames() {
        return new ArrayList<>(files.keySet());
    }

    /** The files submitted under the part name, in order; empty when the request carried none under it. */
    public List<ScriptUploadedFile> getFiles(String name) {
        List<ScriptUploadedFile> listed = files.get(name);
        return null == listed ? Collections.emptyList() : listed;
    }

    /** The first file submitted under the part name, null when the request carried none under it. */
    public ScriptUploadedFile getFile(String name) {
        List<ScriptUploadedFile> listed = getFiles(name);
        return listed.isEmpty() ? null : listed.get(0);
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
                && Objects.equals(clientIp, that.clientIp) && Objects.equals(files, that.files);
    }

    @Override
    public int hashCode() {
        return Objects.hash(method, contentType, headers, remoteAddr, clientIp, files);
    }

    @Override
    public String toString() {
        // no header values: the view is printed into the debug panel and the server log
        return "RequestView{method=" + method + ", contentType=" + contentType + ", headers=" + headers.keySet()
                + ", remoteAddr=" + remoteAddr + ", files=" + files.keySet() + "}";
    }
}
