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

    /** A request parameter by name, null when the request did not carry it; the map is the one the SQL bindings read. */
    @Comment("comment.req.getParam")
    public Object getParam(@Comment("comment.param.paramName") String name) {
        return this.params.get(name);
    }

    /** Whether the request carried the parameter at all — a parameter sent with a null value counts as carried. */
    @Comment("comment.req.hasParam")
    public boolean hasParam(@Comment("comment.param.paramName") String name) {
        return this.params.containsKey(name);
    }
}
