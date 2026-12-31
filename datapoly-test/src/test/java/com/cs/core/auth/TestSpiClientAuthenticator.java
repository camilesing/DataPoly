// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.auth;

import com.cs.common.auth.ClientAuthenticationContext;
import com.cs.common.auth.ClientAuthenticator;

/**
 * Test-only {@code META-INF/services} provider. It recognizes a single fixture header so it never
 * interferes with other tests' request shapes.
 */
public class TestSpiClientAuthenticator implements ClientAuthenticator {

    public static final String TYPE = "test-spi";
    public static final String HEADER = "X-Test-Auth";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String displayName() {
        return "Test SPI";
    }

    @Override
    public boolean supports(ClientAuthenticationContext context) {
        return null != context.request() && "fixture".equals(context.request().getHeader(HEADER));
    }

    @Override
    public String authenticate(ClientAuthenticationContext context) {
        return "spi-client";
    }
}