// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.deploy;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.io.IOException;
import org.slf4j.LoggerFactory;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * What moving the actuator to a dedicated management port means on this very Spring Boot / Spring
 * Security version — the facts the deployment documents and the container health checks rely on.
 * A minimal servlet application reproduces the mechanics of the three services: a filter registered
 * in the main context on {@code /*} (the executor's GatewaySourceFilter / AuthenticationFilter) and a
 * security chain that lets {@code /actuator/**} through unauthenticated (the manager's chain).
 *
 * <p>Assertions: on the management port the endpoints answer without authentication and without the
 * main-context filter; only health, info and metrics exist there; on the service port the actuator
 * is gone while the main-context filter and the security chain are still in force.
 */
public class ManagementPortIsolationTest {

    private static final AtomicInteger SOURCE_FILTER_HITS = new AtomicInteger();
    private static ConfigurableApplicationContext application;
    private static int servicePort;
    private static int managementPort;
    /** The root logger's level before the context reconfigured logging; put back when the class is done. */
    private static Level rootLevelBefore;

    @BeforeClass
    public static void start() throws Exception {
        int[] free = freePorts(2);
        servicePort = free[0];
        managementPort = free[1];
        rootLevelBefore = rootLogger().getLevel();

        application = new SpringApplicationBuilder(App.class)
                .web(WebApplicationType.SERVLET)
                .bannerMode(org.springframework.boot.Banner.Mode.OFF)
                .properties(
                        // nothing of the shipped configuration: this is a bare application
                        "spring.config.location=optional:classpath:/__no_configuration_here__/",
                        // no metadata store, no cache, no discovery: the port mechanics need none of them
                        "spring.autoconfigure.exclude="
                                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.hazelcast.HazelcastAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration",
                        "eureka.client.enabled=false",
                        "spring.cloud.discovery.enabled=false",
                        "spring.cloud.service-registry.auto-registration.enabled=false",
                        "spring.cloud.sentinel.enabled=false",
                        "spring.cloud.gateway.enabled=false",
                        "logging.level.root=WARN",
                        // the settings under test
                        "server.port=" + servicePort,
                        "management.server.port=" + managementPort,
                        "management.endpoints.web.exposure.include=health,info,metrics")
                .run();

        assertEquals(servicePort,
                ((ServletWebServerApplicationContext) application).getWebServer().getPort());
    }

    @AfterClass
    public static void stop() {
        if (application != null) {
            application.close();
        }
        // Spring Boot reconfigured the JVM-wide Logback context (logging.level.root=WARN above) and
        // closing the context does not undo that: without this every later test class in the JVM
        // inherited a root level of WARN, whatever its own lines were
        rootLogger().setLevel(rootLevelBefore);
    }

    private static Logger rootLogger() {
        return (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    }

    @Test
    public void managementPortServesHealthInfoAndMetricsWithoutAuthenticationAndWithoutTheMainContextFilter()
            throws Exception {
        SOURCE_FILTER_HITS.set(0);

        Response health = get(managementPort, "/actuator/health");
        assertEquals(health.toString(), 200, health.status);
        assertTrue(health.toString(), health.body.contains("\"status\""));

        Response metrics = get(managementPort, "/actuator/metrics/jvm.memory.used");
        assertEquals(metrics.toString(), 200, metrics.status);
        assertTrue(metrics.toString(), metrics.body.contains("\"measurements\""));

        assertEquals(200, get(managementPort, "/actuator/info").status);

        // nothing else is exposed there
        assertEquals(404, get(managementPort, "/actuator/env").status);

        // the filter registered in the main context does not guard the management context: no
        // source check, no gateway token header, which is why the container probes need neither
        assertEquals("main-context filter ran on the management port", 0, SOURCE_FILTER_HITS.get());
    }

    @Test
    public void servicePortNoLongerHasTheActuatorButKeepsFilterAndSecurityChain() throws Exception {
        SOURCE_FILTER_HITS.set(0);

        Response actuator = get(servicePort, "/actuator/health");
        assertEquals("the actuator moved away from the service port", 404, actuator.status);

        // the request did pass through the main-context filter on its way to the 404
        assertEquals(1, SOURCE_FILTER_HITS.get());

        // ... and the chain still guards everything that is not on the permit list
        assertEquals(401, get(servicePort, "/anything").status);
    }

    // ------------------------------------------------------------------
    // the application under test
    // ------------------------------------------------------------------

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(ManagementPortIsolationTest.SecurityChain.class)
    static class App {

        /** Stands for the executor's GatewaySourceFilter: a FilterRegistrationBean of the main context on /* */
        @Bean
        FilterRegistrationBean<Filter> sourceFilter() {
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(new Filter() {
                @Override
                public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                        throws IOException, jakarta.servlet.ServletException {
                    SOURCE_FILTER_HITS.incrementAndGet();
                    chain.doFilter(request, response);
                }
            });
            registration.addUrlPatterns("/*");
            registration.setOrder(1);
            return registration;
        }
    }

    /**
     * Mirrors the manager's chain: {@code /actuator/**} needs no session, everything else does
     * ({@code /error**} is on the manager's permit list as well — without it the error dispatch of a
     * 404 would itself be answered with 401).
     */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class SecurityChain {

        @Bean
        SecurityFilterChain chain(HttpSecurity http) throws Exception {
            http.csrf(AbstractHttpConfigurer::disable)
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers("/actuator/**", "/error**").permitAll()
                            .anyRequest().authenticated())
                    .httpBasic(Customizer.withDefaults());
            return http.build();
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static int[] freePorts(int count) throws IOException {
        int[] ports = new int[count];
        for (int i = 0; i < count; i++) {
            try (ServerSocket socket = new ServerSocket(0, 50, new InetSocketAddress("127.0.0.1", 0).getAddress())) {
                ports[i] = socket.getLocalPort();
            }
        }
        return ports;
    }

    private static Response get(int port, String path) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path)
                .toURL().openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        int status = connection.getResponseCode();
        String body;
        try (InputStream in = status < 400 ? connection.getInputStream() : connection.getErrorStream()) {
            body = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            connection.disconnect();
        }
        return new Response(status, body);
    }

    private static final class Response {
        final int status;
        final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public String toString() {
            return status + " " + body;
        }
    }
}
