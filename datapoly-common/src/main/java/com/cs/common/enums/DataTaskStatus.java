// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.enums;

/**
 * Lifecycle states of an asynchronous data task job.
 * PENDING -> RUNNING -> SUCCESS/FAILED; a queued job may go straight to CANCELED,
 * a running one first carries cancel_requested and ends as CANCELED cooperatively.
 */
public enum DataTaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    CANCELED;

    public boolean isFinal() {
        return this == SUCCESS || this == FAILED || this == CANCELED;
    }
}
