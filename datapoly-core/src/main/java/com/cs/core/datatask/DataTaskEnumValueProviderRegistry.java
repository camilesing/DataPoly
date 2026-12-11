// Use of this source code is governed by a BSD-style license
package com.cs.core.datatask;

import com.cs.common.datatask.DataTaskEnumFetchRequest;
import com.cs.common.datatask.DataTaskEnumValueProvider;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Resolution point for enum-value providers, mirroring {@link DataTaskSinkRegistry}:
 * Spring beans take precedence over {@code META-INF/services} entries, and an extension jar
 * can contribute a provider without touching the host. A non-default provider that
 * {@link DataTaskEnumValueProvider#supports supports} the request wins; the built-in
 * {@code sql} provider is the fallback.
 */
@Slf4j
@Component
public class DataTaskEnumValueProviderRegistry {

    private final Map<String, DataTaskEnumValueProvider> providers = new LinkedHashMap<>();

    public DataTaskEnumValueProviderRegistry(@Nullable List<DataTaskEnumValueProvider> registered) {
        try {
            List<DataTaskEnumValueProvider> spi = new ArrayList<>();
            for (DataTaskEnumValueProvider provider
                    : ServiceLoader.load(DataTaskEnumValueProvider.class,
                    DataTaskEnumValueProvider.class.getClassLoader())) {
                spi.add(provider);
            }
            registerAll(spi);
        } catch (Throwable t) {
            log.warn("Failed to discover DataTaskEnumValueProvider via ServiceLoader: {}", t.getMessage());
        }
        registerAll(registered);
    }

    private void registerAll(List<DataTaskEnumValueProvider> candidates) {
        if (null == candidates) {
            return;
        }
        for (DataTaskEnumValueProvider provider : candidates) {
            String type = provider.type();
            if (null == type || type.trim().isEmpty()) {
                log.warn("Ignore DataTaskEnumValueProvider without registration type: {}",
                        provider.getClass().getName());
                continue;
            }
            DataTaskEnumValueProvider previous = providers.put(type.trim(), provider);
            if (null != previous) {
                log.warn("Duplicate DataTaskEnumValueProvider type [{}] from {}, overridden by {}",
                        type, previous.getClass().getName(), provider.getClass().getName());
            }
        }
    }

    /**
     * Provider for one request: a supporting non-default provider first, the built-in SQL
     * provider last. The built-in one is mandatory — without it an unclaimed request would
     * have no implementation at all.
     */
    public DataTaskEnumValueProvider resolve(DataTaskEnumFetchRequest request) {
        for (DataTaskEnumValueProvider provider : providers.values()) {
            if (!DataTaskEnumValueProvider.DEFAULT_TYPE.equals(provider.type())
                    && provider.supports(request)) {
                return provider;
            }
        }
        DataTaskEnumValueProvider sql = providers.get(DataTaskEnumValueProvider.DEFAULT_TYPE);
        if (null == sql) {
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR,
                    "datatask.enum.provider.missing", DataTaskEnumValueProvider.DEFAULT_TYPE);
        }
        return sql;
    }

    public Optional<DataTaskEnumValueProvider> get(String type) {
        return Optional.ofNullable(null == type ? null : providers.get(type.trim()));
    }

    public Set<String> knownTypes() {
        return Collections.unmodifiableSet(providers.keySet());
    }
}