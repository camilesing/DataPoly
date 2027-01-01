// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a script decided about the response through the {@code resp} module. One instance per execution
 * (the executor's {@code ScriptExecutorService} news it with the module, like the http module's builder state);
 * the executor reads it after the engine answered and writes the response accordingly. Immutable once the
 * script is through: {@link RespVarModule} records, this class answers.
 *
 * <ul>
 *   <li>{@code exit(code, message[, data])}: the answer becomes a {@code ResultEntity} with the script's business
 *       code — no exception, no ERROR stack, no failure alarm (the HTTP status stays 200);</li>
 *   <li>{@code text(body, contentType)} / {@code redirect(url[, status])}: the raw body or the Location replace
 *       the serialized {@code ResultEntity}; such a response never enters the API's response cache, whose values
 *       are {@code ResultEntity}s;</li>
 *   <li>{@code header(name, value)} / {@code status(code)}: applied on top of whatever the answer is.</li>
 * </ul>
 */
public final class ScriptResponseOverride {

    /** Request attribute the executor publishes the override under, for the access record: a non-200 status the script set itself is not a failure. */
    public static final String REQUEST_ATTRIBUTE = ScriptResponseOverride.class.getName() + ".override";

    public enum Kind { NONE, EXIT, TEXT, REDIRECT }

    /** Headers the container owns: a script cannot set them, whatever it asks for. */
    public static final java.util.Set<String> REFUSED_HEADERS = Collections.unmodifiableSet(new java.util.HashSet<>(
            java.util.Arrays.asList("Content-Length", "Transfer-Encoding", "Host", "Connection")));

    private Kind kind = Kind.NONE;
    private Integer exitCode;
    private String exitMessage;
    private Object exitData;
    private String textBody;
    private String contentType;
    private String redirectLocation;
    private int redirectStatus = 302;
    private Integer status;
    private final Map<String, String> headers = new LinkedHashMap<>();

    /** An {@code exit} the script asked for: the answer is this entity, not the engine's. */
    public void exit(int code, String message, Object data) {
        this.kind = Kind.EXIT;
        this.exitCode = code;
        this.exitMessage = message;
        this.exitData = data;
    }

    /** A raw body in place of the serialized result. */
    public void text(String body, String contentType) {
        this.kind = Kind.TEXT;
        this.textBody = body;
        this.contentType = contentType;
    }

    /** A redirect in place of the serialized result; 302 unless the script named another 3xx. */
    public void redirect(String location, Integer status) {
        this.kind = Kind.REDIRECT;
        this.redirectLocation = location;
        this.redirectStatus = null == status ? 302 : status;
    }

    /** The HTTP status code of the answer; only the last call counts. */
    public void status(int status) {
        this.status = status;
    }

    /**
     * A response header; a refused one (container-owned, {@link #REFUSED_HEADERS}) is dropped with the
     * caller's WARN. Returns false when refused.
     */
    public boolean header(String name, String value) {
        if (null == name || REFUSED_HEADERS.contains(name)) {
            return false;
        }
        headers.put(name, value);
        return true;
    }

    public Kind getKind() {
        return kind;
    }

    public boolean isExit() {
        return Kind.EXIT == kind;
    }

    public boolean isRaw() {
        return Kind.TEXT == kind || Kind.REDIRECT == kind;
    }

    public Integer getExitCode() {
        return exitCode;
    }

    public String getExitMessage() {
        return exitMessage;
    }

    public Object getExitData() {
        return exitData;
    }

    public String getTextBody() {
        return textBody;
    }

    /** The content type of a text answer; null unless {@link #text} set one. */
    public String getContentType() {
        return contentType;
    }

    public String getRedirectLocation() {
        return redirectLocation;
    }

    public int getRedirectStatus() {
        return redirectStatus;
    }

    /** The status the script set, null when it did not. */
    public Integer getStatus() {
        return status;
    }

    /** The status the response carries: the script's, the redirect's, or 200. */
    public int effectiveStatus() {
        if (null != status) {
            return status;
        }
        return Kind.REDIRECT == kind ? redirectStatus : 200;
    }

    public Map<String, String> getHeaders() {
        return Collections.unmodifiableMap(headers);
    }

    /** A summary for the debug response: no body beyond the first 4 KB, the headers as set. */
    public Map<String, Object> summary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("kind", kind.name().toLowerCase());
        summary.put("status", effectiveStatus());
        summary.put("headers", headers);
        if (Kind.EXIT == kind) {
            summary.put("code", exitCode);
            summary.put("message", exitMessage);
        } else if (Kind.TEXT == kind) {
            summary.put("contentType", contentType);
            summary.put("body", null == textBody ? null
                    : textBody.substring(0, Math.min(textBody.length(), 4096)));
            summary.put("truncated", null != textBody && textBody.length() > 4096);
        } else if (Kind.REDIRECT == kind) {
            summary.put("location", redirectLocation);
        }
        return summary;
    }
}
