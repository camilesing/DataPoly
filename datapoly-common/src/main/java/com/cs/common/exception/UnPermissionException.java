// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.exception;

public class UnPermissionException extends RuntimeException {

    public UnPermissionException(String message) {
        super(message);
    }

    public UnPermissionException(String message, Throwable cause) {
        super(message, cause);
    }
}
