// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.enums.DataTaskStatus;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * Published through the standard Spring event mechanism when a job reaches a terminal
 * state. Extensions wanting push-style frontend notification (websocket/SSE/webhook)
 * listen for this event with a plain @EventListener and may filter on
 * {@link #getSinkType()}.
 *
 * <p>It is raised on the node that recorded the terminal state: the executor that ran the
 * job, except for a job cancelled while still queued, which no executor ever saw — that
 * one is published by the manager node handling the cancel request.</p>
 */
@Getter
public class DataTaskEvent extends ApplicationEvent {

    private final Long jobId;
    private final Long defId;
    private final String defName;
    private final DataTaskStatus status;
    private final long totalRows;
    private final String artifactUri;
    private final String errorMessage;
    private final String sinkType;

    public DataTaskEvent(Long jobId, Long defId, String defName, DataTaskStatus status,
                         long totalRows, String artifactUri, String errorMessage, String sinkType) {
        super(jobId);
        this.jobId = jobId;
        this.defId = defId;
        this.defName = defName;
        this.status = status;
        this.totalRows = totalRows;
        this.artifactUri = artifactUri;
        this.errorMessage = errorMessage;
        this.sinkType = sinkType;
    }
}
