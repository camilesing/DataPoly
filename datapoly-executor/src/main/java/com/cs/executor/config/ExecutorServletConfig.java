// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.config;

import com.cs.common.consts.Constants;
import com.cs.core.exec.ApiExecuteService;
import com.cs.core.servlet.AuthenticationFilter;
import com.cs.core.servlet.TraceIdFilter;
import com.cs.executor.filter.GatewaySourceFilter;
import com.cs.executor.model.HttpApiServlet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.web.servlet.*;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServlet;

@Slf4j
@EnableScheduling
@Configuration
public class ExecutorServletConfig {

    private static final String URL_PATH_PATTERN = String.format("/%s/*", Constants.API_PATH_PREFIX);

    @Value("${datapoly.executor.print-sql-log}")
    private boolean printSqlLog;

    @Resource
    private AuthenticationFilter authenticationFilter;

    @Resource
    private GatewaySourceFilter gatewaySourceFilter;

    /**
     * Spring's multipart settings ({@code spring.servlet.multipart.*}); absent when multipart support is switched
     * off, and then the API servlet carries no multipart configuration either — a multipart request is refused.
     */
    @Autowired(required = false)
    private MultipartProperties multipartProperties;

    /**
     * Trace id → MDC: first in the chain, before the source check, so that even a rejected direct
     * access is logged under the id the gateway stamped on the request. Order, URL pattern and
     * dispatcher types come from the filter itself — the manager registers the very same bean.
     *
     * @return FilterRegistrationBean
     */
    @Bean
    public FilterRegistrationBean traceIdFilterRegistrationBean() {
        FilterRegistrationBean registrationBean = TraceIdFilter.registration();
        log.info("Register traceIdFilter for /* UrlPatterns, and order is {}", registrationBean.getOrder());
        return registrationBean;
    }

    /**
     * Gateway source check: rejects direct access that bypasses the gateway (S2)
     *
     * @return FilterRegistrationBean
     */
    @Bean
    public FilterRegistrationBean gatewaySourceFilterRegistrationBean() {
        FilterRegistrationBean registrationBean = new FilterRegistrationBean();
        registrationBean.setFilter(gatewaySourceFilter);
        registrationBean.addUrlPatterns("/*");
        registrationBean.setOrder(1);
        log.info("Register gatewaySourceFilter for /* UrlPatterns, and order is {}", 1);
        return registrationBean;
    }

    /**
     * API authentication
     *
     * @return FilterRegistrationBean
     */
    @Bean
    public FilterRegistrationBean authFilterRegistrationBean() {
        FilterRegistrationBean registrationBean = new FilterRegistrationBean();
        registrationBean.setFilter(authenticationFilter);
        registrationBean.addUrlPatterns(URL_PATH_PATTERN);
        registrationBean.setOrder(2);
        log.info("Register authFilter for {} UrlPatterns, and order is {}", URL_PATH_PATTERN, 2);
        return registrationBean;
    }

    /**
     * API request handling
     *
     * @return ServletRegistrationBean
     */
    @Bean
    public ServletRegistrationBean apiServletRegistrationBean(ApiExecuteService apiExecuteService) {
        HttpServlet httpServlet = new HttpApiServlet(apiExecuteService, printSqlLog);
        ServletRegistrationBean registration = new ServletRegistrationBean(httpServlet, URL_PATH_PATTERN);
        // file uploads (F3): the API servlet parses multipart/form-data itself — no DispatcherServlet on this
        // path — so it carries the multipart configuration, with Spring's limits (spring.servlet.multipart
        // .max-file-size / max-request-size); a request beyond them is refused by the container and answered 400
        if (null != multipartProperties) {
            registration.setMultipartConfig(multipartProperties.createMultipartConfig());
            log.info("API servlet accepts multipart uploads up to {} per file and {} per request",
                    multipartProperties.getMaxFileSize(), multipartProperties.getMaxRequestSize());
        }
        return registration;
    }
}
