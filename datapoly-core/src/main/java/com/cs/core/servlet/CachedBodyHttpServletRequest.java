// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Request wrapper that buffers the body once and replays it on every {@code getInputStream()} /
 * {@code getReader()} call. Signature algorithms read the body before the API servlet; without this
 * wrapper the servlet would see an exhausted stream. Only installed when the selected authenticator
 * declares {@link com.cs.common.auth.ClientAuthenticator#requiresRequestBody()}.
 *
 * <p>Reading the body here also drains it for the container's own form parsing, so a
 * {@code application/x-www-form-urlencoded} request would lose its body parameters. The
 * {@code getParameter*} methods therefore parse the cached bytes lazily and merge them with
 * whatever the wrapped request still reports (its query string).</p>
 *
 * <p>Limitation: the body is read here, before authentication, from the request's own stream, and that
 * drains it for the container too. A {@code multipart/form-data} request sent through {@code /api}
 * would lose its parts behind this wrapper: {@code getParts()} answers an empty collection and
 * {@code getParameterMap()} carries no field of that body — silently, without an error (as observed on
 * Tomcat 10.1). Only the raw bytes are replayed to {@code getInputStream()} / {@code getReader()}; the form
 * handling below covers {@code application/x-www-form-urlencoded} alone. The filter therefore never
 * installs the wrapper for a multipart request: that combination is refused with HTTP 400 before
 * authentication. No authenticator shipped in this repository declares {@code requiresRequestBody()}.</p>
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private static final int BUFFER_SIZE = 4096;
    private static final String FORM_CONTENT_TYPE = "application/x-www-form-urlencoded";

    private final byte[] body;

    /** Form parameters parsed from {@link #body}; null until the first parameter lookup. */
    private volatile Map<String, List<String>> formParameters;

    /** How many times the cached body has been parsed into {@link #formParameters}; guarded by {@code this}. */
    private int parseCount;

    public CachedBodyHttpServletRequest(HttpServletRequest request, int maxBodyBytes) throws IOException {
        super(request);
        this.body = readBody(request.getInputStream(), maxBodyBytes);
    }

    public byte[] body() {
        return body;
    }

    @Override
    public ServletInputStream getInputStream() {
        return new CachedServletInputStream(body);
    }

    @Override
    public BufferedReader getReader() {
        String encoding = getCharacterEncoding();
        Charset charset = null == encoding ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        if (!isFormContentType(getContentType())) {
            return super.getParameterMap();
        }
        // query string parameters first, then the cached body; same-name values are all kept
        Map<String, List<String>> merged = new LinkedHashMap<>();
        Map<String, String[]> wrapped = super.getParameterMap();
        if (null != wrapped) {
            wrapped.forEach((name, values) -> merged.put(name, new ArrayList<>(Arrays.asList(values))));
        }
        formParameters().forEach((name, values) ->
                merged.computeIfAbsent(name, key -> new ArrayList<>()).addAll(values));
        Map<String, String[]> result = new LinkedHashMap<>();
        merged.forEach((name, values) -> result.put(name, values.toArray(new String[0])));
        return result;
    }

    @Override
    public String[] getParameterValues(String name) {
        if (!isFormContentType(getContentType())) {
            return super.getParameterValues(name);
        }
        String[] values = getParameterMap().get(name);
        return null == values || 0 == values.length ? null : values;
    }

    @Override
    public String getParameter(String name) {
        if (!isFormContentType(getContentType())) {
            return super.getParameter(name);
        }
        String[] values = getParameterValues(name);
        return null == values || 0 == values.length ? null : values[0];
    }

    @Override
    public Enumeration<String> getParameterNames() {
        if (!isFormContentType(getContentType())) {
            return super.getParameterNames();
        }
        return Collections.enumeration(getParameterMap().keySet());
    }

    private static boolean isFormContentType(String contentType) {
        if (null == contentType) {
            return false;
        }
        int semicolon = contentType.indexOf(';');
        String type = semicolon < 0 ? contentType : contentType.substring(0, semicolon);
        return FORM_CONTENT_TYPE.equalsIgnoreCase(type.trim());
    }

    /** Parses the cached body once; guarded so concurrent lookups cannot race the assignment. */
    private Map<String, List<String>> formParameters() {
        Map<String, List<String>> parsed = formParameters;
        if (null == parsed) {
            synchronized (this) {
                parsed = formParameters;
                if (null == parsed) {
                    parsed = parseForm(body, getCharacterEncoding());
                    parseCount++;
                    formParameters = parsed;
                }
            }
        }
        return parsed;
    }

    /**
     * How often the form body was parsed: 1 once it has been parsed at all, more only if the guard above let
     * concurrent lookups race. Package-private; the tests use it to tell one parse from several.
     */
    synchronized int parseCount() {
        return parseCount;
    }

    /** {@code a=1&b=x%20y&c} → {a:[1], b:[x y], c:[""]}; a pair with a broken escape is skipped. */
    private static Map<String, List<String>> parseForm(byte[] body, String encoding) {
        Map<String, List<String>> parsed = new LinkedHashMap<>();
        if (null == body || 0 == body.length) {
            return parsed;
        }
        Charset charset = StandardCharsets.UTF_8;
        if (null != encoding) {
            try {
                charset = Charset.forName(encoding);
            } catch (RuntimeException ignored) {
                // an unknown charset name: the servlet default is UTF-8 anyway
            }
        }
        for (String pair : new String(body, charset).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int equals = pair.indexOf('=');
            try {
                String name = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), charset);
                String value = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), charset);
                parsed.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
            } catch (IllegalArgumentException ignored) {
                // not percent-encoded properly: the pair is skipped. That is not the container's behaviour —
                // Tomcat skips it too, but logs it and flags the whole parsing as failed
                // (jakarta.servlet.request.parameter_parse_failed) while still answering the other pairs; this
                // wrapper answers the other pairs and reports no such flag
            }
        }
        return parsed;
    }

    private static byte[] readBody(InputStream inputStream, int maxBodyBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_SIZE];
        int total = 0;
        int read;
        while ((read = inputStream.read(buffer)) != -1) {
            total += read;
            if (total > maxBodyBytes) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "Request body exceeds the authentication limit of " + maxBodyBytes + " bytes");
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static final class CachedServletInputStream extends ServletInputStream {

        private final ByteArrayInputStream delegate;

        private CachedServletInputStream(byte[] body) {
            this.delegate = new ByteArrayInputStream(body);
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
            throw new UnsupportedOperationException("ReadListener is not supported for a cached body");
        }
    }
}