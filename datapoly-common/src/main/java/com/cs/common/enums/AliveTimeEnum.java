// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.enums;

import com.cs.common.consts.Constants;

public enum AliveTimeEnum {
    PERIOD("短期", Constants.CLIENT_TOKEN_DURATION_SECONDS),
    LONGEVITY("长期", Constants.CLIENT_TOKEN_LONGEVITY);

    private String name;
    private long value;

    AliveTimeEnum(String name, long value) {
        this.name = name;
        this.value = value;
    }

    public String getName() {
        return name;
    }

    public long getValue() {
        return value;
    }
}
