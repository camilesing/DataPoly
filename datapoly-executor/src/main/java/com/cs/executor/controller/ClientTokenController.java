// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.controller;

import com.cs.common.dto.*;
import com.cs.common.exception.*;
import com.cs.common.util.ClientAddressResolver;
import com.cs.core.servlet.*;
import com.cs.executor.filter.GatewaySourceFilter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.servlet.http.*;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/token")
public class ClientTokenController {

    @Resource
    private ClientTokenService clientTokenService;

    @Resource
    private ClientTokenGuard clientTokenGuard;

    /**
     * The peers {@code GatewaySourceFilter} admits — one list, no second one to keep in sync: whoever may
     * forward requests to the executor is the one whose passed-through client address the lockout key
     * may trust. The address is never used for an access decision.
     */
    @Value("${datapoly.executor.gateway.trusted-cidrs:" + GatewaySourceFilter.DEFAULT_TRUSTED_CIDRS + "}")
    private String trustedCidrs;

    @PostMapping(value = "/generate", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity generateToken(@RequestBody Map<String, String> body,
                                      HttpServletRequest request, HttpServletResponse response) {
        String clientId = body.get("clientId");
        // Keyed on the client the gateway saw, not on the gateway: every request arrives from the gateway,
        // so the peer address alone would put all clients of one clientId into a single lockout bucket
        String remoteAddr = ClientAddressResolver.resolve(request, trustedCidrs);
        try {
            clientTokenGuard.checkAllowed(clientId, remoteAddr);
        } catch (CommonException e) {
            response.setStatus(e.getCode().getHttpStatus());
            return ResultEntity.failed(e.getCode(), e.getMessage());
        }

        try {
            AccessToken token = clientTokenService.generateToken(clientId, body.get("secret"));
            clientTokenGuard.recordSuccess(clientId, remoteAddr);
            return ResultEntity.success(token);
        } catch (CommonException e) {
            clientTokenGuard.recordFailure(clientId, remoteAddr);
            response.setStatus(e.getCode().getHttpStatus());
            return ResultEntity.failed(e.getCode(), e.getMessage());
        } catch (Exception e) {
            clientTokenGuard.recordFailure(clientId, remoteAddr);
            log.error("Failed to generate token for clientId [{}]", clientId, e);
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            return ResultEntity.failed(ResponseErrorCode.ERROR_INTERNAL_ERROR, "token.generate.failed");
        }
    }
}
