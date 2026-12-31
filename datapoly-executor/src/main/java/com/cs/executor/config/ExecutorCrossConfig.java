// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.config;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.*;

import java.util.Arrays;

@Configuration
public class ExecutorCrossConfig implements WebMvcConfigurer {

    private static final String ALL = "*";

    /**
     * CORS allowed origins (S5/H7): comma-separated whitelist, empty by default — CORS is off until
     * origins are configured explicitly, the same rule as the manager's chain and the gateway's globalcors
     * (an empty pattern list makes Spring's CORS processor answer a cross-origin request with 403).
     * allowCredentials is only set when an explicit whitelist is configured,
     * avoiding the wildcard-origin-plus-credentials combination — the wildcard check must
     * catch mixed lists such as "*,https://good.example" too, where * would otherwise be
     * handed to allowedOriginPatterns as a credentials-reflecting pattern.
     */
    @Value("${datapoly.cors.allowed-origins:}")
    private String allowedOrigins;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(StringUtils::isNotBlank)
                .toArray(String[]::new);
        boolean wildcard = Arrays.asList(origins).contains(ALL);
        registry.addMapping("/**")
                .allowedOriginPatterns(origins)
                .allowedMethods("GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS")
                .allowCredentials(!wildcard && 0 != origins.length)
                .maxAge(3600)
                .allowedHeaders("*");
    }

}
