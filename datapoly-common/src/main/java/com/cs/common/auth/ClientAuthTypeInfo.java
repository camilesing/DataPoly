// Use of this source code is governed by a BSD-style license
package com.cs.common.auth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Metadata for one selectable authentication algorithm, returned to the client-management page.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClientAuthTypeInfo {

    private String type;

    private String name;

    private String description;

    /** The host's built-in bearer-token scheme. */
    private boolean defaultType;
}