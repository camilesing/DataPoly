// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import cn.hutool.extra.spring.SpringUtil;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.env.Environment;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The request as a script sees it: the request parameters ({@link #setParam}/{@link #getParam}/{@link #hasParam},
 * the map the SQL bindings read) and, through {@link RequestView}, the method, the content type, the headers
 * and the client address of the request the executor is serving. A debug run in the manager has no request:
 * its view is {@link RequestView#EMPTY} and {@code hasRequest} is false, so every request read answers as a
 * request that carried nothing — except {@link #getBody}, which answers the parameter table there.
 */
@Slf4j
@Module(ReqVarModule.VAR_NAME)
public class ReqVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "req";

    /** Configuration key of the header denylist; {@link #FIXED_BLOCKED_HEADERS} applies when it is not set. */
    public static final String BLOCKED_HEADERS_KEY = "datapoly.script.req.blocked-headers";

    /**
     * The headers a script never sees, whatever the configuration says: the bearer token (the management
     * session's, and the application token the executor's {@code AuthenticationFilter} takes from it), the cookie
     * jar, and every DataPoly-internal header (trace id, client address, gateway token) by its prefix.
     * Credentials stay between the gateway and the filters — AGENTS.md section 1.
     */
    public static final List<String> FIXED_BLOCKED_HEADERS = Collections.unmodifiableList(Arrays.asList(
            "Authorization", "Cookie", "X-DATAPOLY-" + "*"));

    /** A pattern is a header name, or a prefix ending in {@code *}; matched case-insensitively. */
    private static volatile List<String> blockedHeaders = FIXED_BLOCKED_HEADERS;
    /** The configured denylist is read once, on the first header read of the JVM. */
    private static final AtomicBoolean BLOCKED_LOADED = new AtomicBoolean(false);

    private final Map<String, Object> params;
    private final RequestView view;
    private final boolean hasRequest;
    /** The body as the executor's extractor parsed it; null when there was none or nobody parsed it. */
    private final Object rawBody;
    /** One WARN per execution for the first blocked header the script asked for, not one per call. */
    private boolean blockedWarned;

    /** The module of a debug run: the parameters only, and {@code getBody()} answers them. */
    public ReqVarModule(Map<String, Object> params) {
        this(params, RequestView.EMPTY, false, params);
    }

    /**
     * @param params     the request parameters, the map the SQL bindings read
     * @param view       what the request carried
     * @param hasRequest whether a request is being served (false for a debug run)
     * @param rawBody    the body as the extractor parsed it; for a debug run the parameter table
     */
    public ReqVarModule(Map<String, Object> params, RequestView view, boolean hasRequest, Object rawBody) {
        this.params = params;
        this.view = null == view ? RequestView.EMPTY : view;
        this.hasRequest = hasRequest;
        this.rawBody = rawBody;
    }

    /** The headers a script must not read: the fixed ones plus the configured list, prefixes kept as written. */
    static List<String> blockedHeaders() {
        if (BLOCKED_LOADED.compareAndSet(false, true)) {
            try {
                Environment environment = SpringUtil.getBean(Environment.class);
                String configured = null == environment ? null : environment.getProperty(BLOCKED_HEADERS_KEY);
                if (StringUtils.isNotBlank(configured)) {
                    List<String> merged = new ArrayList<>(FIXED_BLOCKED_HEADERS);
                    for (String name : configured.split(",")) {
                        if (StringUtils.isNotBlank(name)) {
                            merged.add(name.trim());
                        }
                    }
                    blockedHeaders = Collections.unmodifiableList(merged);
                }
            } catch (Exception e) {
                // no container (a unit test): the fixed list stands
            }
        }
        return blockedHeaders;
    }

    /** For the tests: forgets the configured list so the next read asks the Environment again. */
    static void reloadBlockedHeaders() {
        BLOCKED_LOADED.set(false);
        blockedHeaders = FIXED_BLOCKED_HEADERS;
    }

    /** Whether the denylist covers the header name: an exact name, or a prefix pattern ending in {@code *}. */
    static boolean isBlocked(String name) {
        String lower = null == name ? "" : name.toLowerCase(Locale.ROOT);
        for (String pattern : blockedHeaders()) {
            String p = pattern.toLowerCase(Locale.ROOT);
            if (p.endsWith("*") ? lower.startsWith(p.substring(0, p.length() - 1)) : p.equals(lower)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    @Comment("comment.req.setParam")
    public void setParam(@Comment("comment.param.paramName") String name, @Comment("comment.param.paramValue") Object value) {
        this.params.put(name, value);
    }

    /** A request parameter by name, null when the request did not carry it; the map is the one the SQL bindings read. */
    @Comment("comment.req.getParam")
    public Object getParam(@Comment("comment.param.paramName") String name) {
        return this.params.get(name);
    }

    /** Whether the request carried the parameter at all — a parameter sent with a null value counts as carried. */
    @Comment("comment.req.hasParam")
    public boolean hasParam(@Comment("comment.param.paramName") String name) {
        return this.params.containsKey(name);
    }

    /**
     * The first value of a request header, null when the request did not carry it — and null, with one WARN line
     * per execution, for a header on the denylist ({@code Authorization}, {@code Cookie}, the DataPoly-internal
     * {@code X-DATAPOLY-} prefix, and whatever {@code datapoly.script.req.blocked-headers} adds). A debug run has
     * no request: every name answers null.
     */
    @Comment("comment.req.getHeader")
    public String getHeader(@Comment("comment.param.headerName") String name) {
        List<String> values = headerValues(name);
        return values.isEmpty() ? null : values.get(0);
    }

    /** Every value of a request header in the order they came; empty for a header the request did not carry or a script must not read. */
    @Comment("comment.req.getHeaderValues")
    public List<String> getHeaderValues(@Comment("comment.param.headerName") String name) {
        List<String> values = headerValues(name);
        return values.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(values);
    }

    private List<String> headerValues(String name) {
        if (null == name || !hasRequest) {
            return Collections.emptyList();
        }
        if (isBlocked(name)) {
            if (!blockedWarned) {
                blockedWarned = true;
                log.warn("Script asked for a blocked header [{}]: answered null ({})", name, BLOCKED_HEADERS_KEY);
            }
            return Collections.emptyList();
        }
        return view.getHeaderValues(name);
    }

    /** Whether the request carried the header; false for a blocked one, so the denylist cannot be probed either. */
    @Comment("comment.req.hasHeader")
    public boolean hasHeader(@Comment("comment.param.headerName") String name) {
        return !headerValues(name).isEmpty();
    }

    /** The names of the headers a script may read, in the order they came; the denylisted ones are left out. */
    @Comment("comment.req.getHeaderNames")
    public List<String> getHeaderNames() {
        if (!hasRequest) {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<>();
        for (String name : view.getHeaderNames()) {
            if (!isBlocked(name)) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The raw body as the executor's extractor parsed it — the Map or List the JSON or form extractor answered,
     * before the declared parameters picked their values out of it; null when the request had no parsable body
     * (a GET, or a content type no extractor takes). A debug run has no request: the parameter table instead.
     */
    @Comment("comment.req.getBody")
    public Object getBody() {
        return rawBody;
    }

    /**
     * The first file a {@code multipart/form-data} request submitted under the part name (F3): read into memory
     * whole, with its name, content type, size, bytes and text — no stream, no file system. Null when the request
     * was not multipart or carried no file under the name; null for a debug run.
     */
    @Comment("comment.req.getFile")
    public ScriptUploadedFile getFile(@Comment("comment.param.paramName") String name) {
        return hasRequest ? view.getFile(name) : null;
    }

    /** Every file the request submitted under the part name, in order; empty when there was none or on a debug run. */
    @Comment("comment.req.getFiles")
    public List<ScriptUploadedFile> getFiles(@Comment("comment.param.paramName") String name) {
        return hasRequest ? view.getFiles(name) : Collections.emptyList();
    }

    /**
     * The HTTP method of the request in upper case (GET, POST, ...); null for a debug run. Spelled
     * {@code getHttpMethod} because {@code getMethod} is a reflection entry point the sandbox refuses by name,
     * whatever the receiver — a script module cannot carry it.
     */
    @Comment("comment.req.getHttpMethod")
    public String getHttpMethod() {
        return hasRequest ? view.getMethod() : null;
    }

    /** The Content-Type header as the request carried it, null when it did not; null for a debug run. */
    @Comment("comment.req.getContentType")
    public String getContentType() {
        return hasRequest ? view.getContentType() : null;
    }

    /**
     * The client address for display and audit: the address the gateway's {@code ClientAddressFilter} wrote into
     * {@code X-DATAPOLY-Client-IP} when the request came through the gateway, otherwise the peer address the
     * executor saw. NOT an access-control input (AGENTS.md section 1): the header is the gateway's decision for
     * its rate-limit key, and a request that reaches the executor directly can carry anything. Null for a debug run.
     */
    @Comment("comment.req.getClientIp")
    public String getClientIp() {
        if (!hasRequest) {
            return null;
        }
        return StringUtils.isNotBlank(view.getClientIpHeader()) ? view.getClientIpHeader() : view.getRemoteAddr();
    }

    /** The peer address the executor answered; behind the gateway that is the gateway itself. Null for a debug run. */
    @Comment("comment.req.getRemoteAddr")
    public String getRemoteAddr() {
        return hasRequest ? view.getRemoteAddr() : null;
    }
}
