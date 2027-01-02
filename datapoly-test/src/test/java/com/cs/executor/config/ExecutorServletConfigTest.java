// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.config;

import com.cs.core.exec.ApiExecuteService;
import com.cs.core.servlet.AuthenticationFilter;
import com.cs.executor.filter.GatewaySourceFilter;
import com.cs.executor.model.HttpApiServlet;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;

import com.cs.testing.ReflectionTestSupport;

import static org.junit.Assert.*;
import static com.cs.testing.ReflectionTestSupport.setField;

/**
 * Executor servlet/filter registration wiring: URL patterns, filter order
 * (gateway source check first, auth second) and the API servlet mapping with
 * the printSqlLog flag handed through.
 */
public class ExecutorServletConfigTest {

    private ExecutorServletConfig config;

    @Before
    public void setUp() throws Exception {
        config = new ExecutorServletConfig();
        setField(config, "printSqlLog", true);
        setField(config, "authenticationFilter", new AuthenticationFilter());
        setField(config, "gatewaySourceFilter", new GatewaySourceFilter());
    }

    @Test
    public void gatewaySourceFilterRegistrationCoversAllUrlsFirst() {
        FilterRegistrationBean<GatewaySourceFilter> bean = config.gatewaySourceFilterRegistrationBean();
        assertNotNull(bean.getFilter());
        assertTrue(bean.getFilter() instanceof GatewaySourceFilter);
        assertTrue(bean.getUrlPatterns().contains("/*"));
        assertEquals(1, bean.getOrder());
    }

    @Test
    public void authFilterRegistrationCoversApiPathSecond() {
        FilterRegistrationBean<AuthenticationFilter> bean = config.authFilterRegistrationBean();
        assertNotNull(bean.getFilter());
        assertTrue(bean.getFilter() instanceof AuthenticationFilter);
        assertTrue("pattern must be scoped to the API prefix, was: " + bean.getUrlPatterns(),
                bean.getUrlPatterns().contains("/api/*"));
        assertEquals(2, bean.getOrder());
    }

    @Test
    public void apiServletRegistrationMapsApiPrefixAndCarriesPrintSqlLog() throws Exception {
        ServletRegistrationBean<HttpApiServlet> bean = config.apiServletRegistrationBean(new ApiExecuteService());
        assertNotNull(bean.getServlet());
        assertTrue(bean.getServlet() instanceof HttpApiServlet);
        assertTrue(bean.getUrlMappings().contains("/api/*"));

        // the private flag on the servlet must match the injected config value
        assertEquals(Boolean.TRUE, ReflectionTestSupport.fieldValue(bean.getServlet(), "printSqlLog"));
    }

    /** F3: the API servlet parses multipart itself, so it carries Spring's multipart configuration with Spring's limits. */
    @Test
    public void apiServletCarriesTheMultipartConfigurationWithSpringsLimits() {
        org.springframework.boot.autoconfigure.web.servlet.MultipartProperties multipart =
                new org.springframework.boot.autoconfigure.web.servlet.MultipartProperties();
        multipart.setMaxFileSize(org.springframework.util.unit.DataSize.ofMegabytes(3));
        multipart.setMaxRequestSize(org.springframework.util.unit.DataSize.ofMegabytes(7));
        setField(config, "multipartProperties", multipart);

        jakarta.servlet.MultipartConfigElement element =
                config.apiServletRegistrationBean(new ApiExecuteService()).getMultipartConfig();
        assertNotNull("no DispatcherServlet on /api/**: the servlet has to carry the multipart configuration", element);
        assertEquals(3L * 1024 * 1024, element.getMaxFileSize());
        assertEquals(7L * 1024 * 1024, element.getMaxRequestSize());

        // multipart support switched off in Spring: no configuration, and a multipart request is refused by the reader
        assertNull(new ExecutorServletConfig().apiServletRegistrationBean(new ApiExecuteService()).getMultipartConfig());
    }
    @Test
    public void printSqlLogDisabledIsAlsoForwarded() throws Exception {
        ExecutorServletConfig quiet = new ExecutorServletConfig();
        setField(quiet, "printSqlLog", false);
        setField(quiet, "authenticationFilter", new AuthenticationFilter());
        setField(quiet, "gatewaySourceFilter", new GatewaySourceFilter());

        ServletRegistrationBean<HttpApiServlet> bean = quiet.apiServletRegistrationBean(new ApiExecuteService());
        assertEquals(Boolean.FALSE, ReflectionTestSupport.fieldValue(bean.getServlet(), "printSqlLog"));
    }

}
