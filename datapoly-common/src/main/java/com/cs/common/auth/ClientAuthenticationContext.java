// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Read-only request view handed to a {@link ClientAuthenticator}. It is created per request and
 * never shared between threads.
 */
public interface ClientAuthenticationContext {

    /**
     * The request as it will be passed down the filter chain. When the selected authenticator
     * declares {@link ClientAuthenticator#requiresRequestBody()}, this is a replay-safe wrapper,
     * so reading the body here does not starve the API engine.
     */
    HttpServletRequest request();

    /** API path as registered (for example {@code query/foo}), without the {@code /api} prefix. */
    String apiPath();

    /**
     * Cached request body bytes. Only available when the selected authenticator returned
     * {@code requiresRequestBody() == true}; otherwise an {@link IllegalStateException} is thrown.
     */
    byte[] body();

    /**
     * Looks up a client by {@code appKey}. Returns {@code null} when no client exists. The account
     * carries the plaintext {@code appSecret} so a signature implementation can verify requests;
     * implementations must not log or persist it.
     */
    ClientAccount client(String appKey);
}