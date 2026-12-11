// Use of this source code is governed by a BSD-style license
package com.cs.executor.controller;

import com.cs.common.consts.Constants;
import com.cs.executor.config.ExecutorCrossConfig;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * {@code /apidoc/knife4j/swagger-resources}: the url it advertises must resolve wherever the
 * executor is deployed, and the endpoints must rely on the global CORS mapping alone.
 */
public class ApiSwaggerControllerTest {

    /**
     * The knife4j UI strips a leading "/" off the url and requests it relative to its own directory
     * ({@code /apidoc/knife4j/}). With the context path prefixed it resolved to
     * {@code /apidoc/knife4j/<context>/swagger.json} — a 404 on every non-root deployment. Relative,
     * it resolves to the mapping this controller serves, under any context path.
     */
    @Test
    public void swaggerResourceUrlIsRelativeAndResolvesToAServedMapping() throws Exception {
        ResponseEntity<List<Map<String, Object>>> response = new ApiSwaggerController().getSwaggerResource();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().size());
        Map<String, Object> resource = response.getBody().get(0);
        assertEquals("/swagger.json", resource.get("url"));
        assertEquals("/swagger.json", resource.get("location"));

        // what the UI asks for: the url, relative to the directory of its own page
        String askedByTheUi = Constants.API_DOC_PATH_PREFIX + "/knife4j" + resource.get("url");
        GetMapping serving = ApiSwaggerController.class
                .getMethod("getSwaggerJson", HttpServletRequest.class).getAnnotation(GetMapping.class);
        assertTrue(askedByTheUi + " must be one of " + Arrays.toString(serving.value()),
                Arrays.asList(serving.value()).contains("/knife4j" + resource.get("url")));
    }

    /**
     * The controller's own {@code @CrossOrigin} (default origins "*") was merged with the global
     * mapping, so {@code /apidoc/**} answered any Origin — with credentials once an origin whitelist
     * was configured. The global mapping already covers these paths; the annotation must not return.
     */
    @Test
    public void apidocEndpointsRelyOnTheGlobalCorsMappingOnly() throws Exception {
        assertNull("no @CrossOrigin on the controller", ApiSwaggerController.class.getAnnotation(CrossOrigin.class));
        for (Method method : ApiSwaggerController.class.getDeclaredMethods()) {
            assertNull(method.getName(), method.getAnnotation(CrossOrigin.class));
        }

        // the global mapping: one registration for /** that carries the configured whitelist
        ExecutorCrossConfig config = new ExecutorCrossConfig();
        Field origins = ExecutorCrossConfig.class.getDeclaredField("allowedOrigins");
        origins.setAccessible(true);
        origins.set(config, "https://app.example.com");
        ExposedCorsRegistry registry = new ExposedCorsRegistry();
        config.addCorsMappings(registry);

        CorsConfiguration global = registry.registered().get("/**");
        assertNotNull("the global CORS mapping must cover /**", global);
        assertEquals(Collections.singletonList("https://app.example.com"), global.getAllowedOriginPatterns());
        assertEquals(Boolean.TRUE, global.getAllowCredentials());
        AntPathMatcher matcher = new AntPathMatcher();
        for (String path : new String[]{"/apidoc/swagger.json", "/apidoc/knife4j/swagger-resources",
                "/apidoc/knife4j/index.html"}) {
            assertTrue(path, matcher.match("/**", path));
        }
    }

    /** Reads what a {@code WebMvcConfigurer} registered; {@link CorsRegistry} keeps that protected. */
    private static final class ExposedCorsRegistry extends CorsRegistry {
        Map<String, CorsConfiguration> registered() {
            return super.getCorsConfigurations();
        }
    }
}
