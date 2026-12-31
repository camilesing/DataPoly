// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;

import java.util.Map;

@Module(ReqVarModule.VAR_NAME)
public class ReqVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "req";

    private Map<String, Object> params;

    public ReqVarModule(Map<String, Object> params) {
        this.params = params;
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    @Comment("comment.req.setParam")
    public void setParam(@Comment("comment.param.paramName") String name, @Comment("comment.param.paramValue") Object value) {
        this.params.put(name, value);
    }
}
