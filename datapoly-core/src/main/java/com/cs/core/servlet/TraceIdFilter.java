// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.consts.Constants;
import com.cs.common.util.TraceIdUtils;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;

import java.io.IOException;
import java.util.EnumSet;

/**
 * Binds the request's trace id to the logging MDC on the servlet services (manager, executor), so
 * every line logged while the request is handled carries {@code [%X{traceId}]} — the same id the
 * gateway printed for the request and stamped on it as {@code X-DATAPOLY-Trace-Id}. One request,
 * one id: across gateway_server.log, executor_server.log and manager_server.log.
 *
 * <p>The id is taken from the header when well formed; a direct caller (no gateway) that sent none
 * gets a fresh one, and a malformed value is replaced rather than logged ({@link TraceIdUtils} is
 * the judge). It is written back on the response, so a direct caller sees it too. Correlation
 * only: nothing decides anything on it.
 *
 * <p>Not a {@code @Component}: the manager does not scan this package, and both services register
 * the filter through {@link #registration()}, so its position (before everything — the manager's
 * Spring Security chain included) and its dispatch types are defined once.
 */
public class TraceIdFilter implements Filter {

    @Override
    public void doFilter(ServletRequest req, ServletResponse resp, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) resp;
        String traceId = TraceIdUtils.resolve(request.getHeader(Constants.REQUEST_HEADER_TRACE_ID));
        response.setHeader(Constants.REQUEST_HEADER_TRACE_ID, traceId);
        MDC.put(Constants.TRACE_ID_MDC_KEY, traceId);
        try {
            chain.doFilter(req, resp);
        } finally {
            // the container thread serves the next request: this request's id must not leak into it
            MDC.remove(Constants.TRACE_ID_MDC_KEY);
        }
    }

    /**
     * The one registration: on {@code /*}, first in the chain (Spring Security's chain sits at
     * -100, so the 401/403 it writes are logged under the id too), and on the ASYNC and ERROR
     * dispatches as well — those run on other threads, or after the original request's thread has
     * already returned, so the id is bound again from the header.
     */
    public static FilterRegistrationBean<TraceIdFilter> registration() {
        FilterRegistrationBean<TraceIdFilter> registration = new FilterRegistrationBean<>(new TraceIdFilter());
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setDispatcherTypes(EnumSet.of(
                DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR));
        return registration;
    }
}
