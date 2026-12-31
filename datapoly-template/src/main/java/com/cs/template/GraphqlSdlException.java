// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

/**
 * Raised when a GraphQL SDL document fails to parse, to satisfy the root-field {@code @sql}
 * contract, or to assemble into an executable schema.
 */
public class GraphqlSdlException extends RuntimeException {

    public GraphqlSdlException(String message) {
        super(message);
    }

    public GraphqlSdlException(String message, Throwable cause) {
        super(message, cause);
    }
}
