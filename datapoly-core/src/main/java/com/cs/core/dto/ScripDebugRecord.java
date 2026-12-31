// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.service.DisplayRecord;

public class ScripDebugRecord implements DisplayRecord {

    private String text;

    public ScripDebugRecord(String text) {
        this.text = text;
    }

    @Override
    public String getDisplayText() {
        return text;
    }
}
