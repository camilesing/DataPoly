// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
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
 * can contribute a provider without touching the host. The one non-default provider that
 * {@link DataTaskEnumValueProvider#supports supports} the request wins and the built-in
 * {@code sql} provider is the fallback; two of them supporting the same request is refused
 * instead of being settled by registration order, the same way
 * {@code ClientAuthenticators#select} refuses an ambiguous credential.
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
     * Provider for one request: the single non-default provider that supports it, the built-in SQL
     * provider when none does. More than one supporter is an error — fail-closed, naming them — since
     * picking the first would make registration order decide which extension serves the request,
     * silently. The built-in one is mandatory — without it an unclaimed request would have no
     * implementation at all.
     */
    public DataTaskEnumValueProvider resolve(DataTaskEnumFetchRequest request) {
        DataTaskEnumValueProvider matched = null;
        List<String> supporters = null;
        for (DataTaskEnumValueProvider provider : providers.values()) {
            if (DataTaskEnumValueProvider.DEFAULT_TYPE.equals(provider.type()) || !supports(provider, request)) {
                continue;
            }
            if (null == matched) {
                matched = provider;
                continue;
            }
            if (null == supporters) {
                supporters = new ArrayList<>(2);
                supporters.add(matched.getClass().getName());
            }
            supporters.add(provider.getClass().getName());
        }
        if (null != supporters) {
            log.warn("Ambiguous enum value providers for datasource [{}] param [{}]: {}",
                    request.getDatasourceId(), request.getParamName(), supporters);
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR,
                    "datatask.enum.provider.ambiguous", String.join(", ", supporters),
                    request.getDatasourceId(), request.getParamName());
        }
        if (null != matched) {
            return matched;
        }
        DataTaskEnumValueProvider sql = providers.get(DataTaskEnumValueProvider.DEFAULT_TYPE);
        if (null == sql) {
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR,
                    "datatask.enum.provider.missing", DataTaskEnumValueProvider.DEFAULT_TYPE);
        }
        return sql;
    }

    /**
     * A provider that cannot even answer is no supporter: skipped with a warning, like a client
     * authenticator failing in its own {@code supports()}.
     */
    private static boolean supports(DataTaskEnumValueProvider provider, DataTaskEnumFetchRequest request) {
        try {
            return provider.supports(request);
        } catch (Throwable t) {
            log.warn("Enum value provider [{}] failed in supports() for datasource [{}] param [{}]: {}",
                    provider.getClass().getName(), request.getDatasourceId(), request.getParamName(),
                    t.getMessage());
            return false;
        }
    }

    public Optional<DataTaskEnumValueProvider> get(String type) {
        return Optional.ofNullable(null == type ? null : providers.get(type.trim()));
    }

    public Set<String> knownTypes() {
        return Collections.unmodifiableSet(providers.keySet());
    }
}