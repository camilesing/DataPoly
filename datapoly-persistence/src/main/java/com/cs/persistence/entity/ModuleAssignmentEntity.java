// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.entity;

import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ModuleAssignmentEntity {

    private Long moduleId;
    private String moduleName;
    private Long assigmentId;
    private String assigmentName;
    private Long groupId;
}
