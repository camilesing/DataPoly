// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.auth;

/**
 * Pluggable authentication algorithm for an application client ({@code DATAPOLY_APP_CLIENT}).
 *
 * <p>Providers register either as Spring beans (ordered by {@code @Order}) or via
 * {@code META-INF/services/com.cs.common.auth.ClientAuthenticator}. A client selects one
 * provider by the {@code auth_type} column; {@link #DEFAULT_TYPE} is the built-in bearer-token
 * scheme and is reserved for the host implementation.</p>
 *
 * <p>Implementations must be stateless and thread-safe. {@link #supports(ClientAuthenticationContext)}
 * runs on every closed-API request and decides by credential shape only (headers present); it must
 * stay cheap, side-effect free and must not read the request body. All parsing and cryptographic
 * verification happens in {@link #authenticate(ClientAuthenticationContext)}.</p>
 */
public interface ClientAuthenticator {

    /** Built-in bearer-token scheme; stored as the default for every existing/new client. */
    String DEFAULT_TYPE = "token";

    /** Stable identifier persisted in {@code DATAPOLY_APP_CLIENT.auth_type}. */
    String type();

    /** Human-readable name shown in the client-management dropdown. */
    default String displayName() {
        return type();
    }

    /** Optional description shown next to the dropdown option. */
    default String description() {
        return "";
    }

    /** Relative order among registered providers; lower values run first. */
    default int order() {
        return 0;
    }

    /**
     * Whether the framework should buffer and replay the request body. Returning {@code true}
     * makes {@link ClientAuthenticationContext#body()} available and replaces the request passed
     * down the filter chain with a replay-safe wrapper.
     */
    default boolean requiresRequestBody() {
        return false;
    }

    /**
     * Whether this request carries the credentials of this scheme. Must not validate anything and
     * must not consume the body; returning {@code true} for an unrelated request makes the request
     * ambiguous and is rejected with 401.
     */
    boolean supports(ClientAuthenticationContext context);

    /**
     * Verifies the request credentials and returns the authenticated {@code appKey}.
     *
     * @throws com.cs.common.exception.UnAuthorizedException when the credentials are missing,
     *         invalid or expired
     */
    String authenticate(ClientAuthenticationContext context);

    /** Normalizes a stored/requested type: {@code null}/blank means the built-in default. */
    static String normalizeType(String type) {
        if (null == type) {
            return DEFAULT_TYPE;
        }
        String trimmed = type.trim();
        return trimmed.isEmpty() ? DEFAULT_TYPE : trimmed;
    }
}