// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.deploy;

import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.cloud.gateway.config.GlobalCorsProperties;
import org.springframework.cloud.gateway.handler.FilteringWebHandler;
import org.springframework.cloud.gateway.handler.RoutePredicateHandlerMapping;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.cors.CorsConfiguration;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Default CORS of the gateway ({@code spring.cloud.gateway.globalcors} in its application.yaml):
 * an empty {@code DATAPOLY_CORS_ALLOWED_ORIGINS} must mean "CORS disabled", never "every origin".
 *
 * <p>Empty origin lists are a classic trap — {@link CorsConfiguration#applyPermitDefaultValues()}
 * turns "nothing configured" into "*" — so this is not reasoned about but executed: the shipped YAML
 * is bound exactly like {@code @ConfigurationProperties} does at gateway startup, and the requests go
 * through the very code that handles them in production, {@code RoutePredicateHandlerMapping.getHandler}
 * (SCG applies the global CORS map there, there is no CorsWebFilter).
 */
public class GatewayCorsDefaultTest {

    private static final String EVIL = "https://evil.example";
    private static final String APP = "https://app.example.com";
    private static final String OTHER = "https://bi.example.com:8443";
    private static final String GATEWAY_YAML = ConfigFiles.applicationYaml("datapoly-gateway");

    /** The environment of a deployment that did not configure CORS: variable unset, or set to an empty value. */
    private static final List<Map<String, Object>> UNCONFIGURED =
            Arrays.asList(ConfigFiles.noEnv(), ConfigFiles.env("DATAPOLY_CORS_ALLOWED_ORIGINS", ""));

    @Before
    public void requireRepositoryLayout() {
        ConfigFiles.repoFile(GATEWAY_YAML);
    }

    // ------------------------------------------------------------------
    // the shipped default
    // ------------------------------------------------------------------

    @Test
    public void shippedDefaultIsAnEmptyOriginListNotTheWildcard() throws IOException {
        for (Map<String, Object> variables : UNCONFIGURED) {
            List<String> origins = gateway(ConfigFiles.yamlPropertySource(GATEWAY_YAML), variables)
                    .effectiveConfiguration().getAllowedOrigins();
            assertNotNull(origins);
            assertTrue("no origin is allowed by default: " + origins, origins.isEmpty());
        }
        // the other half of the mapping is unchanged
        CorsConfiguration configured = gateway(ConfigFiles.yamlPropertySource(GATEWAY_YAML),
                ConfigFiles.env("DATAPOLY_CORS_ALLOWED_ORIGINS", APP + ", " + OTHER)).effectiveConfiguration();
        assertEquals("exact origins, surrounding whitespace tolerated", Arrays.asList(APP, OTHER),
                configured.getAllowedOrigins());
        assertEquals(List.of("*"), configured.getAllowedMethods());
        assertEquals(List.of("*"), configured.getAllowedHeaders());
    }

    @Test
    public void crossOriginRequestsAreRejectedByDefault() throws IOException {
        for (Map<String, Object> variables : UNCONFIGURED) {
            GatewayMapping gateway = gateway(ConfigFiles.yamlPropertySource(GATEWAY_YAML), variables);

            // preflight
            MockServerWebExchange preflight = request("OPTIONS", EVIL, true);
            gateway.getHandler(preflight).block();
            assertEquals(preflight.toString(), HttpStatus.FORBIDDEN, preflight.getResponse().getStatusCode());
            assertNull(preflight.getResponse().getHeaders().getAccessControlAllowOrigin());

            // plain cross-origin request: refused as well, it is not "processed without CORS headers"
            MockServerWebExchange simple = request("GET", EVIL, false);
            gateway.getHandler(simple).block();
            assertEquals(simple.toString(), HttpStatus.FORBIDDEN, simple.getResponse().getStatusCode());
            assertNull(simple.getResponse().getHeaders().getAccessControlAllowOrigin());
        }
    }

    @Test
    public void sameOriginRequestsCarryNoOriginHeaderAndPassUntouched() throws IOException {
        GatewayMapping gateway = gateway(ConfigFiles.yamlPropertySource(GATEWAY_YAML), ConfigFiles.noEnv());

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("http://gw.example/api/v1/orders").build());
        assertSame("the request reaches the gateway filters", gateway.passThroughHandler(),
                gateway.getHandler(exchange).block());
        assertNull(exchange.getResponse().getStatusCode());
        assertNull(exchange.getResponse().getHeaders().getAccessControlAllowOrigin());
    }

    @Test
    public void configuredOriginsAreAllowedAndEveryOtherOriginStaysRejected() throws IOException {
        GatewayMapping gateway = gateway(ConfigFiles.yamlPropertySource(GATEWAY_YAML),
                ConfigFiles.env("DATAPOLY_CORS_ALLOWED_ORIGINS", APP + "," + OTHER));

        MockServerWebExchange allowed = request("OPTIONS", OTHER, true);
        gateway.getHandler(allowed).block();
        assertNull(allowed.toString(), allowed.getResponse().getStatusCode());
        assertEquals(OTHER, allowed.getResponse().getHeaders().getAccessControlAllowOrigin());

        MockServerWebExchange stranger = request("OPTIONS", EVIL, true);
        gateway.getHandler(stranger).block();
        assertEquals(stranger.toString(), HttpStatus.FORBIDDEN, stranger.getResponse().getStatusCode());
    }

    @Test
    public void anExplicitWildcardIsWhatOptsIntoEveryOrigin() throws IOException {
        GatewayMapping gateway = gateway(ConfigFiles.yamlPropertySource(GATEWAY_YAML),
                ConfigFiles.env("DATAPOLY_CORS_ALLOWED_ORIGINS", "*"));

        MockServerWebExchange preflight = request("OPTIONS", EVIL, true);
        gateway.getHandler(preflight).block();
        assertNull(preflight.toString(), preflight.getResponse().getStatusCode());
        assertEquals("*", preflight.getResponse().getHeaders().getAccessControlAllowOrigin());
    }

    // ------------------------------------------------------------------
    // the production wiring under test
    // ------------------------------------------------------------------

    /** Binds the globalcors block of a YAML document and runs it through SCG's handler mapping. */
    private static GatewayMapping gateway(org.springframework.core.env.PropertySource<?> yaml,
            Map<String, Object> variables) {
        GlobalCorsProperties properties = Binder.get(ConfigFiles.isolatedEnvironment(yaml, variables))
                .bind("spring.cloud.gateway.globalcors", Bindable.of(GlobalCorsProperties.class))
                .get();
        return new GatewayMapping(properties);
    }

    private static MockServerWebExchange request(String method, String origin, boolean preflight) {
        MockServerHttpRequest.BaseBuilder<?> request = "OPTIONS".equals(method)
                ? MockServerHttpRequest.options("http://gw.example/api/v1/orders")
                : MockServerHttpRequest.get("http://gw.example/api/v1/orders");
        request.header(HttpHeaders.ORIGIN, origin);
        if (preflight) {
            request.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST");
            request.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type");
        }
        return MockServerWebExchange.from(request.build());
    }

    /**
     * The gateway's handler mapping with one route that matches the request paths used above. The
     * constructor is where SCG installs the global CORS map; the map it receives is kept so the
     * configuration a request resolves to can be inspected.
     */
    private static final class GatewayMapping extends RoutePredicateHandlerMapping {

        private Map<String, CorsConfiguration> installed;

        GatewayMapping(GlobalCorsProperties globalCorsProperties) {
            super(new FilteringWebHandler(List.of(), false), () -> Flux.just(matchingRoute()),
                    globalCorsProperties, new StandardEnvironment());
        }

        private static Route matchingRoute() {
            return Route.async().id("api").uri("http://localhost").predicate(exchange -> true).build();
        }

        /** Called by the super constructor, i.e. before the field initializers of this class ran. */
        @Override
        public void setCorsConfigurations(Map<String, CorsConfiguration> corsConfigurations) {
            super.setCorsConfigurations(corsConfigurations);
            if (installed == null) {
                installed = new LinkedHashMap<>();
            }
            installed.clear();
            installed.putAll(corsConfigurations);
        }

        CorsConfiguration effectiveConfiguration() {
            return installed.get("/**");
        }

        /** The handler a request ends in when nothing stops it. */
        FilteringWebHandler passThroughHandler() {
            Object handled = getHandler(MockServerWebExchange.from(
                    MockServerHttpRequest.get("http://gw.example/api/v1/orders").build())).block();
            return (FilteringWebHandler) handled;
        }
    }
}
