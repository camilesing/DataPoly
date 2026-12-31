// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.handler;

import com.cs.common.dto.ItemParam;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.testing.PreparedStatements;
import com.cs.testing.PreparedStatements.Capturing;
import com.cs.testing.ResultSets;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class ListParamHandlerTest {

    @Test
    public void testSetNonNullParameterWritesJson() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        ItemParam param = new ItemParam();
        param.setName("p");
        param.setType(ParamTypeEnum.STRING);
        new ListParamHandler().setNonNullParameter(ps.statement(), 1,
                new ArrayList<>(java.util.Collections.singletonList(param)), null);
        // exact JSON layout is Jackson-defined; assert on the parsed round-trip instead
        ItemParam written = com.cs.persistence.util.JsonUtils.toBeanList((String) ps.last(), ItemParam.class).get(0);
        assertEquals("p", written.getName());
        assertEquals(ParamTypeEnum.STRING, written.getType());
    }

    @Test
    public void testSetNonNullParameterNullAndEmptyLists() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        new ListParamHandler().setNonNullParameter(ps.statement(), 1, null, null);
        assertNull(ps.last());
        new ListParamHandler().setNonNullParameter(ps.statement(), 1, new ArrayList<ItemParam>(), null);
        assertNull(ps.last());
    }

    @Test
    public void testGetNullableResultVariants() throws Exception {
        ListParamHandler handler = new ListParamHandler();
        List<ItemParam> parsed = handler.getNullableResult(
                ResultSets.row("col", "[{\"name\":\"p\",\"type\":\"STRING\"}]", false), "col");
        assertEquals("p", parsed.get(0).getName());

        assertEquals("by index", "p",
                handler.getNullableResult(ResultSets.row("col", "[{\"name\":\"p\"}]", false), 1).get(0).getName());
        assertNull("sql null must map to null", handler.getNullableResult(ResultSets.row("col", null, true), "col"));
        assertTrue("empty string maps to empty list",
                handler.getNullableResult(ResultSets.row("col", "", false), "col").isEmpty());
        // the real shape: a non-null column holding the 4-character JSON text null, not a Java null
        assertTrue("a json null text maps to an empty list",
                handler.getNullableResult(ResultSets.row("col", "null", false), "col").isEmpty());
    }
}
