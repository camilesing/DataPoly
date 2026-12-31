// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.datatask;

/**
 * Extension point delivering the reshaped query result of an asynchronous data task
 * to an arbitrary destination (object storage, message broker, filesystem, ...).
 *
 * <p>Providers register either as Spring beans (host application classpath) or via
 * {@code META-INF/services/com.cs.common.datatask.DataTaskSink}. A task definition
 * selects one provider by {@link #type()}.</p>
 */
public interface DataTaskSink {

    /** Unique registration identifier referenced by task definitions. */
    String type();

    /**
     * Open a fresh session for one job invocation.
     *
     * @param request immutable delivery context (identity, config, resolved headers)
     */
    SinkSession openSession(SinkRequest request) throws Exception;
}
