// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.enums.ProductTypeEnum;
import lombok.Data;

@Data
public class ExpImpDataSourceModel {

    private String name;

    private ProductTypeEnum type;

    private String version;

    private String driver;

    private String url;

    private String username;

    private String password;
}
