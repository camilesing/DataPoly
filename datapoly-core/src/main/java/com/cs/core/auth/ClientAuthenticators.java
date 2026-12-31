// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.auth;

import com.cs.common.auth.ClientAuthTypeInfo;
import com.cs.common.auth.ClientAuthenticationContext;
import com.cs.common.auth.ClientAuthenticator;
import com.cs.core.servlet.TokenClientAuthenticator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * Registry of application-client authentication algorithms.
 *
 * <p>Spring beans and {@code META-INF/services/com.cs.common.auth.ClientAuthenticator} providers
 * are merged. A Spring bean overrides an SPI provider with the same {@code type()}; a class present
 * in both channels is registered once using the Spring instance. The built-in {@code token} type is
 * reserved and cannot be replaced by an extension.</p>
 *
 * <p>The built-in descriptor is always reported by {@link #availableTypes()} even on the manager
 * node, where the token authenticator itself is not instantiated (it lives in the executor-only
 * component-scan package).</p>
 */
@Slf4j
@Component
public class ClientAuthenticators {

    private static final String BUILTIN_CLASS = TokenClientAuthenticator.class.getName();

    private static final ClientAuthTypeInfo DEFAULT_TYPE_INFO = ClientAuthTypeInfo.builder()
            .type(ClientAuthenticator.DEFAULT_TYPE)
            .name("Token")
            .description("Built-in bearer token authentication")
            .defaultType(true)
            .build();

    private final List<ClientAuthenticator> authenticators;
    private final List<ClientAuthTypeInfo> availableTypes;

    @Autowired
    public ClientAuthenticators(List<ClientAuthenticator> springBeans) {
        this(springBeans, true);
    }

    private ClientAuthenticators(List<ClientAuthenticator> springBeans, boolean loadSpi) {
        Map<String, ClientAuthenticator> registered = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        Set<String> spiClasses = new HashSet<>();

        if (loadSpi) {
            try {
                for (ClientAuthenticator provider : ServiceLoader.load(
                        ClientAuthenticator.class, ClientAuthenticator.class.getClassLoader())) {
                    if (register(registered, sources, provider, "SPI")) {
                        spiClasses.add(provider.getClass().getName());
                    }
                }
            } catch (Throwable t) {
                log.warn("Failed to discover ClientAuthenticator providers via ServiceLoader: {}", t.getMessage());
            }
        }

        if (null != springBeans) {
            for (ClientAuthenticator bean : springBeans) {
                if (null == bean) {
                    continue;
                }
                if (spiClasses.remove(bean.getClass().getName())) {
                    // Same class registered both ways: the Spring instance wins, no duplicate warning
                    setProvider(registered, sources, bean, "Spring");
                } else {
                    register(registered, sources, bean, "Spring");
                }
            }
        }

        List<ClientAuthenticator> ordered = new ArrayList<>(registered.values());
        ordered.sort(Comparator.comparingInt(ClientAuthenticator::order));
        this.authenticators = Collections.unmodifiableList(ordered);

        List<ClientAuthTypeInfo> types = new ArrayList<>();
        types.add(DEFAULT_TYPE_INFO);
        Set<String> seenTypes = new HashSet<>();
        seenTypes.add(ClientAuthenticator.DEFAULT_TYPE);
        for (ClientAuthenticator authenticator : this.authenticators) {
            String type = ClientAuthenticator.normalizeType(authenticator.type());
            if (!seenTypes.add(type)) {
                continue;
            }
            types.add(ClientAuthTypeInfo.builder()
                    .type(type)
                    .name(blankToDefault(authenticator.displayName(), type))
                    .description(null == authenticator.description() ? "" : authenticator.description())
                    .defaultType(false)
                    .build());
        }
        this.availableTypes = Collections.unmodifiableList(types);

        if (this.authenticators.isEmpty()) {
            log.info("Client authenticator registry: built-in [{}] only", ClientAuthenticator.DEFAULT_TYPE);
        } else {
            log.info("Client authenticator registry: built-in [{}], providers {}",
                    ClientAuthenticator.DEFAULT_TYPE, sources);
        }
    }

    /** Registry with no providers and no SPI discovery, for unit tests and absent-host fallbacks. */
    public static ClientAuthenticators empty() {
        return new ClientAuthenticators(Collections.emptyList(), false);
    }

    /** All selectable algorithms, built-in first. */
    public List<ClientAuthTypeInfo> availableTypes() {
        return availableTypes;
    }

    /** Human-readable name for a stored type; unknown types fall back to the raw value. */
    public String displayName(String type) {
        String normalized = ClientAuthenticator.normalizeType(type);
        for (ClientAuthTypeInfo info : availableTypes) {
            if (info.getType().equals(normalized)) {
                return info.getName();
            }
        }
        return normalized;
    }

    public List<ClientAuthenticator> registered() {
        return authenticators;
    }

    /**
     * Returns the single provider recognizing this request's credential shape. {@code null} means
     * no provider matched or more than one did; both are rejected by the caller with 401.
     */
    public ClientAuthenticator select(ClientAuthenticationContext context) {
        ClientAuthenticator matched = null;
        for (ClientAuthenticator authenticator : authenticators) {
            boolean supports;
            try {
                supports = authenticator.supports(context);
            } catch (Throwable t) {
                log.warn("Client authenticator [{}] failed in supports() for path [{}]: {}",
                        authenticator.type(), context.apiPath(), t.getMessage(), t);
                continue;
            }
            if (!supports) {
                continue;
            }
            if (null != matched) {
                log.warn("Ambiguous client authentication for path [{}]: both [{}] and [{}] matched",
                        context.apiPath(), matched.type(), authenticator.type());
                return null;
            }
            matched = authenticator;
        }
        return matched;
    }

    private boolean register(Map<String, ClientAuthenticator> registered, Map<String, String> sources,
                             ClientAuthenticator candidate, String source) {
        if (null == candidate) {
            return false;
        }
        String type = ClientAuthenticator.normalizeType(candidate.type());
        if (ClientAuthenticator.DEFAULT_TYPE.equals(type) && !isBuiltinClass(candidate)) {
            log.warn("Ignoring {} ClientAuthenticator {}: type [{}] is reserved",
                    source, candidate.getClass().getName(), type);
            return false;
        }

        ClientAuthenticator existing = registered.get(type);
        if (null == existing) {
            setProvider(registered, sources, candidate, source);
            return true;
        }
        if ("Spring".equals(source) && "SPI".equals(sources.get(type))) {
            log.warn("ClientAuthenticator type [{}] from SPI is overridden by Spring bean {}",
                    type, candidate.getClass().getName());
            setProvider(registered, sources, candidate, source);
            return true;
        }
        if (existing.getClass().equals(candidate.getClass())) {
            setProvider(registered, sources, candidate, source);
            return true;
        }
        log.warn("Duplicate ClientAuthenticator type [{}]: keeping {}, ignoring {} ({})",
                type, existing.getClass().getName(), candidate.getClass().getName(), source);
        return false;
    }

    private void setProvider(Map<String, ClientAuthenticator> registered, Map<String, String> sources,
                             ClientAuthenticator candidate, String source) {
        String type = ClientAuthenticator.normalizeType(candidate.type());
        registered.put(type, candidate);
        sources.put(type, source);
    }

    private boolean isBuiltinClass(ClientAuthenticator candidate) {
        return BUILTIN_CLASS.equals(candidate.getClass().getName());
    }

    private static String blankToDefault(String value, String fallback) {
        return null == value || value.trim().isEmpty() ? fallback : value;
    }
}