// Use of this source code is governed by a BSD-style license
package com.cs.core.auth;

import com.cs.common.auth.ClientAccount;
import com.cs.common.auth.ClientAuthTypeInfo;
import com.cs.common.auth.ClientAuthenticationContext;
import com.cs.common.auth.ClientAuthenticator;
import org.junit.After;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Registration/merge semantics of the client-authentication registry: the built-in descriptor is
 * always present, Spring beans override SPI providers of the same type, the reserved token type
 * cannot be replaced, and selection fails closed on zero or multiple matches.
 */
public class ClientAuthenticatorsTest {

    private AnnotationConfigApplicationContext context;

    @After
    public void tearDown() {
        if (null != context) {
            context.close();
        }
    }

    @Test
    public void registryBootsWithoutProviderBeans() {
        context = new AnnotationConfigApplicationContext(ClientAuthenticators.class);

        ClientAuthenticators registry = context.getBean(ClientAuthenticators.class);
        assertTrue(registry.availableTypes().stream()
                .anyMatch(type -> ClientAuthenticator.DEFAULT_TYPE.equals(type.getType())));
    }

    @Test
    public void springProviderBeanIsDiscovered() {
        context = new AnnotationConfigApplicationContext(ClientAuthenticators.class, OneProviderConfig.class);

        ClientAuthenticators registry = context.getBean(ClientAuthenticators.class);
        assertTrue(registry.registered().contains(context.getBean("wiredAuthenticator")));
        assertTrue(registry.availableTypes().stream().anyMatch(type -> "wired".equals(type.getType())));
    }

    @Test
    public void builtInTypeIsAlwaysAvailable() {
        ClientAuthenticators registry = ClientAuthenticators.empty();

        List<ClientAuthTypeInfo> types = registry.availableTypes();
        assertEquals(1, types.size());
        assertEquals(ClientAuthenticator.DEFAULT_TYPE, types.get(0).getType());
        assertTrue(types.get(0).isDefaultType());
        assertEquals("Token", registry.displayName(null));
        assertEquals("Token", registry.displayName(""));
        assertEquals("custom", registry.displayName("custom"));
    }

    @Test
    public void spiProvidersAreDiscovered() {
        ClientAuthenticators registry = new ClientAuthenticators(Collections.emptyList());

        assertTrue(registry.registered().stream()
                .anyMatch(provider -> provider instanceof TestSpiClientAuthenticator));
        assertTrue(registry.availableTypes().stream()
                .anyMatch(type -> TestSpiClientAuthenticator.TYPE.equals(type.getType())));
    }

    @Test
    public void emptyRegistryDoesNotLoadSpi() {
        ClientAuthenticators registry = ClientAuthenticators.empty();
        assertTrue(registry.registered().isEmpty());
        assertFalse(registry.availableTypes().stream()
                .anyMatch(type -> TestSpiClientAuthenticator.TYPE.equals(type.getType())));
    }

    @Test
    public void springBeanOverridesSpiProviderWithSameType() {
        StubAuthenticator spring = new StubAuthenticator(TestSpiClientAuthenticator.TYPE, true);
        ClientAuthenticators registry = new ClientAuthenticators(Collections.singletonList(spring));

        List<ClientAuthenticator> registered = registry.registered();
        assertTrue(registered.contains(spring));
        assertFalse(registered.stream().anyMatch(provider -> provider instanceof TestSpiClientAuthenticator));
        List<ClientAuthTypeInfo> matches = registry.availableTypes().stream()
                .filter(type -> TestSpiClientAuthenticator.TYPE.equals(type.getType()))
                .collect(Collectors.toList());
        assertEquals("the type is listed once", 1, matches.size());
    }

    @Test
    public void reservedTokenTypeCannotBeOverridden() {
        StubAuthenticator rogue = new StubAuthenticator(ClientAuthenticator.DEFAULT_TYPE, true);
        ClientAuthenticators registry = new ClientAuthenticators(Collections.singletonList(rogue));

        assertFalse(registry.registered().contains(rogue));
        assertEquals(ClientAuthenticator.DEFAULT_TYPE, registry.availableTypes().get(0).getType());
        assertTrue(registry.availableTypes().get(0).isDefaultType());
    }

    @Test
    public void sameClassInBothChannelsRegistersTheSpringInstanceOnce() {
        // the provider class is also listed in the test META-INF/services file, so this constructor loads
        // an SPI instance of it; the Spring instance replaces it instead of doubling the type
        TestSpiClientAuthenticator bean = new TestSpiClientAuthenticator();
        ClientAuthenticators registry = new ClientAuthenticators(Collections.singletonList(bean));

        List<ClientAuthenticator> ofThatClass = registry.registered().stream()
                .filter(provider -> provider instanceof TestSpiClientAuthenticator)
                .collect(Collectors.toList());
        assertEquals(1, ofThatClass.size());
        assertSame(bean, ofThatClass.get(0));
        assertEquals("the type is listed once", 1, registry.availableTypes().stream()
                .filter(type -> TestSpiClientAuthenticator.TYPE.equals(type.getType()))
                .count());
    }

    @Test
    public void selectReturnsTheSingleMatchingProvider() {
        StubAuthenticator matching = new StubAuthenticator("a", true);
        StubAuthenticator other = new StubAuthenticator("b", false);
        ClientAuthenticators registry = new ClientAuthenticators(Arrays.asList(matching, other));

        assertSame(matching, registry.select(context(Collections.emptyMap())));
    }

    @Test
    public void selectReturnsNullWhenNothingMatches() {
        ClientAuthenticators registry = new ClientAuthenticators(Collections.singletonList(
                new StubAuthenticator("a", false)));

        assertNull(registry.select(context(Collections.emptyMap())));
    }

    @Test
    public void selectReturnsNullWhenCredentialsShapeIsAmbiguous() {
        ClientAuthenticators registry = new ClientAuthenticators(Arrays.asList(
                new StubAuthenticator("a", true), new StubAuthenticator("b", true)));

        assertNull(registry.select(context(Collections.emptyMap())));
    }

    private static ClientAuthenticationContext context(Map<String, String> headers) {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(
                ClientAuthenticatorsTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    if ("getHeader".equals(method.getName())) {
                        return headers.get(String.valueOf(args[0]));
                    }
                    if ("getMethod".equals(method.getName())) {
                        return "POST";
                    }
                    if ("getRequestURI".equals(method.getName())) {
                        return "/api/test";
                    }
                    return null;
                });
        return new ClientAuthenticationContext() {
            @Override
            public HttpServletRequest request() {
                return request;
            }

            @Override
            public String apiPath() {
                return "test";
            }

            @Override
            public byte[] body() {
                return new byte[0];
            }

            @Override
            public ClientAccount client(String appKey) {
                return null;
            }
        };
    }

    @Configuration
    static class OneProviderConfig {

        @Bean
        ClientAuthenticator wiredAuthenticator() {
            return new StubAuthenticator("wired", false);
        }
    }

    private static final class StubAuthenticator implements ClientAuthenticator {

        private final String type;
        private final boolean matches;

        private StubAuthenticator(String type, boolean matches) {
            this.type = type;
            this.matches = matches;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public boolean supports(ClientAuthenticationContext context) {
            return matches;
        }

        @Override
        public String authenticate(ClientAuthenticationContext context) {
            return "client";
        }
    }
}