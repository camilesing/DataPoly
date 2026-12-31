// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.extension;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * Published after an assignment update has been persisted. Extensions wanting
 * push-style reaction (cache eviction, audit trail, sync to external systems, ...)
 * listen with a plain {@code @EventListener}.
 */
@Getter
public class ApiAssignmentUpdateEvent extends ApplicationEvent {

    private final ApiUpdatePostContext context;

    public ApiAssignmentUpdateEvent(ApiUpdatePostContext context) {
        super(context);
        this.context = context;
    }
}
