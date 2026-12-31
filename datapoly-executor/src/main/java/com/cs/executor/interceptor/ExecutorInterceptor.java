// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.interceptor;

import com.cs.common.consts.Constants;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.util.ResponseWriteUtils;
import com.cs.persistence.dao.SystemParamDao;
import com.cs.persistence.entity.SystemParamEntity;
import org.springframework.web.servlet.HandlerInterceptor;

import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

public class ExecutorInterceptor implements HandlerInterceptor {

    /**
     * The apidoc switch is read from the database; caching it briefly keeps a closed switch
     * from costing one unauthenticated query per blocked probe.
     */
    private static final long API_DOC_OPEN_CACHE_TTL_MS = 5_000L;

    /**
     * A path parameter — {@code ;name=value} and everything up to the next slash. The container drops these
     * before it maps a request, so they are not part of the path a handler is chosen by.
     */
    private static final Pattern PATH_PARAMETERS = Pattern.compile(";[^/]*");
    private final SystemParamDao systemParamDao;

    private volatile boolean cachedApiDocOpen;
    private volatile long cachedApiDocOpenAt;

    public ExecutorInterceptor(SystemParamDao systemParamDao) {
        this.systemParamDao = systemParamDao;
    }

    /**
     * apidoc switch check (fail-closed after the exposure lockdown): reject when the system
     * parameter is missing, has an invalid type, or fails to load; allow only when the
     * value is explicitly true.
     */
    private boolean isApiDocOpen() {
        long now = System.currentTimeMillis();
        long cachedAt = this.cachedApiDocOpenAt;
        if (now - cachedAt < API_DOC_OPEN_CACHE_TTL_MS) {
            return cachedApiDocOpen;
        }
        boolean open = loadApiDocOpen();
        cachedApiDocOpen = open;
        cachedApiDocOpenAt = now;
        return open;
    }

    private boolean loadApiDocOpen() {
        try {
            SystemParamEntity entity = systemParamDao.getByParamKey(Constants.SYS_PARAM_KEY_API_DOC_OPEN);
            if (null == entity || null == entity.getParamType() || null == entity.getParamValue()) {
                return false;
            }
            Class<Boolean> clazz = entity.getParamType().getClazz();
            return clazz.cast(entity.getParamType().getConverter().apply(entity.getParamValue()));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String path = pathWithinApplication(request);
        if (path.startsWith(Constants.API_DOC_PATH_PREFIX) && !isApiDocOpen()) {
            ResponseWriteUtils.writeError(response, HttpServletResponse.SC_FORBIDDEN,
                    ResponseErrorCode.ERROR_ACCESS_FORBIDDEN, "apidoc disabled");
            return false;
        }
        return true;
    }

    /**
     * The request path without the context path, decoded and without path parameters.
     *
     * <p>{@code getRequestURI()} is the undecoded request line and starts with the context path, so under a
     * non-root deployment the prefix check compared "/ctx/apidoc/..." with "/apidoc" and never matched: a
     * closed switch still served the docs.</p>
     *
     * <p>The URI and {@code getContextPath()} are both decoded and both stripped of path parameters before
     * the context path is cut off, in that order:</p>
     * <ul>
     *   <li>Decoding first. Tomcat answers {@code getContextPath()} with the request's own spelling —
     *   {@code /%63tx} for a percent-encoded context path, {@code /ctx;x=1} when it carries path parameters —
     *   and serves the request from that application all the same. Cutting that raw spelling off a decoded
     *   path missed both, which is how {@code /%63tx/apidoc/...} passed the check.</li>
     *   <li>Stripping second, on the decoded text. The container maps {@code /ctx;x=1/apidoc/...} as the
     *   {@code /ctx} application and the path {@code /apidoc/...}, so neither the cut nor the prefix match may
     *   see a parameter. Tomcat strips before it decodes, so {@code %3B} is an ordinary character to it;
     *   treating the decoded {@code ;} as a parameter start too only widens what the lockdown prefix
     *   matches and can never narrow it.</li>
     * </ul>
     */
    private static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String decoded = decodePath(uri);
        // an undecodable URI is kept raw (decodePath hands back the same instance): raw is then cut from raw
        boolean undecodable = decoded == uri;
        String path = stripPathParameters(decoded);
        String contextPath = request.getContextPath();
        if (null != contextPath && !contextPath.isEmpty()) {
            contextPath = stripPathParameters(undecodable ? contextPath : decodePath(contextPath));
            if (path.startsWith(contextPath)
                    && (path.length() == contextPath.length() || path.charAt(contextPath.length()) == '/')) {
                path = path.substring(contextPath.length());
            }
        }
        return path;
    }

    /**
     * {@code getRequestURI()} is the undecoded form, so percent-encoded spellings of the
     * lockdown prefix (e.g. {@code /%61pidoc}) must be decoded before the check. A malformed
     * sequence cannot decode into the prefix, so the raw form is kept (fail-closed) — as the very
     * same instance, which lets a caller tell the two outcomes apart.
     */
    private static String decodePath(String uri) {
        try {
            // '+' is a literal character in a path, not an encoded space
            return URLDecoder.decode(uri.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return uri;
        }
    }

    private static String stripPathParameters(String path) {
        return PATH_PARAMETERS.matcher(path).replaceAll("");
    }
}
