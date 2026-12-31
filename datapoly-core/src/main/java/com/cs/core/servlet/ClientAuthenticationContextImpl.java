// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.auth.ClientAccount;
import com.cs.common.auth.ClientAuthenticationContext;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Default {@link ClientAuthenticationContext}. Memoizes client lookups for the lifetime of one
 * request so an authenticator and the central type check share a single row read.
 */
public class ClientAuthenticationContextImpl implements ClientAuthenticationContext {

    private final HttpServletRequest request;
    private final String apiPath;
    private final Function<String, ClientAccount> clientLookup;
    private final CachedBodyHttpServletRequest cachedBodyRequest;
    private final Map<String, ClientAccount> clientCache = new HashMap<>();

    public ClientAuthenticationContextImpl(HttpServletRequest request, String apiPath,
                                           Function<String, ClientAccount> clientLookup) {
        this(request, apiPath, clientLookup, null);
    }

    public ClientAuthenticationContextImpl(HttpServletRequest request, String apiPath,
                                           Function<String, ClientAccount> clientLookup,
                                           CachedBodyHttpServletRequest cachedBodyRequest) {
        this.request = request;
        this.apiPath = apiPath;
        this.clientLookup = clientLookup;
        this.cachedBodyRequest = cachedBodyRequest;
    }

    @Override
    public HttpServletRequest request() {
        return request;
    }

    @Override
    public String apiPath() {
        return apiPath;
    }

    @Override
    public byte[] body() {
        if (null == cachedBodyRequest) {
            throw new IllegalStateException(
                    "body() is only available when the authenticator declares requiresRequestBody() == true");
        }
        return cachedBodyRequest.body();
    }

    @Override
    public ClientAccount client(String appKey) {
        if (null == appKey) {
            return null;
        }
        if (clientCache.containsKey(appKey)) {
            return clientCache.get(appKey);
        }
        ClientAccount account = clientLookup.apply(appKey);
        clientCache.put(appKey, account);
        return account;
    }
}