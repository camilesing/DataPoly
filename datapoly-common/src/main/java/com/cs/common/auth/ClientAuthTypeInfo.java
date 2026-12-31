// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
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