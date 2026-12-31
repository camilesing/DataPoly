// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package io.modelcontextprotocol.server.transport;

public interface WebMvcSseServerAuthChecker {

    String getTokenParamName();

    boolean checkTokenValid(String token);
}
