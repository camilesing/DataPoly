// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.enums;

import lombok.Getter;

@Getter
public enum DurationTimeEnum {

    FOR_EVER(-1),
    ONLY_ONCE(0),
    TIME_VALUE(1),
    ;

    private long value;

    DurationTimeEnum(long value) {
        this.value = value;
    }

}
