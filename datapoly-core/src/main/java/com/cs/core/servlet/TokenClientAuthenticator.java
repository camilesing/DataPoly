// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.auth.ClientAuthenticationContext;
import com.cs.common.auth.ClientAuthenticator;
import com.cs.common.exception.UnAuthorizedException;
import com.cs.common.util.TokenUtils;
import com.cs.core.util.ParamMaskUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import jakarta.annotation.Resource;

/**
 * Built-in bearer-token algorithm: the client exchanges {@code appKey}/{@code appSecret} at
 * {@code /token/generate} and sends the resulting opaque token as {@code Authorization: Bearer}.
 *
 * <p>Bean registration lives in the executor-only component-scan package {@code com.cs.core.servlet},
 * so the manager node (which never authenticates data requests) can still list the built-in type
 * without instantiating this class. That listed name and description come from the registry's own
 * descriptor, never from here.</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TokenClientAuthenticator implements ClientAuthenticator {

    @Resource
    private ClientTokenService clientTokenService;

    @Override
    public String type() {
        return DEFAULT_TYPE;
    }

    @Override
    public boolean supports(ClientAuthenticationContext context) {
        return null != TokenUtils.getRequestToken(context.request());
    }

    @Override
    public String authenticate(ClientAuthenticationContext context) {
        String token = TokenUtils.getRequestToken(context.request());
        if (StringUtils.isBlank(token)) {
            throw new UnAuthorizedException("Need bearer token.");
        }
        String appKey = clientTokenService.verifyTokenAndGetAppKey(token);
        if (null == appKey) {
            log.error("Failed get app key from token [{}], maybe is invalid or expired. ",
                    ParamMaskUtils.maskValue(token));
            throw new UnAuthorizedException("Invalid or Expired Token.");
        }
        return appKey;
    }
}