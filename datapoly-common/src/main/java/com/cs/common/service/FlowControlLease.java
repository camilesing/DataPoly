// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.service;

/**
 * Handle returned by {@link FlowControlManger#checkFlowControl} when a request passed the
 * flow-control gate. Close it only after the guarded work finishes so thread-grade rules
 * track real concurrency and response times are recorded; null means blocked.
 */
public interface FlowControlLease extends AutoCloseable {

    @Override
    void close();
}
