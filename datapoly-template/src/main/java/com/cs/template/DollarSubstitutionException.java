// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

/**
 * Thrown when ${} literal substitution is forbidden (S3); the caller (core layer) converts it into a generic business error.
 */
public class DollarSubstitutionException extends RuntimeException {

    public DollarSubstitutionException(String message) {
        super(message);
    }
}
