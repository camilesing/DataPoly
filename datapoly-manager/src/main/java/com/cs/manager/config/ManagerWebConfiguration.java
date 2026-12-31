// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import com.cs.core.servlet.TraceIdFilter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.*;

@Slf4j
@Configuration
public class ManagerWebConfiguration implements WebMvcConfigurer {

    /**
     * Trace id → MDC: first in the chain — before the Spring Security chain, so the 401/403 it
     * writes are logged under the id too. Order, URL pattern and dispatcher types come from the
     * filter itself — the executor registers the very same bean.
     */
    @Bean
    public FilterRegistrationBean traceIdFilterRegistrationBean() {
        FilterRegistrationBean registrationBean = TraceIdFilter.registration();
        log.info("Register traceIdFilter for /* UrlPatterns, and order is {}", registrationBean.getOrder());
        return registrationBean;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 内置 UI 由 build-ui.sh 同步进 resources/static/（classpath:/static/）。
        // location 必须为目录风格（以 / 结尾），文件式 location 会被 Spring 校验拒绝
        registry.addResourceHandler("/index.html").addResourceLocations("classpath:/static/");
        registry.addResourceHandler("/favicon.svg").addResourceLocations("classpath:/static/");
        // Serve static assets from classpath (resources/static/)
        registry.addResourceHandler("/static/**").addResourceLocations("classpath:/static/");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName("forward:index.html");
    }
}
